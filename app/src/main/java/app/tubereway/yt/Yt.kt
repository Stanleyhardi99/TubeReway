package app.tubereway.yt

import app.tubereway.net.Front
import app.tubereway.net.H
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** One stream YouTube offers for a video. */
data class Stream(
    val itag: Int,
    val url: String,
    val mime: String,
    val height: Int,
    val bitrate: Int,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val codecs: String = "",
)

/**
 * [capped]: the separate picture/sound streams stop after their first MBs (no proof-of-origin token);
 * only a stream holding both plays through. False only when a probe near the end of the file passed.
 */
data class Video(val id: String, val title: String, val author: String, val seconds: Int, val streams: List<Stream>, val capped: Boolean = true)

/** A video card — or, with [list], a playlist / series card whose [id] is the playlist id and [length] its episode count. */
data class SearchHit(val id: String, val title: String, val author: String, val length: String, val thumb: String, val views: Long = 0, val list: Boolean = false)

class YtError(message: String) : Exception(message)

/**
 * YouTube's own app API ("innertube"), reached through [Front]. No key, no account, no server of
 * ours. No ad request is ever made: the player answer is read for its streams and nothing else.
 *
 * ⚠ Client identities tried in order, best quality first: VISIONOS and ANDROID_VR need no token and no
 * player JS, so on a trusted (home/mobile) address they give 720p/1080p straight from googlevideo with
 * nothing of ours in the path; both are gated by an end-of-file probe ([uncapped]) because a datacenter
 * address gets «Sign in to confirm you're not a bot». ANDROID's muxed 360p (itag 18) is the tokenless
 * floor that always plays. 720p over SABR (a token minted in a WebView, [WebYt]) is the LAST resort,
 * used only when none of the direct clients are trusted on this line.
 */
object Yt {
    private val JSON = "application/json".toMediaType()

    private data class Client(val name: String, val version: String, val ua: String, val extra: Map<String, Any> = emptyMap())

