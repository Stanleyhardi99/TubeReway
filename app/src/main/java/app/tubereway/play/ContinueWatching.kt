package app.tubereway.play

import android.content.Context
import app.tubereway.yt.SearchHit
import org.json.JSONArray
import org.json.JSONObject

/**
 * «ادامهٔ تماشا» — the few most recent partly-watched videos and where each was left, kept in the
 * app's own preferences (per viewer, on the device; nothing leaves the box). Only the id, title,
 * channel, length, thumbnail and the last position are stored — never anything about the account,
 * because there is no account.
 */
object ContinueWatching {
    private const val PREFS = "continue_watching"
    private const val KEY = "items"
    private const val MAX = 12
    private const val MIN_MS = 15_000L        // ignore a video barely started
    private const val DONE_FRACTION = 0.95    // treat as finished → drop it

    data class Entry(val hit: SearchHit, val positionMs: Long, val durationMs: Long)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<Entry> = runCatching {
        val arr = JSONArray(prefs(ctx).getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(
                SearchHit(o.getString("id"), o.getString("title"), o.optString("author"), o.optString("length"), o.optString("thumb"), o.optLong("views")),
                o.optLong("pos"), o.optLong("dur"),
            )
        }
    }.getOrDefault(emptyList())

    /** Records progress; removes the entry when the video is finished or barely started. */
    fun save(ctx: Context, hit: SearchHit, positionMs: Long, durationMs: Long) {
        val keep = positionMs >= MIN_MS && (durationMs <= 0 || positionMs < durationMs * DONE_FRACTION)
        val rest = list(ctx).filter { it.hit.id != hit.id }
        val next = if (keep) listOf(Entry(hit, positionMs, durationMs)) + rest else rest
        write(ctx, next.take(MAX))
    }

    fun positionOf(ctx: Context, id: String): Long = list(ctx).firstOrNull { it.hit.id == id }?.positionMs ?: 0L

    private fun write(ctx: Context, items: List<Entry>) {
        val arr = JSONArray()
        for (e in items) arr.put(JSONObject().apply {
            put("id", e.hit.id); put("title", e.hit.title); put("author", e.hit.author)
            put("length", e.hit.length); put("thumb", e.hit.thumb); put("views", e.hit.views)
            put("pos", e.positionMs); put("dur", e.durationMs)
        })
        runCatching { prefs(ctx).edit().putString(KEY, arr.toString()).apply() }
    }
}
