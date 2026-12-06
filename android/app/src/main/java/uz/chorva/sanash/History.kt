package uz.chorva.sanash

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Sanoqlar tarixi telefonda saqlanadi. */
object History {
    private const val PREFS = "chorva"
    private const val KEY = "history"

    fun load(ctx: Context): List<CountResult> {
        val s = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(s)
            (0 until arr.length()).map { fromJson(arr.getJSONObject(it)) }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun add(ctx: Context, r: CountResult) {
        val list = (listOf(r) + load(ctx)).take(50)
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    /** Tuzatilgan natijani saqlash (vaqt belgisi bo'yicha almashtiriladi) */
    fun update(ctx: Context, r: CountResult) {
        val list = load(ctx).map { if (it.timestamp == r.timestamp) r else it }
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, arr.toString()).apply()
    }

    private fun toJson(r: CountResult) = JSONObject().apply {
        put("counts", JSONObject().apply { r.counts.forEach { (k, v) -> put(k, v) } })
        put("entered", r.entered)
        put("exited", r.exited)
        put("total", r.total)
        put("confidence", r.confidence)
        put("warnings", JSONArray(r.warnings))
        put("note", r.modelNote ?: "")
        put("seconds", r.videoSeconds.toDouble())
        put("ts", r.timestamp)
        put("corrected", r.corrected)
        put("mode", r.mode)
    }

    private fun fromJson(o: JSONObject): CountResult {
        val c = o.getJSONObject("counts")
        val counts = LinkedHashMap<String, Int>()
        c.keys().forEach { counts[it] = c.getInt(it) }
        val w = o.getJSONArray("warnings")
        return CountResult(
            counts = counts,
            entered = o.getInt("entered"),
            exited = o.getInt("exited"),
            total = o.getInt("total"),
            confidence = o.getString("confidence"),
            warnings = (0 until w.length()).map { w.getString(it) },
            modelNote = o.optString("note").ifEmpty { null },
            videoSeconds = o.optDouble("seconds", 0.0).toFloat(),
            timestamp = o.getLong("ts"),
            corrected = o.optBoolean("corrected", false),
            mode = o.optString("mode", "video"),
        )
    }
}
