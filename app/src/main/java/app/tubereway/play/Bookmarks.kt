package app.tubereway.play

import android.content.Context
import app.tubereway.yt.SearchHit
import org.json.JSONArray
import org.json.JSONObject

/**
 * «نشان‌شده‌ها» — videos and series the viewer marked to come back to, newest first, kept in the app's
 * own preferences on the device (no account; nothing leaves the box). A series is stored as its
 * playlist card ([SearchHit.list]) and opens its episode list again.
 */
object Bookmarks {
    private const val PREFS = "bookmarks"
    private const val KEY = "items"
    private const val MAX = 500

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(ctx: Context): List<SearchHit> = runCatching { decode(prefs(ctx).getString(KEY, "[]") ?: "[]") }.getOrDefault(emptyList())

    fun contains(ctx: Context, id: String): Boolean = list(ctx).any { it.id == id }

    /** Adds [hit] at the top, or removes it when it is already marked; answers whether it is marked now. */
    fun toggle(ctx: Context, hit: SearchHit): Boolean {
        if (hit.id.isBlank()) return false
        val now = list(ctx)
        return if (now.any { it.id == hit.id }) { write(ctx, now.filter { it.id != hit.id }); false }
        else { write(ctx, (listOf(hit) + now).take(MAX)); true }
    }

    fun clear(ctx: Context) = write(ctx, emptyList())

    private fun write(ctx: Context, items: List<SearchHit>) {
        runCatching { prefs(ctx).edit().putString(KEY, encode(items)).apply() }
    }

    internal fun encode(items: List<SearchHit>): String {
        val arr = JSONArray()
        for (h in items) arr.put(JSONObject().apply {
            put("id", h.id); put("title", h.title); put("author", h.author)
            put("length", h.length); put("thumb", h.thumb); put("views", h.views); put("list", h.list)
        })
        return arr.toString()
    }

    internal fun decode(s: String): List<SearchHit> {
        val arr = JSONArray(s)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            SearchHit(o.getString("id"), o.optString("title"), o.optString("author"), o.optString("length"), o.optString("thumb"), o.optLong("views"), o.optBoolean("list"))
        }
    }
}
