package app.tubereway

import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.tubereway.play.Bookmarks
import app.tubereway.play.Playback
import app.tubereway.play.Control
import app.tubereway.play.PlayerChrome
import app.tubereway.play.NextUpCard
import app.tubereway.play.RemotePlayerView
import app.tubereway.yt.SearchHit
import app.tubereway.yt.Yt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The full-screen player as its OWN plain Activity (not a Compose screen inside [MainActivity]).
 * Its content view is the focused [RemotePlayerView], which receives every remote key deterministically
 * (OK, ←/→, ↑ for the menu, BACK to leave) — a full-screen player inside the Compose tree did not get
 * BACK on a TV. On top sits a non-focusable Compose chrome overlay ([PlayerChrome]) so it never steals
 * the keys. The ExoPlayer is shared through [Playback.get].
 */
@UnstableApi
class PlayerActivity : ComponentActivity() {

    private lateinit var playback: Playback
    private lateinit var chrome: ComposeView

    private var controlsVisible by mutableStateOf(true)
    private var menuOpen by mutableStateOf(false)
    private var selected by mutableStateOf(Control.PLAYPAUSE)
    private var menuIndex by mutableIntStateOf(0)
    private var hideAt = 0L
    // Bumped every 500 ms so the Compose chrome re-reads the player's position/time.
    private var tick by mutableIntStateOf(0)

