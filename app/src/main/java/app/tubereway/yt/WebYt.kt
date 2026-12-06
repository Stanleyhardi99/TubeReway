package app.tubereway.yt

import android.content.Context
import android.util.Base64
import app.tubereway.js.JsEngine
import app.tubereway.net.Front
import app.tubereway.net.H
import app.tubereway.sabr.SabrFormat
import app.tubereway.sabr.SabrSession
import app.tubereway.sabr.SabrTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/**
 * 720p and up: YouTube's own web client, as a browser plays it.
 *
 * Measured from Iran: the app clients' separate picture/sound streams stop
 * after ~16 MB / ~1 MB without a proof-of-origin token, and the web client now offers its streams
 * only over SABR. So for anything above 360p this:
 * 1. runs Google's BotGuard in a hidden WebView ([JsEngine], no network) to get a token minter;
 * 2. mints a token bound to the video's id and asks the web player API with it;
 * 3. solves the stream address's `n` challenge with the player's own function (yt-dlp's solver, in
 *    the same kind of WebView) — without it the stream answers 403;
 * 4. hands a [SabrSession] to the player.
 * Every request goes through [Front] (Google's own servers) except ONE: see [generateIt].
 */
object WebYt {
    class WebYtError(m: String) : Exception(m)

    data class Challenge(val program: String, val globalName: String, val interpreterUrl: String)
    data class Page(val cfgJson: String, val visitorData: String, val clientVersion: String, val playerId: String?, val challenge: Challenge)

    private const val REQUEST_KEY = "O43z0dpjhgX20SCx4KAo"
    private const val WAA_KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw" // public key the web player itself sends
    private val JSON_PB = "application/json+protobuf".toMediaType()
    private val JSON = "application/json".toMediaType()

    // ---------- page parsing (unit-tested) ----------

