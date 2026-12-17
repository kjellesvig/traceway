package no.traceway

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Named projects (e.g. "Fredrikstad"), each with its own track file. */
object Projects {
    data class Project(val id: String, val name: String)

    private const val PREFS = "projects"
    private const val KEY_LIST = "list"
    private const val KEY_CURRENT = "current"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun file(ctx: Context, id: String) = File(File(ctx.filesDir, "projects").apply { mkdirs() }, "$id.txt")

    fun list(ctx: Context): List<Project> {
        val raw = prefs(ctx).getString(KEY_LIST, null)
        val out = mutableListOf<Project>()
        if (raw != null) {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(Project(o.getString("id"), o.getString("name")))
            }
        }
        if (out.isEmpty()) {
            // First run (or upgrade from the single-track version): make a default project
            // and move any existing track into it.
            val p = Project(UUID.randomUUID().toString(), "Prosjekt 1")
            val legacy = File(ctx.filesDir, "track.txt")
            if (legacy.exists()) legacy.renameTo(file(ctx, p.id))
            out.add(p)
            save(ctx, out)
            prefs(ctx).edit().putString(KEY_CURRENT, p.id).apply()
        }
        return out.sortedBy { it.name.lowercase() }
    }

    private fun save(ctx: Context, list: List<Project>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("name", it.name)) }
        prefs(ctx).edit().putString(KEY_LIST, arr.toString()).apply()
    }

    fun current(ctx: Context): Project {
        val all = list(ctx)
        val id = prefs(ctx).getString(KEY_CURRENT, null)
        return all.firstOrNull { it.id == id } ?: all.first().also { setCurrent(ctx, it.id) }
    }

    fun setCurrent(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_CURRENT, id).apply()
    }

    fun create(ctx: Context, name: String): Project {
        val p = Project(UUID.randomUUID().toString(), name)
        save(ctx, list(ctx) + p)
        return p
    }

    fun rename(ctx: Context, id: String, name: String) {
        save(ctx, list(ctx).map { if (it.id == id) it.copy(name = name) else it })
    }

    /** Deletes the project and its track. Returns the project that is current afterwards. */
    fun delete(ctx: Context, id: String): Project {
        file(ctx, id).delete()
        save(ctx, list(ctx).filter { it.id != id })
        // list() recreates a default project if this was the last one.
        val next = list(ctx).first()
        setCurrent(ctx, next.id)
        return next
    }
}
