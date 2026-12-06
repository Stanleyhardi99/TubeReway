package app.tubereway.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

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
 * The TV build downloads the new APK and opens the installer; the phone build only announces the version and
 * opens the GitHub download (an app that installs APKs itself is flagged by Google Play Protect on phones).
 * Assets: TubeReway-<ver>.apk is the TV build, TubeReway-<ver>-phone.apk the phone build.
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
        return Release(v, "$REPO/releases/download/v$v/TubeReway-$v${if (isTv) "" else "-phone"}.apk")
    }

    /** The TV build (updates itself) or the phone build (opens GitHub). */
    val isTv: Boolean get() = BuildConfig.FLAVOR == "tv"

    /** Downloads [r] into the app's cache; [progress] gets 0..1 (or -1 when the size is unknown). */
    fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val out = File(dir, "TubeReway-${r.version}.apk")
        val part = File(dir, out.name + ".part")
        val dl = client.newBuilder().followRedirects(true).followSslRedirects(true).readTimeout(60, TimeUnit.SECONDS).build()
        dl.newCall(Request.Builder().url(r.apkUrl).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw java.io.IOException("empty")
            val total = body.contentLength()
            body.byteStream().use { inp ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var done = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); done += n
                        progress(if (total > 0) done.toFloat() / total else -1f)
                    }
                }
            }
        }
        if (out.exists()) out.renameTo(File(dir, out.name + ".old"))
        if (!part.renameTo(out)) throw java.io.IOException("rename")
        return out
    }

    /** True when the system lets this app hand an APK to the installer (Android 8+ asks once). */
    fun canInstall(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    /** Opens the screen where the viewer allows installs from this app. */
    fun askInstallPermission(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Hands [apk] to the system installer. */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk)
        ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /**
     * True when [apk] is signed with the same key as the app installed now: only such a file is handed to the
     * installer, so a swapped or tampered download is never installed, and the dialog can say it was verified.
     */
    @Suppress("DEPRECATION")
    fun sameSigner(ctx: Context, apk: File): Boolean = runCatching {
        val pm = ctx.packageManager
        fun digests(sigs: Array<android.content.pm.Signature>?): Set<String> = sigs.orEmpty().map { s ->
            java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
        val (mine, theirs) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val f = android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            digests(pm.getPackageInfo(ctx.packageName, f).signingInfo?.apkContentsSigners) to
                digests(pm.getPackageArchiveInfo(apk.path, f)?.signingInfo?.apkContentsSigners)
        } else {
            val f = android.content.pm.PackageManager.GET_SIGNATURES
            digests(pm.getPackageInfo(ctx.packageName, f).signatures) to digests(pm.getPackageArchiveInfo(apk.path, f)?.signatures)
        }
        mine.isNotEmpty() && mine == theirs
    }.getOrDefault(false)
}