    /** Decodes a single-quoted JavaScript string literal's body (\xHH, \uHHHH, \n, \\, \', \"). */
    internal fun jsUnescape(s: String): String {
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { out.append(c); i++; continue }
            when (val n = s[i + 1]) {
                'x' -> { out.append(s.substring(i + 2, i + 4).toInt(16).toChar()); i += 4 }
                'u' -> { out.append(s.substring(i + 2, i + 6).toInt(16).toChar()); i += 6 }
                'n' -> { out.append('\n'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                else -> { out.append(n); i += 2 }
            }
        }
        return out.toString()
    }

    internal fun parsePage(html: String): Page {
        val cfg = Regex("""ytcfg\.set\((\{.+?\})\);""", RegexOption.DOT_MATCHES_ALL).find(html)?.groupValues?.get(1)
            ?: throw WebYtError("ytcfg missing")
        val cfgObj = JSONObject(cfg)
        val vd = (cfgObj.optString("VISITOR_DATA").ifBlank { null }
            ?: Regex(""""VISITOR_DATA":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: throw WebYtError("visitor data missing")).let { if ('%' in it) URLDecoder.decode(it, "UTF-8") else it }
        val cver = cfgObj.optString("INNERTUBE_CLIENT_VERSION").ifBlank { null }
            ?: Regex(""""INNERTUBE_CLIENT_VERSION":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: throw WebYtError("client version missing")
        val playerId = Regex("""/s/player/([0-9a-zA-Z_-]+)/""").find(html)?.groupValues?.get(1)
        val atn = Regex("""window\.ytAtN\(\s*\{\s*['"]R['"]\s*:\s*'((?:[^'\\]|\\.)*)'""").find(html)?.groupValues?.get(1)
            ?: throw WebYtError("attestation challenge missing")
        val bg = JSONObject(jsUnescape(atn)).optJSONObject("bgChallenge") ?: throw WebYtError("bgChallenge missing")
        val url = bg.optJSONObject("interpreterUrl")?.optString("privateDoNotAccessOrElseTrustedResourceUrlWrappedValue").orEmpty()
        val ch = Challenge(bg.optString("program"), bg.optString("globalName"), if (url.startsWith("//")) "https:$url" else url)
        if (ch.program.isBlank() || ch.globalName.isBlank() || !ch.interpreterUrl.startsWith("https://")) throw WebYtError("challenge incomplete")
        return Page(cfg, vd, cver, playerId, ch)
    }

    internal fun signatureTimestamp(playerJs: String): Int? =
        Regex("""(?:signatureTimestamp|sts):(\d{5})""").find(playerJs)?.groupValues?.get(1)?.toIntOrNull()

    /** The adaptive formats SABR can serve, from a web player answer. */
    internal fun formats(streaming: JSONObject): List<SabrFormat> {
        val a = streaming.optJSONArray("adaptiveFormats") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val f = a.getJSONObject(i)
            val mimeFull = f.optString("mimeType")
            val lmt = f.optString("lastModified").toLongOrNull() ?: return@mapNotNull null
            SabrFormat(
                itag = f.optInt("itag"), lastModified = lmt, xtags = f.optString("xtags").ifBlank { null },
                isVideo = mimeFull.startsWith("video/"), height = f.optInt("height"),
                mime = mimeFull.substringBefore(';'),
                codecs = Regex("codecs=\"([^\"]*)\"").find(mimeFull)?.groupValues?.get(1).orEmpty(),
                bitrate = f.optInt("bitrate"), contentLength = f.optString("contentLength").toLongOrNull() ?: -1L,
            ).takeIf { f.optString("audioTrack").isEmpty() || f.optJSONObject("audioTrack")?.optBoolean("audioIsDefault", true) != false }
        }
    }

    // ---------- network + WebView ----------

    private var bg: JsEngine? = null
    private var solver: JsEngine? = null
    private var page: Page? = null
    private var tokenUntil = 0L
    private var solvedPlayer: String? = null
    private var playerJs: Pair<String, String>? = null // (player id, tv player script)
    private val lock = Mutex()

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val b = Request.Builder().url(url).header("User-Agent", JsEngine.UA).header("Accept-Language", "en-US,en;q=0.8")
        headers.forEach { (k, v) -> b.header(k, v) }
        Front.call(b.build()).execute().use { r ->
            if (!r.isSuccessful) throw WebYtError("HTTP ${r.code} for ${r.request.header("Host")}")
            return r.body!!.string()
        }
    }

    /**
     * BotGuard's integrity token. Minted locally (the WebView runs YouTube's own challenge) and sent to
     * Google's GenerateIT through [Front] like every other request — no server of ours anywhere in the path.
     * The token is bound to the video id; nothing about the account or the device address is added by us.
     */
    /**
     * The token relay: a Google Apps Script web app (tools/token-relay/Code.gs) that sends ONLY the GenerateIT
     * request from Google's own servers. ⚠ YouTube refuses a token whose GenerateIT came from an Iranian
     * address — SABR then serves about a minute of 720p and stops (measured 12-05: the cut came every time).
     * The script is reached through [Front] like everything else (Host script.google.com). Empty = not set up;
     * then GenerateIT goes direct as before.
     */
    private val RELAY: String get() = H.RELAY

    private fun generateIt(botguardResponse: String): JSONArray {
        val body = JSONArray().put(REQUEST_KEY).put(botguardResponse).toString()
        if (RELAY.isNotEmpty()) runCatching { return generateItViaRelay(body) }
            .onFailure { if (app.tubereway.BuildConfig.DEBUG) android.util.Log.w("TubeReway", "relay: ${it.message}") }
        val req = Request.Builder().url("https://${H.YT}/api/jnn/v1/GenerateIT")
            .header("User-Agent", JsEngine.UA).header("Accept", "application/json")
            .header("x-goog-api-key", WAA_KEY).header("x-user-agent", "grpc-web-javascript/0.1")
            .post(body.toRequestBody(JSON_PB)).build()
        Front.call(req).execute().use { r ->
            if (!r.isSuccessful) throw WebYtError("GenerateIT ${r.code}")
            return JSONArray(r.body!!.string())
        }
    }

    private fun generateItViaRelay(body: String): JSONArray {
        val payload = JSONObject().put("body", body).put("key", WAA_KEY).toString()
        // Apps Script answers a POST with 302 to script.googleusercontent.com; [Front] follows it as a GET.
        val req = Request.Builder().url(RELAY).header("User-Agent", JsEngine.UA)
            .post(payload.toRequestBody("application/json".toMediaType())).build()
        Front.call(req).execute().use { r ->
            if (!r.isSuccessful) throw WebYtError("relay ${r.code}")
            val o = JSONObject(r.body!!.string())
            if (o.optInt("code") != 200) throw WebYtError("relay GenerateIT ${o.optInt("code")}")
            return JSONArray(o.getString("body"))
        }
    }

    private suspend fun ensureMinter(ctx: Context): Page {
        page?.let { if (System.currentTimeMillis() < tokenUntil) return it }
        val html = withContext(Dispatchers.IO) { get("https://${H.YT}/") }
        val p = parsePage(html)
        val interp = withContext(Dispatchers.IO) { get(p.challenge.interpreterUrl) }
        val engine = bg ?: JsEngine.create(ctx, ctx.assets.open("bg.html").bufferedReader().use { it.readText() }).also { bg = it }
        engine.put("cfg", p.cfgJson); engine.put("interp", interp); engine.put("program", p.challenge.program)
        val resp = engine.run("return await bgStart(JSON.parse(Host.take('cfg')), Host.take('interp'), Host.take('program'), ${JSONObject.quote(p.challenge.globalName)});", 120_000)
        val answer = withContext(Dispatchers.IO) { generateIt(resp) }
        val token = answer.optString(0).ifBlank { throw WebYtError("no integrity token") }
        val ttl = answer.optLong(1, 3600)
        engine.put("it", token)
        engine.run("return await bgSetToken(Host.take('it'));")
        page = p
        tokenUntil = System.currentTimeMillis() + (ttl - 600).coerceAtLeast(300) * 1000
        return p
    }

    /** Forget the token minter (the server refused its tokens); the next session makes a new one. */
    fun resetToken() { tokenUntil = 0L; page = null }

    private suspend fun solveN(ctx: Context, playerId: String, n: String): String {
        val s = solver ?: JsEngine.create(ctx, ctx.assets.open("solver.html").bufferedReader().use { it.readText() }).also { e ->
            e.put("lib", ctx.assets.open("ejs/lib.min.js").bufferedReader().use { it.readText() })
            e.put("core", ctx.assets.open("ejs/core.min.js").bufferedReader().use { it.readText() })
            e.run("return await solverInit(Host.take('lib'), Host.take('core'));")
            solver = e
        }
        val out = if (solvedPlayer == playerId) {
            s.run("return await solveN(null, ${JSONObject.quote(n)});")
        } else {
            s.put("player", tvPlayer(playerId))
            s.run("return await solveN(Host.take('player'), ${JSONObject.quote(n)});", 240_000).also { solvedPlayer = playerId } // parsing the 2.5 MB player: seconds on a phone, minutes on a loaded emulator
        }
        if (out.isBlank() || out == n) throw WebYtError("n not solved")
        return out
    }

    /**
     * The TV variant of the player script: yt-dlp's solver reads it reliably; measured 2026-11-30 on
     * player b485e332, the main `base.js` makes the solver throw («addOnDisposeCallback is not a function»).
     */
    private suspend fun tvPlayer(playerId: String): String {
        playerJs?.let { (id, js) -> if (id == playerId) return js }
        val js = withContext(Dispatchers.IO) { get("https://${H.YT}/s/player/$playerId/${H.TVP}.vflset/${H.TVP}.js") }
        playerJs = playerId to js
        return js
    }

    /** Everything needed to play [videoId] above 360p, or an exception saying why not. */
    suspend fun session(ctx: Context, videoId: String): SabrSession = lock.withLock {
        val p = ensureMinter(ctx)
        val engine = bg!!
        val pot = engine.run("return await bgMint(${JSONObject.quote(videoId)});")
        val playerId = p.playerId ?: throw WebYtError("player id missing")
        val sts = signatureTimestamp(tvPlayer(playerId)) ?: throw WebYtError("signature timestamp missing")
        val body = JSONObject()
            .put("videoId", videoId)
            .put("context", JSONObject().put("client", JSONObject().put("clientName", "WEB").put("clientVersion", p.clientVersion)
                .put("hl", "en").put("gl", "US").put("visitorData", p.visitorData)))
            .put("contentCheckOk", true).put("racyCheckOk", true)
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("signatureTimestamp", sts).put("html5Preference", "HTML5_PREF_WANTS")))
            .put("serviceIntegrityDimensions", JSONObject().put("poToken", pot))
        val j = withContext(Dispatchers.IO) {
            val req = Request.Builder().url("https://${H.YT}/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", JsEngine.UA).header("X-Goog-Visitor-Id", p.visitorData).header("Origin", "https://${H.YT}")
                .header("X-Youtube-Client-Name", "1").header("X-Youtube-Client-Version", p.clientVersion)
                .post(body.toString().toRequestBody(JSON)).build()
            Front.call(req).execute().use { r ->
                if (!r.isSuccessful) throw WebYtError("player HTTP ${r.code}")
                JSONObject(r.body!!.string())
            }
        }
        val status = j.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") throw WebYtError(status?.optString("reason")?.ifBlank { null } ?: "not playable")
        val sd = j.optJSONObject("streamingData") ?: throw WebYtError("no streams")
        var url = sd.optString("serverAbrStreamingUrl").ifBlank { throw WebYtError("no SABR address") }
        val cfg = j.optJSONObject("playerConfig")?.optJSONObject("mediaCommonConfig")?.optJSONObject("mediaUstreamerRequestConfig")
            ?.optString("videoPlaybackUstreamerConfig").orEmpty().ifBlank { throw WebYtError("no ustreamer config") }
        val n = Regex("""[?&]n=([^&]+)""").find(url)?.groupValues?.get(1)
        if (n != null) url = url.replace("n=$n", "n=" + solveN(ctx, playerId, n))
        val potBytes = Base64.decode(pot, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val ucfg = Base64.decode(cfg, Base64.URL_SAFE or Base64.NO_WRAP)
        SabrSession(url, ucfg, p.clientVersion, potBytes, videoId, formats(sd), transport)
    }