    private val CLIENTS = listOf(
        // VISIONOS first: the Apple Vision Pro client. It needs NO proof-of-origin token and NO player
        // JavaScript (yt-dlp's js-less default, 2026.11) — its adaptive formats carry plain `url`s, not
        // ciphers, and play to the end at any quality with nothing of ours in the path: no token WebView,
        // no relay, no SABR. On a trusted address (a home or mobile line) this gives 720p/1080p straight
        // from googlevideo. On a datacenter address YouTube answers «Sign in to confirm you're not a bot»,
        // so it is used only when a probe near the end of its streams succeeds (see [uncapped]).
        Client("VISIONOS", "1.02", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            mapOf("deviceMake" to "Apple", "deviceModel" to "RealityDevice17,1", "osName" to "visionOS", "osVersion" to "26.5.23O471")),
        // ANDROID_VR next: on some lines its separate streams still play tokenless to the end (it now asks
        // for a token on others). Same end-of-file probe gate.
        Client("ANDROID_VR", "1.65.10", "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            mapOf("androidSdkVersion" to 32, "deviceMake" to "Oculus", "deviceModel" to "Quest 3", "osName" to "Android", "osVersion" to "12L")),
        // ANDROID first: its muxed 360p stream (itag 18) is the only one that plays to the end without
        // a proof-of-origin token. Measured 2026-11-30 from Iran: itag 18 → 206 at 0 MB and 3 MB;
        // adaptive 134/135/140 → 206 for the first MiB, then 403.
        Client("ANDROID", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14")),
        Client("IOS", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82")),
    )

    private val ID = Regex("^[A-Za-z0-9_-]{11}$")

    /** The 11-character id from a link the viewer pasted or shared, or null. */
    fun videoId(input: String): String? {
        val s = input.trim()
        if (ID.matches(s)) return s
        val m = Regex("""(?:youtu\.be/|youtube\.com/(?:watch\?(?:.*&)?v=|shorts/|live/|embed/|v/))([A-Za-z0-9_-]{11})""").find(s)
        return m?.groupValues?.get(1)
    }

    private fun post(path: String, body: JSONObject, ua: String): JSONObject {
        val req = Request.Builder()
            .url("https://${H.YT}/youtubei/v1/$path?prettyPrint=false")
            .header("User-Agent", ua)
            .post(body.toString().toRequestBody(JSON))
            .build()
        // ⚠ One retry on a network error: a front connection that Google closed mid-request answers «Broken
        // pipe» (seen at a cold start, when the home rows and a search go out together), and a second try on
        // a fresh connection succeeds. An HTTP error answer is not retried.
        val r = runCatching { Front.call(req).execute() }.getOrElse { e ->
            if (e !is java.io.IOException) throw e
            Front.call(req).execute()
        }
        r.use {
            if (!it.isSuccessful) throw YtError("HTTP ${it.code}")
            return JSONObject(it.body!!.string())
        }
    }

    private val pool = java.util.concurrent.Executors.newCachedThreadPool()

    /**
     * The best playable answer for [id]. ⚠ The clients used to be asked ONE AFTER ANOTHER, each tokenless
     * one followed by its two end-of-file probes — on a line where those are capped that is six round trips
     * through the front before the first frame, the «چند ثانیه طول می‌کشد» at every start. Now every
     * client (and its probe) runs at once and the best one that qualifies is taken, so the start waits for
     * the slowest single chain instead of the sum of them.
     */
    /** The ANDROID answer of the last [player] calls, by id — its muxed 360p (itag 18) is the floor that plays to the end. */
    private val floors = java.util.concurrent.ConcurrentHashMap<String, Video>()

    /**
     * The tokenless 360p floor for [id]: the ANDROID client's itag 18. ⚠ When a VISIONOS/VR answer was used and
     * its stream got cut, falling back to THAT answer's 360p (adaptive 134, capped the same way) ended playback
     * with ERROR_CODE_IO_BAD_HTTP_STATUS a minute in (measured 12-05 on an Iranian line), while itag 18 answered
     * 206 at 0, 4, 8, 20, 40 and 100 MB.
     */
    fun floor(id: String, fresh: Boolean = false): Video? {
        if (fresh) floors.remove(id)
        floors[id]?.let { return it }
        val c = CLIENTS.first { it.name == "ANDROID" }
        return askClient(id, c).getOrNull()?.takeIf { v -> v.streams.any { it.itag == 18 } }
    }

    /** A playability reason that means the front runs Restricted Mode (Persian or English answer). */
    internal fun isRestricted(reason: String?): Boolean =
        reason != null && ("محدود شده" in reason || "restricted" in reason.lowercase() || "سرپرست شبکه" in reason || "network administrator" in reason.lowercase())

    fun player(id: String): Video = runCatching { player1(id) }.getOrElse { e ->
        // Restricted through this front → mark it and try once more on another address.
        if (isRestricted(e.message) && Front.distrust()) player1(id) else throw e
    }

    private fun player1(id: String): Video {
        val tasks = CLIENTS.map { c -> pool.submit(java.util.concurrent.Callable { askClient(id, c).also { r ->
            if (c.name == "ANDROID") r.getOrNull()?.takeIf { v -> v.streams.any { it.itag == 18 } }?.let { floors[id] = it; if (floors.size > 50) floors.keys.firstOrNull()?.let(floors::remove) }
        } }) }
        var last = "پاسخی نیامد"
        for (t in tasks) {
            val r = runCatching { t.get(40, java.util.concurrent.TimeUnit.SECONDS) }.getOrElse { Result.failure(it) }
            r.onSuccess { v -> if (v != null) { tasks.forEach { if (!it.isDone) it.cancel(true) }; return v } }
                .onFailure { if (!isRestricted(last)) last = it.message ?: "خطای شبکه" } // a restricted answer wins: it names the fix
        }
        throw YtError(last)
    }

    /** One client's answer: the video when it qualifies, null when it does not (failure = a reason). */
    private fun askClient(id: String, c: Client): Result<Video?> {
        val client = JSONObject().put("clientName", c.name).put("clientVersion", c.version).put("hl", "fa").put("gl", "US")
        c.extra.forEach { (k, v) -> client.put(k, v) }
        val body = JSONObject().put("videoId", id).put("context", JSONObject().put("client", client))
            .put("contentCheckOk", true).put("racyCheckOk", true)
        val j = runCatching { post("player", body, c.ua) }.getOrElse { return Result.failure(it) }
        val v = parsePlayer(id, j)
        if (c.name == "VISIONOS" || c.name == "ANDROID_VR") {
            // Tokenless, JS-less clients: trust their direct streams only when a byte near the end of
            // the chosen picture AND sound answers 206 — i.e. they really play to the end here.
            return Result.success(if (v.streams.isNotEmpty() && uncapped(v)) v.copy(capped = false) else null)
        }
        if (v.streams.isNotEmpty()) return Result.success(v)
        return Result.failure(YtError(j.optJSONObject("playabilityStatus")?.optString("reason")?.ifBlank { null } ?: "این ویدیو پخش‌شدنی نیست"))
    }

    /**
     * True when the separate streams play to the end: one byte near the end of the picture and of the
     * sound answers 206. (A capped stream answers 403 there — measured 2026-11-30 at 16 MB and at the end.)
     */
    private fun uncapped(v: Video): Boolean {
        val pair = runCatching { choose(v.copy(capped = false), 720) }.getOrNull() ?: return false
        return listOfNotNull(pair.first, pair.second).all { s ->
            val clen = Regex("[?&]clen=(\\d+)").find(s.url)?.groupValues?.get(1)?.toLongOrNull() ?: return@all false
            // Near the end AND past the ~16 MB point where a capped stream starts refusing (one end byte alone
            // has passed for a stream that still capped from the start).
            listOf((clen - 2).coerceAtLeast(0), minOf(clen / 2, 24L shl 20)).distinct().all { at ->
                runCatching {
                    Front.call(Request.Builder().url(s.url).header("Range", "bytes=$at-${at + 1}").build()).execute().use { it.code == 206 }
                }.getOrDefault(false)
            }
        }
    }

    internal fun parsePlayer(id: String, j: JSONObject): Video {
        val d = j.optJSONObject("videoDetails")
        val sd = j.optJSONObject("streamingData")
        val out = mutableListOf<Stream>()
        fun add(a: JSONArray?) {
            if (a == null) return
            for (i in 0 until a.length()) {
                val f = a.getJSONObject(i)
                val url = f.optString("url")
                if (url.isBlank()) continue // a ciphered stream needs the web player's script; skipped
                val mime = f.optString("mimeType")
                val codecs = Regex("codecs=\"([^\"]*)\"").find(mime)?.groupValues?.get(1).orEmpty()
                val isVideo = mime.startsWith("video/")
                val hasAudio = !isVideo || codecs.contains("mp4a") || codecs.contains("opus") || codecs.contains(",")
                out += Stream(f.optInt("itag"), url, mime.substringBefore(';'), f.optInt("height"), f.optInt("bitrate"), isVideo, hasAudio, codecs)
            }
        }
        add(sd?.optJSONArray("formats"))
        add(sd?.optJSONArray("adaptiveFormats"))
        return Video(id, d?.optString("title").orEmpty(), d?.optString("author").orEmpty(), d?.optString("lengthSeconds")?.toIntOrNull() ?: 0, out)
    }

    /**
     * What to play at [maxHeight]: one stream holding picture and sound when YouTube offers it at
     * that height, else the best MP4 picture-only stream ≤ maxHeight plus the best M4A sound stream.
     */
    fun choose(v: Video, maxHeight: Int): Pair<Stream, Stream?> {
        // ⛔ Picture and sound in ONE stream first when capped: separate (adaptive) streams stop with
        // 403 after their first MiB without a proof-of-origin token (720p+ then goes through WebYt).
        val muxed = v.streams.filter { it.hasVideo && it.hasAudio }.maxByOrNull { it.height }
        if (muxed != null && (v.capped || muxed.height >= maxHeight)) return muxed to null
        val video = v.streams.filter { it.hasVideo && !it.hasAudio && it.mime == "video/mp4" && it.codecs.startsWith("avc1") && it.height in 1..maxHeight }
            .maxWithOrNull(compareBy({ it.height }, { it.bitrate }))
        val audio = v.streams.filter { !it.hasVideo && it.mime == "audio/mp4" }.maxByOrNull { it.bitrate }
        if (video != null && audio != null) return video to audio
        throw YtError("ویدیوی قابل پخشی پیدا نشد")
    }

    fun heights(v: Video): List<Int> = v.streams
        .filter { (it.hasVideo && it.hasAudio) || (!v.capped && it.hasVideo && it.mime == "video/mp4" && it.codecs.startsWith("avc1")) }
        .map { it.height }.filter { it in 1..1080 }.distinct().sortedDescending()

    /** One row of the TV home. */
    /** A home row; [query]/[sp] are the search it came from, so its grid can load more («بیشتر»). */
    data class Row(val title: String, val items: List<SearchHit>, val query: String = "", val sp: String? = null, val next: String? = null)

    /**
     * The TV home as named rows (this week's most viewed per subject), Persian-first, plus one global
     * row and one rotating «پیشنهادی». YouTube removed the real Trending feed, so each row is a
     * most-viewed-this-week search (sp=CAMSAggD); shorts (<60 s) are dropped and ids are unique per row.
     */
    fun homeRows(): List<Row> = homeRows("ir", emptySet())

    /** One subject the home can show, with the search for Iranian ([ir]) and for worldwide ([global]) video. */
    data class Topic(val key: String, val label: String, val ir: String, val global: String)

    /** The topics the first-run setup offers; the first is always on. */
    // The «ir» query is deliberately qualified with ایرانی/فارسی/ایران: a bare term like «موزیک ویدیو»
    // on gl=US returns a lot of Arabic (the two languages share the script and there is no Iran region
    // bias), so the Iranian home rows were filling with Arabic. The qualifier keeps them Persian.
    val TOPICS = listOf(
        Topic("popular", "پربازدیدها", "ویدیو ایرانی", "viral video"),
        Topic("music", "موسیقی", "موزیک ویدیو ایرانی", "music video"),
        Topic("film", "فیلم و سریال", "فیلم ایرانی", "movie trailer"),
        Topic("sport", "ورزش", "فوتبال ایران", "football highlights"),
        Topic("news", "خبر و مستند", "مستند ایرانی", "documentary"),
        Topic("comedy", "طنز", "طنز ایرانی", "comedy"),
        Topic("cooking", "آشپزی", "آشپزی ایرانی", "cooking"),
        Topic("game", "بازی", "گیم فارسی", "gameplay"),
        Topic("science", "علمی", "علمی فارسی", "science explained"),
    )

    /**
     * The TV home as named rows for the viewer's [region] ("ir" | "global" | "both") and chosen
     * [topicKeys] (empty = every topic). Each row is a most-viewed-this-week search (sp=CAMSAggD),
     * Persian for Iran and English for the world; "both" shows the Iranian row then a worldwide one.
     * Shorts (<60 s) are dropped and ids are unique across the whole home.
     */
    fun homeRows(region: String, topicKeys: Set<String>): List<Row> {
        val seen = HashSet<String>()
        val out = ArrayList<Row>()
        val topics = TOPICS.filter { topicKeys.isEmpty() || it.key in topicKeys }.ifEmpty { listOf(TOPICS.first()) }
        fun add(title: String, q: String) {
            val page = runCatching { searchPage(q, "CAMSAggD") }.getOrNull() ?: return
            val items = page.items.filter { lengthSeconds(it.length) >= 60 && seen.add(it.id) }.take(16)
            if (items.size >= 4) out += Row(title, items, q, "CAMSAggD", page.next)
        }
        for (t in topics) when (region) {
            "global" -> add(t.label, t.global)
            "both" -> { add("${t.label} (ایران)", t.ir); add("${t.label} (جهان)", t.global) }
            else -> add(t.label, t.ir)
        }
        return out
    }

    /** The number in [s] from its digits of any script (hl=fa gives Persian digits). */
    internal fun digits(s: String): Long? = s.filter { it.isDigit() }.takeIf { it.isNotEmpty() }
        ?.fold(0L) { acc, c -> acc * 10 + Character.getNumericValue(c) }

    internal fun lengthSeconds(s: String): Int =
        s.split(':').mapNotNull { digits(it)?.toInt() }.fold(0) { acc, n -> acc * 60 + n }

    /**
     * A view count from abbreviated text like «۷٫۷ میلیون» / «187 هزار» / «921» (the new lockup rows
     * give it abbreviated, not the full «۱٬۲۰۰٬۰۰۰ بازدید»). Reads the leading number (with a decimal)
     * and a Persian/English multiplier word. Best-effort — only used to show a rounded views line.
     */
    internal fun parseCount(s: String): Long {
        val t = s.map { c -> if (Character.isDigit(c)) ('0' + Character.getNumericValue(c)) else c }.joinToString("")
        val num = Regex("""\d+(?:[.,]\d+)?""").find(t)?.value?.replace(',', '.')?.toDoubleOrNull() ?: return digits(s) ?: 0L
        val mult = when {
            "میلیارد" in s || "billion" in s.lowercase() -> 1_000_000_000.0
            "میلیون" in s || "million" in s.lowercase() || Regex("""\bM\b""").containsMatchIn(s) -> 1_000_000.0
            "هزار" in s || "thousand" in s.lowercase() || Regex("""\bK\b""").containsMatchIn(s) -> 1_000.0
            else -> 1.0
        }
        return (num * mult).toLong()
    }

    /** A public thumbnail for [id] (host kept out of plain constants; fetched through [Front] like every other image). */
    fun thumbUrl(id: String): String = "https://${H.YTIMG}/vi/$id/hqdefault.jpg"

    /**
     * Videos to play next (YouTube's own "watch next" list), for autoplay. Uses the `next` endpoint's
     * `compactVideoRenderer` items; shorts (<60 s) and [exclude] are dropped. Empty on failure — the
     * caller falls back to a search.
     */
    fun related(id: String, exclude: Set<String> = emptySet()): List<SearchHit> {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250312.04.00").put("hl", "fa").put("gl", "US")
        val body = JSONObject().put("videoId", id).put("context", JSONObject().put("client", client))
        val j = runCatching {
            post("next", body, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0 Safari/537.36")
        }.getOrElse { return emptyList() }
        // Drop shorts only when the length is known AND under a minute; an unknown length must NOT drop
        // the item, or a parse miss would empty the list and kill autoplay again.
        return parseCompact(j).filter { it.id != id && it.id !in exclude && (it.length.isBlank() || lengthSeconds(it.length) >= 60) }
    }

    internal fun parseCompact(j: JSONObject): List<SearchHit> {
        val hits = mutableListOf<SearchHit>()
        fun text(o: JSONObject?): String {
            if (o == null) return ""
            o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
            val runs = o.optJSONArray("runs") ?: return ""
            return (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") }
        }
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("compactVideoRenderer")?.let { v ->
                        val id = v.optString("videoId")
                        if (ID.matches(id)) {
                            val th = v.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                            val author = text(v.optJSONObject("longBylineText")).ifBlank { text(v.optJSONObject("shortBylineText")) }
                            val vc = text(v.optJSONObject("viewCountText")).ifBlank { text(v.optJSONObject("shortViewCountText")) }
                            hits += SearchHit(id, text(v.optJSONObject("title")), author, text(v.optJSONObject("lengthText")),
                                th?.let { it.getJSONObject(it.length() - 1).optString("url") }.orEmpty(), digits(vc) ?: 0L)
                        }
                        return
                    }
                    // YouTube's current "watch next" item (2026): the old compactVideoRenderer is gone,
                    // replaced by lockupViewModel — without this branch [related] was always empty, which
                    // is why autoplay stopped working.
                    x.optJSONObject("lockupViewModel")?.let { lv ->
                        if (lv.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                            val id = lv.optString("contentId")
                            if (ID.matches(id)) hits += parseLockup(id, lv)
                        }
                        return
                    }
                    for (k in x.keys()) walk(x.opt(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        return hits.distinctBy { it.id }
    }

    /** One SearchHit from a lockupViewModel (the current watch-next / grid item shape). */
    internal fun parseLockup(id: String, lv: JSONObject): SearchHit {
        val md = lv.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = md?.optJSONObject("title")?.optString("content").orEmpty()
        val parts = mutableListOf<String>()
        md?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")?.let { rows ->
            for (r in 0 until rows.length()) {
                rows.getJSONObject(r).optJSONArray("metadataParts")?.let { mp ->
                    for (p in 0 until mp.length()) {
                        val t = mp.getJSONObject(p).optJSONObject("text")?.optString("content").orEmpty()
                        if (t.isNotBlank()) parts += t
                    }
                }
            }
        }
        val author = parts.getOrNull(0).orEmpty()
        // The count is the first part after the channel that is not an age: a playlist row's second part can be
        // «۱ سال پیش» (which read as «۱ بازدید»), while watch-next writes the count bare («۷٫۷ میلیون»).
        val views = parts.drop(1).firstOrNull { t -> "پیش" !in t && "ago" !in t.lowercase() && t.any { it.isDigit() } }?.let { parseCount(it) } ?: 0L
        val tv = lv.optJSONObject("contentImage")?.optJSONObject("thumbnailViewModel")
        val thumb = tv?.optJSONObject("image")?.optJSONArray("sources")?.let { if (it.length() > 0) it.getJSONObject(it.length() - 1).optString("url") else "" }.orEmpty()
        var length = ""
        tv?.optJSONArray("overlays")?.let { ov ->
            loop@ for (i in 0 until ov.length()) {
                val badges = ov.getJSONObject(i).optJSONObject("thumbnailBottomOverlayViewModel")?.optJSONArray("badges") ?: continue
                for (b in 0 until badges.length()) {
                    val t = badges.getJSONObject(b).optJSONObject("thumbnailBadgeViewModel")?.optString("text").orEmpty()
                    if (Regex("""^\d+:\d{2}(?::\d{2})?$""").matches(t)) { length = t; break@loop }
                }
            }
        }
        return SearchHit(id, title, author, length, thumb, views)
    }

    fun search(q: String): List<SearchHit> = search(q, null)

    /** One page of results and the token for the next one (null at the end). */
    data class Page(val items: List<SearchHit>, val next: String?)

    /** Where and in which language to search: YouTube's `hl`/`gl` (gl=IR returns nothing, so Persian uses US). */
    data class Locale(val label: String, val hl: String, val gl: String)
    val LOCALES = listOf(
        Locale("فارسی", "fa", "US"), Locale("انگلیسی", "en", "US"), Locale("ترکی", "tr", "TR"),
        Locale("عربی", "ar", "AE"), Locale("آلمانی", "de", "DE"), Locale("فرانسوی", "fr", "FR"),
        Locale("هندی", "hi", "IN"), Locale("کره‌ای", "ko", "KR"),
    )

    /**
     * Advanced-search options, turned into YouTube's own `sp` filter (a small protobuf: field 1 = sort,
     * field 2 = filters {1 upload date, 2 type, 3 duration, 4 HD}). Checked against the two values the
     * app already used: CAMSAggD = sort by views + this week, EgIQAw== = playlists only.
     */
    data class Filters(
        val sort: Int = 0,      // 0 relevance · 2 newest · 3 most viewed
        val date: Int = 0,      // 0 any · 2 today · 3 this week · 4 this month · 5 this year
        val type: Int = 0,      // 0 any · 1 video · 3 playlist/series
        val duration: Int = 0,  // 0 any · 1 short (<4 min) · 3 medium (4–20) · 2 long (>20 min)
        val hd: Boolean = false,
        val locale: Locale? = null,
    ) {
        val isDefault get() = sort == 0 && date == 0 && type == 0 && duration == 0 && !hd && locale == null
        fun sp(): String? {
            val inner = java.io.ByteArrayOutputStream()
            if (date != 0) { inner.write(0x08); inner.write(date) }
            if (type != 0) { inner.write(0x10); inner.write(type) }
            if (duration != 0) { inner.write(0x18); inner.write(duration) }
            if (hd) { inner.write(0x20); inner.write(1) }
            val out = java.io.ByteArrayOutputStream()
            if (sort != 0) { out.write(0x08); out.write(sort) }
            val f = inner.toByteArray()
            if (f.isNotEmpty()) { out.write(0x12); out.write(f.size); out.write(f) }
            val b = out.toByteArray()
            @OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
            return if (b.isEmpty()) null else kotlin.io.encoding.Base64.Default.encode(b)
        }
    }

    /**
     * A page of search results: the first one for [q] (with [sp] and [locale]), or the page after [continuation].
     * ⚠ The app used to show only the first page (~20) everywhere, so a category like «فیلم و سریال» ended
     * after a screenful («تعداد بیشتر نشون نمیده»). The next page's token comes in a
     * continuationItemRenderer.
     */
    fun searchPage(q: String, sp: String?, continuation: String? = null, locale: Locale? = null): Page {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250312.04.00")
            .put("hl", locale?.hl ?: "fa").put("gl", locale?.gl ?: "US")
        val body = JSONObject().put("context", JSONObject().put("client", client))
        if (continuation != null) body.put("continuation", continuation)
        else { body.put("query", q); sp?.let { body.put("params", it) } }
        val j = post("search", body, WEB_UA)
        return Page(parseSearch(j), nextToken(j))
    }

    /** The search answer's next-page token. */
    internal fun nextToken(j: JSONObject): String? {
        var found: String? = null
        fun walk(x: Any?) {
            if (found != null) return
            when (x) {
                is JSONObject -> {
                    (x.optJSONObject("continuationItemRenderer") ?: x.optJSONObject("continuationItemViewModel"))?.let { found = findToken(it); return }
                    for (k in x.keys()) walk(x.opt(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        return found
    }

    private fun search(q: String, sp: String?): List<SearchHit> {
        // ⛔ gl=IR returns no results at all, only «امتحان مجدد» (measured 2026-11-30); US gives 15.
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250312.04.00").put("hl", "fa").put("gl", "US")
        val body = JSONObject().put("query", q).put("context", JSONObject().put("client", client))
        sp?.let { body.put("params", it) }
        val j = post("search", body,
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0 Safari/537.36")
        return parseSearch(j)
    }

    internal fun parseSearch(j: JSONObject): List<SearchHit> {
        val hits = mutableListOf<SearchHit>()
        fun text(o: JSONObject?): String {
            if (o == null) return ""
            o.optString("simpleText").takeIf { it.isNotBlank() }?.let { return it }
            val runs = o.optJSONArray("runs") ?: return ""
            return (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") }
        }
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("videoRenderer")?.let { v ->
                        val id = v.optString("videoId")
                        if (ID.matches(id)) {
                            val th = v.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
                            hits += SearchHit(id, text(v.optJSONObject("title")), text(v.optJSONObject(app.tubereway.net.H.CH)),
                                text(v.optJSONObject("lengthText")),
                                th?.let { it.getJSONObject(it.length() - 1).optString("url") }.orEmpty(),
                                digits(text(v.optJSONObject("viewCountText"))) ?: 0L)
                        }
                        return
                    }
                    // Shorts come as shortsLockupViewModel (the «کلیپ کوتاه» filter returns mostly these, so
                    // without this branch that search came back nearly empty). They play like any video.
                    x.optJSONObject("shortsLockupViewModel")?.let { sv ->
                        val id = sv.optJSONObject("onTap")?.optJSONObject("innertubeCommand")?.optJSONObject("reelWatchEndpoint")?.optString("videoId").orEmpty()
                        if (ID.matches(id)) {
                            val md = sv.optJSONObject("overlayMetadata")
                            hits += SearchHit(id, md?.optJSONObject("primaryText")?.optString("content").orEmpty(), "", "کوتاه",
                                "https://${H.YTIMG}/vi/$id/hqdefault.jpg", md?.optJSONObject("secondaryText")?.optString("content")?.let { parseCount(it) } ?: 0L)
                        }
                        return
                    }
                    // Same migration as watch-next: if search/home ever return the new lockup shape,
                    // keep reading them so the grid never silently empties.
                    x.optJSONObject("lockupViewModel")?.let { lv ->
                        if (lv.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                            val id = lv.optString("contentId")
                            if (ID.matches(id)) hits += parseLockup(id, lv)
                        }
                        return
                    }
                    for (k in x.keys()) walk(x.opt(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        return hits.distinctBy { it.id }
    }

    // ================= Series and playlists =================

    /** Search filter «playlists only» (YouTube's own `sp` value). */
    private const val SP_PLAYLISTS = "EgIQAw=="

    /** Playlists and series (YouTube «SHOW») for [q], each as a card with [SearchHit.list] set. */
    fun searchLists(q: String): List<SearchHit> {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250312.04.00").put("hl", "fa").put("gl", "US")
        val body = JSONObject().put("query", q).put("context", JSONObject().put("client", client)).put("params", SP_PLAYLISTS)
        return parseLists(post("search", body, WEB_UA))
    }

    private const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0 Safari/537.36"

    internal fun parseLists(j: JSONObject): List<SearchHit> {
        val out = mutableListOf<SearchHit>()
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("lockupViewModel")?.let { lv ->
                        val type = lv.optString("contentType")
                        val id = lv.optString("contentId")
                        if ((type == "LOCKUP_CONTENT_TYPE_PLAYLIST" || type == "LOCKUP_CONTENT_TYPE_SHOW") && id.isNotBlank()) parseListLockup(id, lv)?.let { out += it }
                        return
                    }
                    for (k in x.keys()) walk(x.opt(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        return out.distinctBy { it.id }
    }

    /** A playlist card: title, channel, cover and «۲۶۷ قسمت» / «۱۲ ویدیو» from the badge; null when it holds one video or fewer. */
    internal fun parseListLockup(id: String, lv: JSONObject): SearchHit? {
        val md = lv.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = md?.optJSONObject("title")?.optString("content").orEmpty()
        val author = md?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
            ?.optJSONObject(0)?.optJSONArray("metadataParts")?.optJSONObject(0)?.optJSONObject("text")?.optString("content").orEmpty()
        val tv = lv.optJSONObject("contentImage")?.optJSONObject("collectionThumbnailViewModel")
            ?.optJSONObject("primaryThumbnail")?.optJSONObject("thumbnailViewModel")
        val thumb = tv?.optJSONObject("image")?.optJSONArray("sources")?.let { if (it.length() > 0) it.getJSONObject(it.length() - 1).optString("url") else "" }.orEmpty()
        var count = ""
        tv?.optJSONArray("overlays")?.let { ov ->
            for (i in 0 until ov.length()) {
                val badges = ov.getJSONObject(i).optJSONObject("thumbnailOverlayBadgeViewModel")?.optJSONArray("thumbnailBadges") ?: continue
                for (b in 0 until badges.length()) {
                    val t = badges.getJSONObject(b).optJSONObject("thumbnailBadgeViewModel")?.optString("text").orEmpty()
                    if (t.isNotBlank()) { count = t; break }
                }
                if (count.isNotBlank()) break
            }
        }
        val n = digits(count) ?: 0L
        if (title.isBlank() || n in 0..1 && count.isNotBlank()) return null
        return SearchHit(id, title, author, count, thumb, 0, list = true)
    }

    /**
     * Every video of playlist [id], in order (up to [maxPages] pages of 100). Read with `browse VL<id>`;
     * the items are lockupViewModel videos and the next page's token sits in a continuationItemViewModel
     * (measured 12-05: a 267-episode series came back as 100 + 100 + 67).
     */
    fun playlist(id: String, maxPages: Int = 6): List<SearchHit> {
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", "2.20250312.04.00").put("hl", "fa").put("gl", "US")
        val all = mutableListOf<SearchHit>()
        var body = JSONObject().put("browseId", "VL$id").put("context", JSONObject().put("client", client))
        repeat(maxPages) {
            val j = post("browse", body, WEB_UA)
            val (items, next) = parsePlaylistPage(j)
            all += items
            if (next == null || items.isEmpty()) return all.distinctBy { it.id }
            body = JSONObject().put("continuation", next).put("context", JSONObject().put("client", client))
        }
        return all.distinctBy { it.id }
    }

    /** One page of a playlist: its videos and the next page's token (or null). */
    internal fun parsePlaylistPage(j: JSONObject): Pair<List<SearchHit>, String?> {
        val items = mutableListOf<SearchHit>()
        var next: String? = null
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("lockupViewModel")?.let { lv ->
                        if (lv.optString("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO") {
                            val vid = lv.optString("contentId")
                            if (ID.matches(vid)) items += parseLockup(vid, lv)
                        }
                        return
                    }
                    (x.optJSONObject("continuationItemViewModel") ?: x.optJSONObject("continuationItemRenderer"))?.let { c ->
                        if (next == null) next = findToken(c)
                        return
                    }
                    for (k in x.keys()) walk(x.opt(k))
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        return items to next
    }

    private fun findToken(x: Any?): String? = when (x) {
        is JSONObject -> x.optJSONObject("continuationCommand")?.optString("token")?.takeIf { it.isNotBlank() }
            ?: x.keys().asSequence().firstNotNullOfOrNull { findToken(x.opt(it)) }
        is JSONArray -> (0 until x.length()).firstNotNullOfOrNull { findToken(x.opt(it)) }
        else -> null
    }
}
