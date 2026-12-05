package app.tubereway.play

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.tubereway.BuildConfig
import app.tubereway.net.ChunkedSource
import app.tubereway.net.Front
import app.tubereway.sabr.SabrDataSource
import app.tubereway.sabr.SabrException
import app.tubereway.sabr.SabrSession
import app.tubereway.yt.SearchHit
import app.tubereway.yt.Video
import app.tubereway.yt.WebYt
import app.tubereway.yt.Yt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Plays one YouTube video by id, the best way available, with no UI in it — the phone screen and a
 * future TV (D-pad) screen both drive this and only read [state].
 *
 * Order: the app client's one-stream 360p starts at once; 720p and up comes over SABR
 * ([WebYt.session]) and is switched in at the same position when ready; a SABR error gets one fresh
 * session, then 360p again. When ANDROID_VR's streams are not capped (a trusted line), every quality
 * plays straight from googlevideo and SABR is not needed.
 */
@UnstableApi
class Playback private constructor(private val ctx: Context) {

    private val scope = CoroutineScope(Dispatchers.Main.immediate + kotlinx.coroutines.SupervisorJob())

    companion object {
        @Volatile private var instance: Playback? = null
        /** One shared instance for the whole process, so the grid screen and the player screen use the same ExoPlayer. */
        fun get(context: Context): Playback =
            instance ?: synchronized(this) { instance ?: Playback(context.applicationContext).also { instance = it } }
    }


