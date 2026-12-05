package app.tubereway.update

import app.tubereway.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Self-update from the project's own GitHub releases — no server of ours.
 *
 * ⚠ The REST API (api.github.com) allows 60 calls an hour per address, and mobile lines in Iran put
 * thousands of users behind one address, so it would answer 403 for most of them. The release page's
 * plain redirect is not limited: `releases/latest` → 302 `…/releases/tag/v<ver>` (measured from an
 * Iranian line 12-05: 302 in 0.5 s, the APK downloaded at 1.7 MB/s). From 0.9.17 every release
 * carries `TubeReway-<ver>.apk`, so the download URL follows from the tag alone.
 *
 * The app only announces the version; the viewer downloads it from the GitHub page in a browser. (An app
 * that installs APKs itself is flagged by Google Play Protect as a «dropper».)
 */
object Updater {
    private const val REPO = "https://github.com/Stanleyhardi99/TubeReway"

    data class Release(val version: String, val apkUrl: String)

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false).build()

    /** "0.9.17" > "0.9.16" — numeric per part, missing parts are 0. */
    internal fun newer(remote: String, local: String): Boolean {
        val a = remote.trim().removePrefix("v").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val b = local.trim().removePrefix("v").split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** The version in a `…/releases/tag/v<ver>` address, or null. */
    internal fun versionFrom(location: String?): String? =
        location?.let { Regex("""/releases/tag/v?([0-9][0-9A-Za-z.\-]*)$""").find(it.trim())?.groupValues?.get(1) }

    /** The newest release when it is newer than this build, else null. Network: call off the main thread. */
    fun check(): Release? {
        val loc = client.newCall(Request.Builder().url("$REPO/releases/latest").head().build()).execute().use { it.header("Location") }
        val v = versionFrom(loc) ?: return null
        if (!newer(v, BuildConfig.VERSION_NAME)) return null
        return Release(v, "$REPO/releases/download/v$v/TubeReway-$v.apk")
    }
}
