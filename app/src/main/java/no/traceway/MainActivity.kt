package no.traceway

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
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
import org.osmdroid.views.Projection
import org.osmdroid.views.overlay.FolderOverlay
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.milestones.MilestoneManager
import org.osmdroid.views.overlay.milestones.MilestonePathDisplayer
import org.osmdroid.views.overlay.milestones.MilestonePixelDistanceLister
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.util.Locale

class MainActivity : Activity(), TrackStore.Listener, android.location.LocationListener {

    companion object {
        private const val REQ_PERMS = 10
        /** Drawn width of a driven street, in metres on the ground. */
        private const val STREET_WIDTH_M = 4.2
        private const val MIN_WIDTH_PX = 2f
        private val GREEN = Color.rgb(22, 190, 90)
        /** Opacity of the whole track layer (0-255). */
        private const val TRACK_ALPHA = 170
    }

    private lateinit var map: MapView
    private lateinit var toggle: Button
    private lateinit var stats: TextView
    private var myLocation: MyLocationNewOverlay? = null
    private val lines = mutableListOf<Polyline>()
    /** Tracks are drawn opaque into this layer, which is then blended onto the map as a whole. */
    private val trackLayer = TrackLayer(TRACK_ALPHA)
    private var startAfterPermission = false
    private lateinit var compass: TextView
    /** true = the map turns so the driving direction is always up, like a car GPS. */
    private var headingUp = false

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
        compass = findViewById(R.id.compass)
        applySystemBarInsets()

        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        map.isTilesScaledToDpi = true
        map.controller.setZoom(16.0)
        map.controller.setCenter(GeoPoint(59.9139, 10.7522))
        map.overlays.add(trackLayer)
        map.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?) = false
            override fun onZoom(event: ZoomEvent?): Boolean { updateWidths(); return false }
        })

        TrackStore.load(applicationContext)
        drawAll()
        centerOnTrack()

        toggle.setOnClickListener { onToggle() }
        findViewById<TextView>(R.id.locate).setOnClickListener { followMe() }
        compass.setOnClickListener { setHeadingUp(!headingUp) }
        headingUp = getPreferences(MODE_PRIVATE).getBoolean("headingUp", false)
        findViewById<TextView>(R.id.menu).setOnClickListener { showMenu(it) }
        stats.setOnClickListener { showProjects() }

        if (hasLocationPermission()) enableMyLocation() else requestPerms()
        render()
    }

    override fun onResume() {
        super.onResume()
        setHeadingUp(headingUp)
        map.onResume()
        myLocation?.enableMyLocation()
        TrackStore.setListener(this)
        // Points may have arrived while we were in the background.
        drawAll()
        render()
    }

    override fun onPause() {
        stopHeadingUpdates()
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
        val name = Projects.current(this).name
        val sb = SpannableStringBuilder()
        sb.append("$name  ▾", StyleSpan(android.graphics.Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(RelativeSizeSpan(1.15f), 0, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("\n")
        sb.append(
            if (TrackStore.recording) "● Sporer  ·  denne turen ${km(TrackStore.sessionMeters)}  ·  totalt $total"
            else "Totalt kjørt: $total"
        )
        stats.text = sb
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
        lines.forEach { trackLayer.remove(it) }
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
        l.setMilestoneManagers(arrowsFor(l.outlinePaint.strokeWidth))
        trackLayer.add(l)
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
        lines.forEach {
            it.outlinePaint.strokeWidth = w
            it.setMilestoneManagers(arrowsFor(w))
        }
    }

    /**
     * White chevrons along the track pointing the way it was driven. Hidden when zoomed
     * out so far that the green line is too thin to hold them.
     */
    private fun arrowsFor(widthPx: Float): List<MilestoneManager> {
        val dp = resources.displayMetrics.density
        if (widthPx < 5 * dp) return emptyList()
        val half = widthPx * 0.32f
        val arrow = Path().apply {
            moveTo(-half, -half)
            lineTo(half * 0.4f, 0f)
            lineTo(-half, half)
        }
        val paint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = maxOf(1.5f * dp, widthPx * 0.16f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            isAntiAlias = true
        }
        val spacing = maxOf(widthPx * 6.0, 56.0 * dp)
        return listOf(
            MilestoneManager(
                MilestonePixelDistanceLister(spacing / 2, spacing),
                MilestonePathDisplayer(0.0, true, arrow, paint) // true = rotate with the track
            )
        )
    }

    // ---- Location ----

    /** Shows the user's position, and moves the map there as soon as it is known. */
    private fun enableMyLocation() {
        if (myLocation != null) return
        val o = MyLocationNewOverlay(GpsMyLocationProvider(this), map)
        o.enableMyLocation()
        map.overlays.add(o)
        myLocation = o

        // Jump straight to the last known position, then follow the first real fix.
        lastKnownLocation()?.let {
            map.controller.setZoom(17.0)
            map.controller.setCenter(GeoPoint(it.latitude, it.longitude))
        }
        o.runOnFirstFix { runOnUiThread { followMe() } }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun lastKnownLocation(): android.location.Location? {
        if (!hasLocationPermission()) return null
        val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        return lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    /** Keeps the top card below the status bar and the buttons above the navigation bar. */
    private fun applySystemBarInsets() {
        val topBar = findViewById<android.view.View>(R.id.topBar)
        val locate = findViewById<android.view.View>(R.id.locate)
        val base = 12 * resources.displayMetrics.density
        val topLp = topBar.layoutParams as FrameLayout.LayoutParams
        val toggleLp = toggle.layoutParams as FrameLayout.LayoutParams
        val locateLp = locate.layoutParams as FrameLayout.LayoutParams
        val topMargin0 = topLp.topMargin
        val toggleBottom0 = toggleLp.bottomMargin
        val locateBottom0 = locateLp.bottomMargin
        val compassLp = compass.layoutParams as FrameLayout.LayoutParams
        val compassBottom0 = compassLp.bottomMargin
        findViewById<android.view.View>(R.id.root).setOnApplyWindowInsetsListener { _, insets ->
            val bars = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(insets)
                .getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            topLp.topMargin = topMargin0 + bars.top
            topLp.leftMargin = (base + bars.left).toInt()
            topLp.rightMargin = (base + bars.right).toInt()
            toggleLp.bottomMargin = toggleBottom0 + bars.bottom
            locateLp.bottomMargin = locateBottom0 + bars.bottom
            topBar.layoutParams = topLp
            toggle.layoutParams = toggleLp
            locate.layoutParams = locateLp
            compassLp.bottomMargin = compassBottom0 + bars.bottom
            compass.layoutParams = compassLp
            insets
        }
    }

    // ---- Heading-up rotation ----

    private fun setHeadingUp(on: Boolean) {
        headingUp = on
        getPreferences(MODE_PRIVATE).edit().putBoolean("headingUp", on).apply()
        compass.setBackgroundResource(if (on) R.drawable.round_btn_active else R.drawable.round_btn)
        if (on && hasLocationPermission()) {
            startHeadingUpdates()
            followMe()
        } else {
            stopHeadingUpdates()
            map.mapOrientation = 0f
        }
        updateCompass()
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun startHeadingUpdates() {
        val lm = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        lm.removeUpdates(this)
        lm.requestLocationUpdates(android.location.LocationManager.GPS_PROVIDER, 1000L, 0f, this)
    }

    private fun stopHeadingUpdates() {
        (getSystemService(LOCATION_SERVICE) as android.location.LocationManager).removeUpdates(this)
    }

    override fun onLocationChanged(location: android.location.Location) {
        // Bearing is only meaningful while moving; keep the last rotation when standing still.
        if (!headingUp || !location.hasBearing() || location.speed < 2f) return
        val target = -location.bearing
        var diff = (target - map.mapOrientation) % 360f
        if (diff > 180f) diff -= 360f
        if (diff < -180f) diff += 360f
        map.mapOrientation = map.mapOrientation + diff * 0.6f   // light smoothing against GPS jitter
        updateCompass()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    /** The compass needle always points north. */
    private fun updateCompass() {
        compass.rotation = map.mapOrientation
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

    private fun centerOnTrack() {
        TrackStore.segments.lastOrNull { it.isNotEmpty() }?.last()?.let {
            map.controller.setCenter(GeoPoint(it.lat, it.lon))
        }
    }

    // ---- Projects ----

    private fun showProjects() {
        val all = Projects.list(this)
        val current = Projects.current(this)
        val labels = all.map { if (it.id == current.id) "✓  ${it.name}" else "     ${it.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Prosjekter")
            .setItems(labels) { _, i -> switchProject(all[i].id) }
            .setPositiveButton("Nytt prosjekt") { _, _ -> askName("Nytt prosjekt", "") { name ->
                val p = Projects.create(this, name)
                switchProject(p.id)
            } }
            .setNegativeButton("Lukk", null)
            .show()
    }

    private fun switchProject(id: String) {
        if (id == TrackStore.projectId) return
        if (TrackStore.recording) {
            Toast.makeText(this, "Stopp sporingen før du bytter prosjekt", Toast.LENGTH_SHORT).show()
            return
        }
        Projects.setCurrent(this, id)
        TrackStore.load(applicationContext)
        drawAll()
        centerOnTrack()
        render()
    }

    private fun askName(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            setText(initial)
            setSelection(initial.length)
            hint = "F.eks. Fredrikstad"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            isSingleLine = true
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        val dlg = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("OK") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .create()
        dlg.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dlg.show()
        input.requestFocus()
    }

    // ---- Menu ----

    private fun showMenu(anchor: android.view.View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Prosjekter …")
            menu.add(0, 2, 1, "Eksporter GPX")
            menu.add(0, 3, 2, "Gi prosjektet nytt navn")
            menu.add(0, 4, 3, "Tøm sporene i prosjektet")
            menu.add(0, 5, 4, "Slett prosjektet")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> showProjects()
                    2 -> exportGpx()
                    3 -> { val p = Projects.current(this@MainActivity)
                        askName("Nytt navn", p.name) { n -> Projects.rename(this@MainActivity, p.id, n); updateStats() } }
                    4 -> confirmClear()
                    5 -> confirmDeleteProject()
                }
                true
            }
        }.show()
    }

    private fun confirmDeleteProject() {
        if (TrackStore.recording) {
            Toast.makeText(this, "Stopp sporingen først", Toast.LENGTH_SHORT).show()
            return
        }
        val p = Projects.current(this)
        AlertDialog.Builder(this)
            .setTitle("Slette «${p.name}»?")
            .setMessage("Prosjektet og alle sporene i det fjernes. Dette kan ikke angres.")
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Slett") { _, _ ->
                Projects.delete(this, p.id)
                TrackStore.load(applicationContext)
                drawAll()
                centerOnTrack()
                render()
            }
            .show()
    }

    private fun exportGpx() {
        if (TrackStore.segments.none { it.size >= 2 }) {
            Toast.makeText(this, "Ingen spor å eksportere ennå", Toast.LENGTH_SHORT).show()
            return
        }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(java.util.Date())
        val name = Projects.current(this).name
        val slug = name.lowercase().replace(Regex("[^a-z0-9æøå]+"), "-").trim('-').ifEmpty { "traceway" }
        val f = File(dir, "${slug}_$stamp.gpx")
        f.writeText(TrackStore.toGpx(name))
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
            .setTitle("Tømme sporene i «${Projects.current(this).name}»?")
            .setMessage("Alle registrerte gater i prosjektet fjernes fra kartet. Dette kan ikke angres.")
            .setNegativeButton("Avbryt", null)
            .setPositiveButton("Slett") { _, _ ->
                TrackStore.clear(applicationContext)
                drawAll()
                updateStats()
            }
            .show()
    }
}

/**
 * Draws its children into an offscreen layer and blends that onto the map with [alpha].
 * Translucent polylines drawn directly show darker spots where segments overlap; this keeps
 * the whole track evenly transparent, including where tracks cross.
 */
private class TrackLayer(private val alpha: Int) : FolderOverlay() {
    private var depth = 0

    private fun layered(c: Canvas, block: () -> Unit) {
        if (depth > 0) { block(); return }
        depth++
        val save = c.saveLayerAlpha(null, alpha)
        try { block() } finally { c.restoreToCount(save); depth-- }
    }

    override fun draw(c: Canvas, p: Projection) = layered(c) { super.draw(c, p) }

    override fun draw(c: Canvas, m: MapView, shadow: Boolean) {
        if (shadow) return
        layered(c) { super.draw(c, m, shadow) }
    }
}
