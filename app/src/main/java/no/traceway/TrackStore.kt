package no.traceway

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper

/**
 * All driven tracks, kept in memory and appended to a plain text file:
 * a line "S" starts a new segment, other lines are "lat,lon,timeMillis".
 */
object TrackStore {
    data class Pt(val lat: Double, val lon: Double, val time: Long)

    interface Listener {
        /** A point was added to segment [segmentIndex] (a new segment if index == old size). */
        fun onPoint(segmentIndex: Int, pt: Pt)
        fun onStateChanged()
    }

    /** Ignore jitter: points closer than this to the previous one are dropped. */
    private const val MIN_STEP_M = 4.0
    /** A jump longer than this (tunnel, GPS loss) starts a new segment instead of a straight line. */
    private const val MAX_STEP_M = 400.0

    val segments = mutableListOf<MutableList<Pt>>()
    var totalMeters = 0.0; private set
    var sessionMeters = 0.0; private set
    var recording = false; private set

    private var listener: Listener? = null
    /** Id of the project whose track is in memory. */
    var projectId: String? = null; private set
    private val main = Handler(Looper.getMainLooper())

    private fun file(ctx: Context) = Projects.file(ctx, projectId ?: Projects.current(ctx).id)

    /** Loads the current project's track, unless it is already in memory. */
    @Synchronized
    fun load(ctx: Context) {
        val id = Projects.current(ctx).id
        if (projectId == id) return
        projectId = id
        segments.clear()
        totalMeters = 0.0
        sessionMeters = 0.0
        val f = file(ctx)
        if (!f.exists()) return
        f.forEachLine { line ->
            if (line == "S") {
                segments.add(mutableListOf())
            } else {
                val p = line.split(',')
                if (p.size == 3) {
                    if (segments.isEmpty()) segments.add(mutableListOf())
                    val pt = Pt(p[0].toDouble(), p[1].toDouble(), p[2].toLong())
                    segments.last().lastOrNull()?.let { totalMeters += dist(it, pt) }
                    segments.last().add(pt)
                }
            }
        }
        segments.removeAll { it.isEmpty() }
    }

    fun setListener(l: Listener?) { listener = l }

    @Synchronized
    fun startRecording(ctx: Context) {
        load(ctx)
        recording = true
        sessionMeters = 0.0
        newSegment(ctx)
        main.post { listener?.onStateChanged() }
    }

    @Synchronized
    fun stopRecording() {
        recording = false
        main.post { listener?.onStateChanged() }
    }

    private fun newSegment(ctx: Context) {
        if (segments.lastOrNull()?.isEmpty() == true) return
        segments.add(mutableListOf())
        file(ctx).appendText("S\n")
    }

    @Synchronized
    fun add(ctx: Context, loc: Location) {
        if (!recording) return
        val pt = Pt(loc.latitude, loc.longitude, loc.time)
        val prev = segments.last().lastOrNull()
        if (prev != null) {
            val d = dist(prev, pt)
            if (d < MIN_STEP_M) return
            if (d > MAX_STEP_M) {
                newSegment(ctx)
            } else {
                totalMeters += d
                sessionMeters += d
            }
        }
        val idx = segments.size - 1
        segments[idx].add(pt)
        file(ctx).appendText("${pt.lat},${pt.lon},${pt.time}\n")
        main.post { listener?.onPoint(idx, pt) }
    }

    @Synchronized
    fun clear(ctx: Context) {
        segments.clear()
        totalMeters = 0.0
        sessionMeters = 0.0
        file(ctx).delete()
        if (recording) newSegment(ctx)
    }

    fun toGpx(name: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Traceway\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n<trk><name>${name.replace("&", "&amp;").replace("<", "&lt;")}</name>\n")
        val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        for (seg in segments) {
            if (seg.size < 2) continue
            append("<trkseg>\n")
            for (p in seg) append("<trkpt lat=\"${p.lat}\" lon=\"${p.lon}\"><time>${iso.format(java.util.Date(p.time))}</time></trkpt>\n")
            append("</trkseg>\n")
        }
        append("</trk>\n</gpx>\n")
    }

    private fun dist(a: Pt, b: Pt): Double {
        val r = FloatArray(1)
        Location.distanceBetween(a.lat, a.lon, b.lat, b.lon, r)
        return r[0].toDouble()
    }
}
