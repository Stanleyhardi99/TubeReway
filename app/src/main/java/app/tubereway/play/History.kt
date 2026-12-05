package app.tubereway.play

import android.content.Context
import app.tubereway.yt.SearchHit
import org.json.JSONArray
import org.json.JSONObject

/**
 * «تاریخچه» — every video the viewer has opened, newest first, kept in the app's own preferences
 * (per viewer, on the device; nothing leaves the box, there is no account). Distinct from
 * [ContinueWatching]: history keeps a video even after it is finished, and the viewer can delete a
 * single item or clear the whole list. Only the id, title, channel, length, thumbnail, view count
 * and the time it was watched are stored.
 */
object History {
    private const val PREFS = "watch_history"
    private const val KEY = "items"
    private const val MAX = 200

    data class Entry(val hit: SearchHit, val watchedAt: Long)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<Entry> = runCatching {
        val arr = JSONArray(prefs(ctx).getString(KEY, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Entry(
                SearchHit(o.getString("id"), o.getString("title"), o.optString("author"), o.optString("length"), o.optString("thumb"), o.optLong("views")),
                o.optLong("at"),
            )
        }
    }.getOrDefault(emptyList())

    /** Records an opened video at the top (most recent), de-duplicated by id. */
    fun add(ctx: Context, hit: SearchHit, at: Long = System.currentTimeMillis()) {
        if (hit.id.isBlank() || hit.title.isBlank()) return
        val rest = list(ctx).filter { it.hit.id != hit.id }
        write(ctx, (listOf(Entry(hit, at)) + rest).take(MAX))
    }

    fun remove(ctx: Context, id: String) = write(ctx, list(ctx).filter { it.hit.id != id })

    fun clear(ctx: Context) = write(ctx, emptyList())

    private fun write(ctx: Context, items: List<Entry>) {
        val arr = JSONArray()
        for (e in items) arr.put(JSONObject().apply {
            put("id", e.hit.id); put("title", e.hit.title); put("author", e.hit.author)
            put("length", e.hit.length); put("thumb", e.hit.thumb); put("views", e.hit.views)
            put("at", e.watchedAt)
        })
        runCatching { prefs(ctx).edit().putString(KEY, arr.toString()).apply() }
    }
}