    // Autoplay: when a video ends, offer the next related one with a short countdown.
    private var nextUp by mutableStateOf<SearchHit?>(null)
    private var countdown by mutableIntStateOf(0)
    @Volatile private var related: List<SearchHit> = emptyList()
    private val played = linkedSetOf<String>()
    private var relatedForId: String? = null
    private var countdownJob: Job? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = updateScreenOn()
        override fun onPlaybackStateChanged(state: Int) { updateScreenOn(); if (state == Player.STATE_ENDED) onEnded() }
    }

    /** A phone/tablet (not a TV): touch layout, no remote hints. */
    private val isTouch by lazy {
        (getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager).currentModeType != android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun bump() { if (!controlsVisible) selected = Control.PLAYPAUSE; controlsVisible = true; hideAt = System.currentTimeMillis() + 5000 }

    private fun seek(deltaMs: Long) {
        val p = playback.player
        val dur = p.duration.coerceAtLeast(0)
        var t = p.currentPosition + deltaMs
        if (t < 0) t = 0
        if (dur > 0 && t > dur) t = dur
        p.seekTo(t)
    }

    // Held ←/→ scrubs faster the longer it runs: 10 s, then 30 s, then 60 s per step.
    private var lastSeekAt = 0L
    private var seekRun = 0
    private fun nextStepMs(): Long {
        val now = System.currentTimeMillis()
        seekRun = if (now - lastSeekAt < 700) seekRun + 1 else 0
        lastSeekAt = now
        return when { seekRun < 3 -> 10_000L; seekRun < 7 -> 30_000L; else -> 60_000L }
    }

    // Remote seek bar: ↑ focuses it, ←/→ move a target (10 s, then 30 s, then 60 s steps while held), and the
    // jump happens on OK or a moment after the last press — the picture keeps playing until then.
    private var barFocused by mutableStateOf(false)
    private var barCommitJob: Job? = null

    private fun barStep(dir: Int) {
        val p = playback.player
        val dur = p.duration.coerceAtLeast(0)
        val from = scrubTo ?: p.currentPosition.coerceAtLeast(0)
        if (scrubTo == null) scrubFrom = from
        var t = from + dir * nextStepMs()
        if (t < 0) t = 0
        if (dur > 0 && t > dur) t = dur
        scrubTo = t
        barCommitJob?.cancel()
        barCommitJob = lifecycleScope.launch { delay(1200); commitBarSeek() }
    }

    private fun commitBarSeek() {
        barCommitJob?.cancel(); barCommitJob = null
        scrubTo?.let { playback.player.seekTo(it) }
        scrubTo = null
    }

    /** OK: while the bar is up, run the highlighted button; otherwise just toggle play/pause. */
    private fun onOk() {
        if (barFocused && controlsVisible) { commitBarSeek(); bump(); return }
        val p = playback.player
        if (controlsVisible) when (selected) {
            Control.REWIND -> seek(-10_000)
            Control.PLAYPAUSE -> p.playWhenReady = !p.playWhenReady
            Control.FORWARD -> seek(+10_000)
            Control.NEXT -> { skipNext(); return }
            Control.BOOKMARK -> toggleBookmark()
            Control.QUALITY -> { openMenu(); return }
        } else p.playWhenReady = !p.playWhenReady
        bump()
    }

    /** Phone touch: run the tapped transport button directly (no remote cursor involved). */
    private fun activate(c: Control) {
        val p = playback.player
        selected = c
        when (c) {
            Control.REWIND -> seek(-10_000)
            Control.PLAYPAUSE -> p.playWhenReady = !p.playWhenReady
            Control.FORWARD -> seek(+10_000)
            Control.NEXT -> { skipNext(); return }
            Control.BOOKMARK -> toggleBookmark()
            Control.QUALITY -> { openMenu(); return }
        }
        bump()
    }

    /** ←/→: with the bar up, move across the on-screen buttons; with it down, seek (accelerating). */
    private fun onLeftRight(dir: Int) {
        if (controlsVisible && barFocused) { barStep(dir); bump(); return }
        if (controlsVisible) {
            val i = (selected.ordinal + dir).coerceIn(0, Control.entries.size - 1)
            selected = Control.entries[i]
        } else seek(dir * nextStepMs())
        bump()
    }

    // Phone swipe-to-seek: the position the drag started from and the one it points at now.
    private var scrubFrom = 0L
    private var scrubTo by mutableStateOf<Long?>(null)

    /** A full-width swipe moves a slice of the video: an eighth of it, between 1 and 10 minutes. */
    private fun scrubSpanMs(): Long = (playback.player.duration.coerceAtLeast(0) / 8).coerceIn(60_000L, 600_000L)

    private fun onScrub(phase: Int, fraction: Float) {
        val p = playback.player
        when (phase) {
            0 -> { scrubFrom = p.currentPosition.coerceAtLeast(0); scrubTo = scrubFrom; bump() }
            1 -> {
                val dur = p.duration.coerceAtLeast(0)
                var t = scrubFrom + (fraction * scrubSpanMs()).toLong()
                if (t < 0) t = 0
                if (dur > 0 && t > dur) t = dur
                scrubTo = t; bump()
            }
            2 -> { scrubTo?.let { p.seekTo(it) }; scrubTo = null; bump() }
            else -> scrubTo = null
        }
    }

    private fun clock(ms: Long): String {
        val sec = ms / 1000; val h = sec / 3600; val m = (sec % 3600) / 60; val ss = sec % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, ss) else "%d:%02d".format(m, ss)
    }

    private fun scrubLabel(): String? {
        val to = scrubTo ?: return null
        val d = to - scrubFrom
        return clock(to) + "  (" + (if (d >= 0) "+" else "−") + clock(kotlin.math.abs(d)) + ")"
    }

    /** Skip to the next related video now (the «بعدی»/⏭ control or remote NEXT key). */
    // «نشان کردن»: whether the video on screen is in [Bookmarks]; re-read whenever the video changes.
    private var bookmarked by mutableStateOf(false)

    /** The card for the video on screen: the one it was opened from, filled in from the player answer. */
    private fun currentCard(): SearchHit? {
        val st = playback.state.value
        val id = st.videoId ?: return null
        val base = playback.currentHit?.takeIf { it.id == id }
        return SearchHit(id, base?.title?.ifBlank { null } ?: st.video?.title.orEmpty(), base?.author?.ifBlank { null } ?: st.video?.author.orEmpty(),
            base?.length.orEmpty(), base?.thumb?.ifBlank { null } ?: Yt.thumbUrl(id), base?.views ?: 0L)
    }

    private fun toggleBookmark() {
        val card = currentCard() ?: return
        bookmarked = runCatching { Bookmarks.toggle(this, card) }.getOrDefault(bookmarked)
    }

    /** What comes next: the following episode when a series is playing, otherwise a related video. */
    private fun nextCandidate(): SearchHit? {
        val q = playback.queue
        val i = q.indexOfFirst { it.id == playback.currentHit?.id }
        if (i >= 0) return q.getOrNull(i + 1)
        return related.firstOrNull { it.id !in played }
    }

    private fun skipNext() {
        val next = nextCandidate()
        if (next != null) playNext(next) else { playback.player.seekTo(playback.player.duration.coerceAtLeast(0)); bump() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFormat(PixelFormat.OPAQUE)
        playback = Playback.get(this)

        // BACK, the canonical way for a plain Activity: fires whatever view holds focus. An open quality
        // menu closes first; otherwise we leave the player. This is what makes «برنمی‌گرده» not happen.
        onBackPressedDispatcher.addCallback(this) {
            if (menuOpen) { menuOpen = false; bump() } else finish()
        }

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // The focused RemotePlayerView is the SOLE key handler — its own dispatchKeyEvent is deterministic
        // on a TV (0.2.1 proved it in release). The chrome overlay below is blocked from focus so it can
        // never take the keys away. There is NO Activity-level key handling: two handlers raced and a press
        // got toggled twice (net no-op → pause silently failed), measured on tv30 2026-11-30.
        val view = RemotePlayerView(this).apply {
            player = playback.player
            onActivity = { bump() }
            onMenu = { openMenu() }
            onUp = { if (!controlsVisible) { bump(); barFocused = true } else if (!barFocused) { barFocused = true; bump() } else bump() }
            onDown = { if (barFocused) { commitBarSeek(); barFocused = false }; bump() }
            onOk = { onOk() }
            onLeft = { onLeftRight(-1) }
            onRight = { onLeftRight(+1) }
            onPlayPause = { playback.player.playWhenReady = !playback.player.playWhenReady; bump() }
            onNext = { skipNext() }
            onPrev = { playback.player.seekTo(0); bump() }
            keyInterceptor = { e -> when { nextUp != null -> handleNextKey(e); menuOpen -> handleMenuKey(e); else -> false } }
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(Color.BLACK)
        }
        chrome = ComposeView(this).apply {
            isFocusable = false
            isClickable = false
            // ⛔ The overlay must never take focus — a focused ComposeView steals the remote's keys from
            // the player (measured on tv30: OK/BACK stopped working once the Phase-2 chrome was added).
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER)
            setContent {
                @Suppress("UNUSED_VARIABLE") val t = tick
                val st by playback.state.collectAsState()
                val qualities = st.heights
                val loading = (st.busy || st.preparingHigh) && playback.player.playbackState != Player.STATE_READY
                PlayerChrome(
                    visible = controlsVisible || loading,
                    title = st.video?.title ?: "",
                    positionMs = scrubTo ?: playback.player.currentPosition.coerceAtLeast(0),
                    durationMs = playback.player.duration.coerceAtLeast(0),
                    bufferedMs = playback.player.bufferedPosition.coerceAtLeast(0),
                    playing = playback.player.playWhenReady,
                    quality = if (st.playingHeight > 0) "${st.playingHeight}p" else "…",
                    selected = selected,
                    menuOpen = menuOpen,
                    qualities = qualities,
                    menuIndex = menuIndex.coerceIn(0, (qualities.size - 1).coerceAtLeast(0)),
                    loading = loading,
                    note = st.note,
                    error = st.error,
                    onTap = {
                        // Phone touch on the video (not on a button): reveal the controls if hidden,
                        // otherwise dismiss them — so they don't linger after you are done.
                        if (!controlsVisible) bump() else controlsVisible = false
                    },
                    onControl = { c -> activate(c) },
                    touch = isTouch,
                    onDoubleTap = if (isTouch) { fwd -> seek(if (fwd) 10_000 else -10_000); bump() } else null,
                    onScrub = if (isTouch) { ph, f -> onScrub(ph, f) } else null,
                    scrubText = scrubLabel(),
                    bookmarked = bookmarked,
                    barFocused = barFocused && controlsVisible,
                    onPick = { i ->
                        playback.state.value.heights.getOrNull(i)?.let { playback.setQuality(it) }
                        menuOpen = false; bump()
                    },
                )
                nextUp?.let { nu -> NextUpCard(nu.title, nu.author, countdown) }
            }
        }
        root.addView(view)
        root.addView(chrome)
        setContentView(root)
        view.post { view.requestFocus() }
        bump()

        playback.player.addListener(listener)
        // Keep focus on the player view even if the overlay recomposes.
        root.post { view.requestFocus() }
        // Tick the chrome (position/time) and auto-hide the bar.
        lifecycleScope.launch {
            while (isActive) {
                if (controlsVisible && !menuOpen && nextUp == null && System.currentTimeMillis() >= hideAt) { controlsVisible = false; if (barFocused) { commitBarSeek(); barFocused = false } }
                tick++
                delay(500)
            }
        }
        // Prefetch the "watch next" list whenever the current video changes, so autoplay is instant at the end.
        lifecycleScope.launch {
            playback.state.collect { s ->
                val id = s.videoId
                if (id != null && id != relatedForId) {
                    relatedForId = id
                    bookmarked = runCatching { Bookmarks.contains(this@PlayerActivity, id) }.getOrDefault(false)
                    related = emptyList()
                    launch(Dispatchers.IO) {
                        val r = runCatching { Yt.related(id, played + id) }.getOrDefault(emptyList())
                        val list = r.ifEmpty {
                            val author = s.video?.author.orEmpty()
                            if (author.isBlank()) emptyList() else runCatching { Yt.search(author) }.getOrDefault(emptyList())
                        }
                        if (relatedForId == id) related = list.filter { it.id != id && it.id !in played }
                    }
                }
            }
        }
    }

    /** Video finished → offer the next related one with a countdown (BACK cancels, OK plays it now). */
    private fun onEnded() {
        if (nextUp != null) return
        val next = nextCandidate() ?: return
        nextUp = next
        countdown = 8
        controlsVisible = false
        countdownJob?.cancel()
        countdownJob = lifecycleScope.launch {
            while (countdown > 0) { delay(1000); countdown-- }
            playNext(next)
        }
    }

    private fun playNext(hit: SearchHit) {
        countdownJob?.cancel(); countdownJob = null
        nextUp = null
        playback.currentHit?.id?.let { played += it }
        playback.currentHit = hit
        playback.open(hit.id)
        bump()
    }

    private fun cancelNext() {
        countdownJob?.cancel(); countdownJob = null
        nextUp = null
    }

    /** Keys while the autoplay card is up: OK → play now, BACK → cancel; everything else is swallowed. */
    private fun handleNextKey(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        val nu = nextUp
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (nu != null) playNext(nu)
            KeyEvent.KEYCODE_BACK -> cancelNext()
            else -> {}
        }
        return true
    }

    private fun openMenu() {
        val q = playback.state.value.heights
        if (q.isEmpty()) { bump(); return }
        menuIndex = q.indexOf(playback.state.value.playingHeight).coerceAtLeast(0)
        menuOpen = true
        controlsVisible = true
    }

    private fun handleMenuKey(e: KeyEvent): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        val q = playback.state.value.heights
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> menuIndex = (menuIndex - 1).coerceAtLeast(0)
            KeyEvent.KEYCODE_DPAD_DOWN -> menuIndex = (menuIndex + 1).coerceAtMost((q.size - 1).coerceAtLeast(0))
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                q.getOrNull(menuIndex)?.let { playback.setQuality(it) }
                menuOpen = false; bump()
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_LEFT -> { menuOpen = false; bump() }
            else -> {}
        }
        return true
    }

    /** Keep the TV awake while a video is actually playing — some sets sleep while only audio plays. */
    private fun updateScreenOn() {
        if (playback.player.isPlaying) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun finish() {
        runCatching { playback.saveProgress() } // «ادامهٔ تماشا»
        runCatching { playback.close() }
        super.finish()
    }

    override fun onDestroy() {
        runCatching { playback.player.removeListener(listener) }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }
}