    data class State(
        val videoId: String? = null,
        val video: Video? = null,
        val busy: Boolean = false,
        val preparingHigh: Boolean = false,
        val heights: List<Int> = emptyList(),
        val playingHeight: Int = 0,
        val wantedHeight: Int = 720,
        val error: String? = null,
        val note: String? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    // A decoder that fails to start hands over to the next one (software): measured on an emulator
    // whose hardware H.264 decoder failed with 0x80000000; cheap TV boxes and old phones do the same.
    //
    // ⚠ Buffer: Media3's default keeps 50 s ahead and starts after 2.5 s. On a mobile line in Iran the
    // speed swings a lot, so 50 s ran dry at every dip and the picture stopped. Now it reads up to 90 s
    // ahead (at least 30 s before it rests), starts after 1.5 s, resumes a stall once 3 s are back, and
    // keeps the last 20 s so a short rewind plays at once.
    val player: ExoPlayer = ExoPlayer.Builder(ctx, DefaultRenderersFactory(ctx).setEnableDecoderFallback(true))
        .setLoadControl(
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(30_000, 90_000, 1_500, 3_000)
                .setBackBuffer(20_000, true)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build(),
        )
        .build()

    // Stall watch: a progressive stream has no automatic quality switching, so when the line cannot
    // keep up with the chosen quality the picture stops again and again. Three stalls inside 90 s
    // (not counting a seek or the first start) step the quality down one level.
    private val stalls = ArrayDeque<Long>()
    private var wasReady = false
    private var lastSeekAt = 0L
    /**
     * ⚠ «همیشه دقیقه یک قطع میشه»: 720p over SABR needs a proof-of-origin token, and a token minted from an
     * Iranian address is refused — YouTube then serves about a minute and stops (measured: the cut came at
     * 1:05 every time, then 360p took over). That cut-and-switch on every video is worse than steady 360p, so
     * once SABR has died like that the app stops trying it on its own for 12 hours; picking 720 in the menu
     * still tries (the viewer's choice), and a line where direct 720 plays to the end is unaffected.
     */
    private val sabrPrefs by lazy { ctx.getSharedPreferences("playback", Context.MODE_PRIVATE) }
    private fun sabrBroken(): Boolean = System.currentTimeMillis() < sabrPrefs.getLong("sabr_broken_until", 0)
    private fun markSabrBroken() { runCatching { sabrPrefs.edit().putLong("sabr_broken_until", System.currentTimeMillis() + 12 * 3600_000L).apply() } }
    private fun markSabrOk() { runCatching { sabrPrefs.edit().remove("sabr_broken_until").apply() } }

    /** The viewer chose a quality in the menu for this video: no automatic step-down then. */
    private var userPicked = false
    /** Fresh 360p links fetched after a refusal, for this video. */
    private var floorRefreshes = 0

    private val direct = ChunkedSource.Factory(OkHttpDataSource.Factory(Front.callFactory).setUserAgent("Mozilla/5.0"))
    private var sabr: SabrSession? = null
    /** The card being played, so «ادامهٔ تماشا» can store its title/thumb and the player can resume it. */
    var currentHit: SearchHit? = null
    /** The episodes of the series being watched, in order (empty when a single video was opened). */
    var queue: List<SearchHit> = emptyList()
    private var playingSabr = false
    private var sabrRetried = false
    private var directRetried = false
    /** Playing the tokenless 360p floor (itag 18) — it runs to the end, so a further error is a real dead end. */
    private var directFloor = false
    private var debugJob: Job? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) = onError(e)
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) _state.update { it.copy(error = null) } }
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) lastSeekAt = System.currentTimeMillis()
            }
            override fun onPlaybackStateChanged(state: Int) = onStateForStalls(state)
        })
        if (BuildConfig.DEBUG) debugJob = scope.launch {
            while (isActive) {
                delay(15_000)
                val s = _state.value
                android.util.Log.d("TubeRewayPlay", "pos=${player.currentPosition / 1000}s state=${player.playbackState} playing=${player.isPlaying} " +
                    "height=${s.playingHeight} sabr=$playingSabr size=${player.videoSize.width}x${player.videoSize.height}")
            }
        }
    }

    private fun onStateForStalls(state: Int) {
        val now = System.currentTimeMillis()
        when (state) {
            Player.STATE_READY -> wasReady = true
            Player.STATE_BUFFERING -> {
                if (!wasReady || !player.playWhenReady || now - lastSeekAt < 3_000) return
                stalls.addLast(now)
                while (stalls.isNotEmpty() && now - stalls.first() > 90_000) stalls.removeFirst()
                if (stalls.size >= 3) stepDown()
            }
            else -> {}
        }
    }

    /** One quality level lower than what plays now (never below 360p), after repeated stalls. */
    private fun stepDown() {
        stalls.clear()
        // A quality the viewer picked by hand is theirs: stepping it down looked like «اجازه نمیده»
        if (userPicked) return
        val cur = _state.value.playingHeight
        val lower = heights().filter { it in 360 until cur }.maxOrNull() ?: return
        _state.update { it.copy(wantedHeight = lower, note = null) }
        runCatching { apply(lower, position) }
        _state.update { it.copy(note = "اینترنت کند است؛ کیفیت روی ${lower}p رفت") }
    }

    private fun setSource(ms: MediaSource, at: Long) {
        stalls.clear(); wasReady = false
        player.setMediaSource(ms, at)
        player.prepare()
        player.playWhenReady = true
    }

    /** The ANDROID itag-18 answer used as the 360p floor after a cut (the answer in [State.video] is kept). */
    private var floorVideo: Video? = null
    /** Heights a SABR session offered for this video — remembered after the session is dropped, so the menu keeps 720. */
    private var sabrHeights: List<Int> = emptyList()

    // ⚠ The quality menu used to lose 720p once playback fell back to 360p: the SABR session was dropped and
    // the floor answer replaced the video, so only «360» was left to pick («وقتی ۳۶۰ میشه و دستی
    // می‌خوام ۷۲۰ کنم، اجازه نمیده»). Now the heights of everything seen for this video stay, and when the
    // video is capped 720 is always offered — picking it fetches a fresh session ([setQuality]).
    private fun heights(): List<Int> {
        val v = _state.value.video
        val hs = (v?.let { Yt.heights(it) } ?: emptyList()) + sabrHeights + (sabr?.let { WebYt.heights(it) } ?: emptyList()) +
            (if (v != null && v.capped) listOf(720) else emptyList())
        return hs.filter { it in 1..1080 }.distinct().sortedDescending()
    }

    private fun playDirect(v: Video, h: Int, at: Long) {
        val (a, b) = Yt.choose(v, h)
        val f = ProgressiveMediaSource.Factory(direct)
        setSource(if (b == null) f.createMediaSource(MediaItem.fromUri(a.url))
        else MergingMediaSource(f.createMediaSource(MediaItem.fromUri(a.url)), f.createMediaSource(MediaItem.fromUri(b.url))), at)
        playingSabr = false
        _state.update { it.copy(playingHeight = a.height, heights = heights()) }
    }

    private fun playSabr(s: SabrSession, h: Int, at: Long): Boolean {
        val (vf, af) = WebYt.choose(s, h) ?: return false
        val f = ProgressiveMediaSource.Factory(SabrDataSource.Factory(s))
        setSource(MergingMediaSource(
            f.createMediaSource(MediaItem.fromUri(SabrDataSource.uri(vf.itag))),
            f.createMediaSource(MediaItem.fromUri(SabrDataSource.uri(af.itag)))), at)
        playingSabr = true
        sabrHeights = WebYt.heights(s)
        _state.update { it.copy(playingHeight = vf.height, heights = heights()) }
        return true
    }

    private fun apply(h: Int, at: Long) {
        val v = _state.value.video; val s = sabr
        val directMax = v?.let { Yt.heights(it).maxOrNull() } ?: 0
        val fl = floorVideo
        when {
            s != null && h > directMax && playSabr(s, h, at) -> Unit
            // Higher than the direct streams give and no session: fetch one now (the menu offered it).
            s == null && h > directMax && v != null -> upgrade(h, at)
            // 360 or lower after a cut: the floor that plays to the end, not the capped answer's own 360p.
            fl != null && h <= 360 -> playDirect(fl, h, at)
            v != null -> playDirect(v, h, at)
            s != null -> playSabr(s, h, at)
        }
    }

    /** The viewer picked [h] above the direct streams: get a fresh SABR session and switch at the current spot. */
    private fun upgrade(h: Int, at: Long) {
        val id = _state.value.videoId ?: return
        _state.update { it.copy(preparingHigh = true, note = "در حال آماده کردن ${h}p…") }
        scope.launch {
            var err: String? = null
            val sess = runCatching { WebYt.session(ctx.applicationContext, id) }.onFailure { err = it.message }.getOrNull()
            if (_state.value.videoId != id) return@launch
            _state.update { it.copy(preparingHigh = false) }
            if (sess != null) {
                sabr = sess; sabrRetried = false; directFloor = false
                if (runCatching { playSabr(sess, h, position) }.getOrDefault(false)) {
                    _state.update { it.copy(note = null, error = null) }
                    return@launch
                }
            }
            _state.update { it.copy(note = "${h}p آماده نشد" + (err?.let { e -> " — علت: $e" } ?: "") + "؛ ${it.playingHeight}p پخش می‌شود") }
        }
    }

    private val position get() = player.currentPosition.coerceAtLeast(0)

    /** mm:ss (or h:mm:ss) from a whole-second length, for a history entry opened from a bare link. */
    private fun clock(sec: Int): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Opens [id] (an 11-character video id) and starts playing it. */
    fun open(id: String) {
        sabr = null; sabrRetried = false; directRetried = false; directFloor = false
        floorVideo = null; sabrHeights = emptyList(); userPicked = false; floorRefreshes = 0
        player.stop()
        val resumeAt = runCatching { ContinueWatching.positionOf(ctx, id) }.getOrDefault(0L)
        _state.update { State(videoId = id, busy = true, wantedHeight = it.wantedHeight) }
        scope.launch {
            val v = runCatching { withContext(Dispatchers.IO) { Yt.player(id) } }.getOrNull()
            if (_state.value.videoId != id) return@launch
            _state.update { it.copy(video = v) }
            if (v != null) runCatching {
                val base = currentHit
                History.add(ctx, SearchHit(
                    id,
                    v.title.ifBlank { base?.title.orEmpty() },
                    v.author.ifBlank { base?.author.orEmpty() },
                    base?.length?.takeIf { it.isNotBlank() } ?: clock(v.seconds),
                    base?.thumb?.takeIf { it.isNotBlank() } ?: Yt.thumbUrl(id),
                    base?.views ?: 0L,
                ))
            }

            // ① Play the best DIRECT stream AT ONCE — never block on the token/SABR pipeline. On a trusted
            // line this is already 720p/1080p; otherwise it is the tokenless 360p floor (itag 18). The old
            // 0.9 path fetched the SABR session FIRST (BotGuard + a 2.5 MB n-solver, up to minutes) before
            // anything played, so a slow or refused token left the screen black with no fallback — which is
            // seen on both home and mobile lines. A one-time switch up to 720p is far better than that.
            if (v != null) {
                _state.update { it.copy(busy = false) }
                runCatching { playDirect(v, _state.value.wantedHeight, resumeAt) }.onFailure { e -> _state.update { it.copy(error = e.message) } }
            }

            // ② If the wanted quality is higher than the direct streams give, fetch the SABR session in the
            // BACKGROUND and switch up at the current position when it is ready. A failure just leaves the
            // direct stream playing — the picture never goes away.
            val directMax = v?.let { Yt.heights(it).maxOrNull() } ?: 0
            val wantHigh = _state.value.wantedHeight > directMax && !(sabrBroken() && v != null)
            if (!wantHigh) {
                if (v == null) _state.update { it.copy(busy = false, error = "پخش نشد") }
                return@launch
            }
            _state.update { it.copy(preparingHigh = true) }
            var sess: SabrSession? = null
            var sabrErr: String? = null
            for (attempt in 0..1) {
                if (_state.value.videoId != id) return@launch
                sess = runCatching { WebYt.session(ctx.applicationContext, id) }
                    .onFailure { sabrErr = it.message; if (BuildConfig.DEBUG) android.util.Log.w("TubeReway", "SABR try $attempt: ${it.message}") }
                    .getOrNull()
                if (sess != null) break
            }
            if (_state.value.videoId != id) return@launch
            _state.update { it.copy(preparingHigh = false) }
            val s = sess
            if (s != null) {
                sabr = s
                val at = position // keep the spot the direct stream has reached
                if (runCatching { playSabr(s, _state.value.wantedHeight, at) }.getOrDefault(false)) {
                    _state.update { it.copy(busy = false, note = null, heights = heights()) }
                    return@launch
                }
            }
            // SABR unavailable (token refused, no network, device blocked): the direct stream keeps playing.
            // The exact reason is put in the note so it can be read off the screen when 720p is missing.
            _state.update { it.copy(busy = false) }
            if (v == null) _state.update { it.copy(error = "پخش نشد" + (sabrErr?.let { e -> "؛ $e" } ?: "")) }
            else if (_state.value.wantedHeight > _state.value.playingHeight)
                _state.update { it.copy(note = "۷۲۰ آماده نشد" + (sabrErr?.let { e -> " — علت: $e" } ?: "") + "؛ ${it.playingHeight}p پخش می‌شود") }
        }
    }

    /** Switches to [h] (a height from [State.heights]) at the current position. */
    fun setQuality(h: Int) {
        userPicked = true
        // A manual pick is a fresh try: the retry budget of the automatic path does not apply to it.
        sabrRetried = false
        _state.update { it.copy(wantedHeight = h, note = null) }
        runCatching { apply(h, position) }
    }

    private fun fallbackToDirect(at: Long) {
        val v = _state.value.video ?: run { _state.update { it.copy(error = "پخش قطع شد") }; return }
        directFloor = true
        // ⚠ The SABR session that just failed is dead. It used to stay in [sabr], so picking 720 afterwards
        // replayed that dead session, failed at once and dropped straight back to 360 («۷۲۰ رو انتخاب میکنم
        // ولی نمیشه»). Dropping it makes a manual 720 fetch a fresh session ([upgrade]).
        sabr = null
        if (v.streams.any { it.itag == 18 }) {
            playDirect(v, 360, at)
            _state.update { it.copy(error = null, note = "کیفیت بالا قطع شد؛ ${it.playingHeight}p پخش می‌شود") }
            return
        }
        // The answer in use has no muxed 360p (a VISIONOS/VR answer): its own 360p is capped like the stream
        // that just broke, so play the ANDROID client's itag 18, which runs to the end.
        val id = _state.value.videoId ?: return
        scope.launch {
            val f = runCatching { withContext(Dispatchers.IO) { Yt.floor(id) } }.getOrNull()
            if (_state.value.videoId != id) return@launch
            if (f != null) {
                floorVideo = f
                playDirect(f, 360, at)
                _state.update { it.copy(error = null, note = "کیفیت بالا قطع شد؛ ${it.playingHeight}p پخش می‌شود") }
            } else {
                playDirect(v, 360, at)
                _state.update { it.copy(error = null, note = "کیفیت بالا قطع شد؛ ${it.playingHeight}p پخش می‌شود") }
            }
        }
    }

    private fun onError(e: PlaybackException) {
        val id = _state.value.videoId ?: return
        val at = position
        if (!playingSabr) {
            if (!directRetried) { directRetried = true; player.prepare(); return } // a decoder that failed to start often starts on the second try
            // The tokenless 360p floor plays to the end, so if IT failed this is a real dead end.
            if (directFloor) {
                val dns = generateSequence(e as Throwable) { it.cause }.any { it.message?.contains("NODE_DNS") == true }
                val code = generateSequence(e as Throwable) { it.cause }
                    .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
                // The 360p link itself was refused mid-play.
                // A link expires or is cut per session: ask for a fresh one and carry on from the same spot,
                // up to 3 times, before giving up.
                if (!dns && floorRefreshes < 3) {
                    floorRefreshes++
                    _state.update { it.copy(note = "اتصال تازه می‌شود…") }
                    scope.launch {
                        val f = runCatching { withContext(Dispatchers.IO) { Yt.floor(id, fresh = true) } }.getOrNull()
                        if (_state.value.videoId != id) return@launch
                        if (f != null) { floorVideo = f; directRetried = false; playDirect(f, 360, at); _state.update { it.copy(note = null, error = null) } }
                        else _state.update { it.copy(error = "پخش قطع شد" + (code?.let { c -> " (کد $c)" } ?: "")) }
                    }
                    return
                }
                val where = "${at / 60000}:${"%02d".format((at / 1000) % 60)}"
                _state.update { it.copy(error = if (dns) "آدرس سرور ویدیو پیدا نشد؛ اینترنت شما سرورهای DNS را بسته است"
                    else "پخش قطع شد: کد ${code ?: e.errorCodeName} در $where") }
                return
            }
            // Otherwise the direct stream stopped mid-play — most often a tokenless high-quality stream that
            // caps after ~16 MB (the uncapped probe can pass on one end-byte while the stream still caps from
            // the start), which Media3 reports as ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED. Don't stop: bring up
            // SABR (full length with a token) and resume at the same spot, else drop to the 360p floor.
            if (sabr == null && !sabrRetried && _state.value.video != null) {
                sabrRetried = true
                _state.update { it.copy(preparingHigh = true, note = "ادامه با کیفیت بالا…") }
                scope.launch {
                    val s = runCatching { WebYt.session(ctx.applicationContext, id) }.getOrNull()
                    if (_state.value.videoId != id) return@launch
                    _state.update { it.copy(preparingHigh = false) }
                    if (s != null && runCatching { sabr = s; playSabr(s, _state.value.wantedHeight, at) }.getOrDefault(false)) {
                        _state.update { it.copy(error = null, note = null, heights = heights()) }
                    } else fallbackToDirect(at)
                }
                return
            }
            fallbackToDirect(at)
            return
        }
        if (BuildConfig.DEBUG) android.util.Log.w("TubeReway", "SABR playback error", e)
        val attested = generateSequence<Throwable>(e) { it.cause }.any { it is SabrException && it.attestation }
        if (attested) WebYt.resetToken()
        // A refused token (or a second SABR failure) means this line gets ~1 minute of 720p: go to the floor
        // once, and stop starting SABR on its own for a while — one cut, not one per video.
        if (sabrRetried || (attested && at > 30_000)) { markSabrBroken(); fallbackToDirect(at); return }
        // Once: a fresh session (the address expires; the server may ask to reload).
        sabrRetried = true; sabr = null
        scope.launch {
            val s = runCatching { WebYt.session(ctx.applicationContext, id) }.getOrNull()
            if (_state.value.videoId != id) return@launch
            if (s != null) { sabr = s; apply(_state.value.wantedHeight, at) } else fallbackToDirect(at)
        }
    }

    /** Leaves playback entirely (BACK from the player): stops, forgets the video, back to a clean grid. */
    /** Store «ادامهٔ تماشا» progress for the current card (called by the player Activity before leaving). */
    fun saveProgress() {
        val hit = currentHit ?: return
        val pos = player.currentPosition; val dur = player.duration
        if (pos > 0) runCatching { ContinueWatching.save(ctx, hit, pos, dur.coerceAtLeast(0)) }
    }

    fun close() {
        player.stop(); player.clearMediaItems()
        sabr = null; sabrRetried = false; directRetried = false; directFloor = false; playingSabr = false
        floorVideo = null; sabrHeights = emptyList()
        _state.update { State(wantedHeight = it.wantedHeight) }
    }

    /** Remote-style controls (a phone remote for the TV app will call these). */
    fun seekTo(ms: Long) = player.seekTo(ms.coerceAtLeast(0))
    fun seekBy(ms: Long) = seekTo(position + ms)
    fun togglePause() { player.playWhenReady = !player.playWhenReady }

    fun release() { debugJob?.cancel(); player.release(); scope.cancel(); synchronized(Playback) { if (instance === this) instance = null } }
}