    private val PROTO = "application/x-protobuf".toMediaType()

    private val transport = SabrTransport { url, body ->
        val req = Request.Builder().url(url)
            .header("Accept", "application/vnd.yt-ump").header("Accept-Encoding", "identity")
            .post(body.toRequestBody(PROTO)).build()
        Front.call(req).execute().use { r -> r.code to (r.body?.bytes() ?: ByteArray(0)) }
    }

    /**
     * What to play at [maxHeight] from a session: the best H.264 picture ≤ maxHeight (30 fps preferred
     * — cheap phones and TV boxes drop frames at 60) and the best AAC sound.
     */
    fun choose(s: SabrSession, maxHeight: Int): Pair<SabrFormat, SabrFormat>? {
        val vids = s.formats.filter { it.isVideo && it.mime == "video/mp4" && it.codecs.startsWith("avc1") && it.height in 1..maxHeight }
        val bestH = vids.maxOfOrNull { it.height } ?: return null
        val atH = vids.filter { it.height == bestH }
        val v = atH.filter { !isHighFps(it) }.maxByOrNull { it.bitrate } ?: atH.maxByOrNull { it.bitrate } ?: return null
        val a = s.formats.filter { !it.isVideo && it.mime == "audio/mp4" }.maxByOrNull { it.bitrate } ?: return null
        return v to a
    }

    private fun isHighFps(f: SabrFormat) = f.itag in setOf(298, 299, 302, 303, 308, 315)

    fun heights(s: SabrSession): List<Int> = s.formats.filter { it.isVideo && it.mime == "video/mp4" && it.codecs.startsWith("avc1") }
        .map { it.height }.filter { it in 1..1080 }.distinct().sortedDescending()
}
