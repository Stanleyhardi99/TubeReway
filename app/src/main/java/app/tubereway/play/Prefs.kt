package app.tubereway.play

import android.content.Context

/**
 * The viewer's home preferences, kept on the device (no account). The first time the app opens it
 * asks what the home's most-viewed rows should be — videos popular in [Region.IR] (Iran), the
 * [Region.GLOBAL] world, or [Region.BOTH] — and which topics to show; the choice can be changed
 * later from the settings bar on the home.
 */
object Prefs {
    private const val PREFS = "home_prefs"
    private const val K_REGION = "region"
    private const val K_TOPICS = "topics"
    private const val K_DONE = "setup_done"

    enum class Region(val key: String, val label: String) {
        IR("ir", "ایران"), GLOBAL("global", "جهان"), BOTH("both", "ایران و جهان");
        companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: IR }
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isSetupDone(ctx: Context): Boolean = runCatching { prefs(ctx).getBoolean(K_DONE, false) }.getOrDefault(false)

    fun region(ctx: Context): Region = Region.of(runCatching { prefs(ctx).getString(K_REGION, null) }.getOrNull())

    /** The chosen topic keys (see `Yt.TOPICS`); empty means "all", which the home treats as every topic. */
    fun topics(ctx: Context): Set<String> = runCatching {
        prefs(ctx).getString(K_TOPICS, "")!!.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }.getOrDefault(emptySet())

    fun save(ctx: Context, region: Region, topics: Set<String>) {
        runCatching {
            prefs(ctx).edit()
                .putString(K_REGION, region.key)
                .putString(K_TOPICS, topics.joinToString(","))
                .putBoolean(K_DONE, true)
                .apply()
        }
    }
}
