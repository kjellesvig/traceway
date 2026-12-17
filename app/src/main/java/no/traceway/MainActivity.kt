package no.traceway

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.util.TileSystem
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.Locale

class MainActivity : Activity(), TrackStore.Listener {

    companion object {
        private const val REQ_PERMS = 10
        /** Drawn width of a driven street, in metres on the ground. */
        private const val STREET_WIDTH_M = 12.0
        private const val MIN_WIDTH_PX = 5f
        private val GREEN = Color.argb(200, 0, 200, 83)
    }

    private lateinit var map: MapView
    private lateinit var toggle: Button
    private lateinit var stats: TextView
    private var myLocation: MyLocationNewOverlay? = null
    private val lines = mutableListOf<Polyline>()
    private var startAfterPermission = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Configuration.getInstance().apply {
            load(applicationContext, getSharedPreferences("osmdroid", MODE_PRIVATE))
            userAgentValue = packageName
        }
        setContentView(R.layout.activity_main)

        map = findViewById(R.id.map)
        toggle = findViewById(R.id.toggle)
        stats = findViewById(R.id.stats)

        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.controller.setZoom(16.0)
        map.controller.setCenter(GeoPoint(59.9139, 10.7522))
        map.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?) = false
            override fun onZoom(event: ZoomEvent?): Boolean { updateWidths(); return false }
        })

        TrackStore.load(applicationContext)
        drawAll()
        TrackStore.segments.lastOrNull()?.lastOrNull()?.let {
            map.controller.setCenter(GeoPoint(it.lat, it.lon))
        }

        toggle.setOnClickListener { onToggle() }
        findViewById<TextView>(R.id.locate).setOnClickListener { followMe() }
        findViewById<TextView>(R.id.menu).setOnClickListener { showMenu(it) }

        if (hasLocationPermission()) enableMyLocation() else requestPerms()
        render()
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        myLocation?.enableMyLocation()
        TrackStore.setListener(this)
        // Points may have arrived while we were in the background.
        drawAll()
        render()
    }

    override fun onPause() {
        TrackStore.setListener(null)
        myLocation?.disableMyLocation()
        map.onPause()
        super.onPause()
    }

    // ---- Start / stop ----

    private fun onToggle() {
        if (TrackStore.recording) {
            TrackingService.stop(this)
        } else if (hasLocationPermission()) {
            TrackingService.start(this)
            followMe()
        } else {
            startAfterPermission = true
            requestPerms()
        }
    }

    override fun onStateChanged() = render()

    private fun render() {
        val rec = TrackStore.recording
        toggle.text = if (rec) "Stopp" else "Start"
        toggle.setBackgroundResource(if (rec) R.drawable.btn_stop else R.drawable.btn_start)
        if (rec) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateStats()
    }

    private fun updateStats() {
        val total = km(TrackStore.totalMeters)
        stats.text = if (TrackStore.recording)
            "● Sporer  ·  denne turen ${km(TrackStore.sessionMeters)}\nTotalt kjørt: $total"
        else
            "Totalt kjørt: $total"
    }

    private fun km(m: Double) = String.format(Locale("nb", "NO"), "%.1f km", m / 1000.0)

    // ---- Drawing ----

    override fun onPoint(segmentIndex: Int, pt: TrackStore.Pt) {
        while (lines.size <= segmentIndex) lines.add(newLine())
        lines[segmentIndex].addPoint(GeoPoint(pt.lat, pt.lon))
        map.invalidate()
        updateStats()
    }

    private fun drawAll() {
        lines.forEach { map.overlays.remove(it) }
        lines.clear()
        for (seg in TrackStore.segments) {
            val l = newLine()
            l.setPoints(seg.map { GeoPoint(it.lat, it.lon) })
            lines.add(l)
        }
        updateWidths()
        map.invalidate()
    }

    private fun newLine(): Polyline {
        val l = Polyline(map)
        l.outlinePaint.apply {
            color = GREEN
            strokeWidth = widthPx()
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
        l.infoWindow = null
        // Keep tracks below the "my location" marker.
        val idx = myLocation?.let { map.overlays.indexOf(it) } ?: -1
        if (idx >= 0) map.overlays.add(idx, l) else map.overlays.add(l)
        return l
    }

    private fun widthPx(): Float {
        val lat = map.mapCenter.latitude
        val metersPerPx = TileSystem.GroundResolution(lat, map.zoomLevelDouble) /
            (if (map.isTilesScaledToDpi) resources.displayMetrics.density.toDouble() else 1.0)
        return maxOf(MIN_WIDTH_PX, (STREET_WIDTH_M / metersPerPx).toFloat())
    }

    private fun updateWidths() {
        val w = widthPx()
        lines.forEach { it.outlinePaint.strokeWidth = w }
    }

    // ---- Location ----

    private fun enableMyLocation() {
        if (myLocation != null) return
        val o = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        o.enableMyLocation()
        map.overlays.add(o)
        myLocation = o
    }

    private fun followMe() {
        val o = myLocation ?: return
        o.enableFollowLocation()
        o.myLocation?.let { map.controller.animateTo(it) }
        if (map.zoomLevelDouble < 15.0) map.controller.setZoom(17.0)
    }

    private fun hasLocationPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestPerms() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        requestPermissions(perms.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (hasLocationPermission()) {
            enableMyLocation()
            followMe()
            if (startAfterPermission) TrackingService.start(this)
        } else {
            Toast.makeText(this, "Appen trenger presis posisjon for å spore", Toast.LENGTH_LONG).show()
        }
        startAfterPermission = false
    }

    // ---- Menu ----

    private fun showMenu(anchor: android.view.View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Eksporter GPX")
            menu.add(0, 2, 1, "Slett alle spor")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> exportGpx()
                    2 -> confirmClear()
                }
                true
            }
        }.show()
    }

    private fun exportGpx() {
        if (TrackStore.segments.none { it.size >= 2 }) {
            Toast.makeText(this, "Ingen spor å eksportere ennå", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(java.util.Date())
        val f = File(dir, "traceway_$stamp.gpx")
        f.writeText(TrackStore.toGpx())
        val uri = FileProvider.getUriForFile(this, "no.traceway.files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Del GPX"))
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Slette alle spor?")
            .setMessage("Alle registrerte gater fjernes fra kartet. Dette kan ikke angres.")
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Slett") { _, _ ->
                TrackStore.clear(applicationContext)
                drawAll()
                updateStats()
            }
            .show()
    }
}
