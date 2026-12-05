package app.tubereway.play

import android.content.Context
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

/**
 * The full-screen player, driven entirely by the TV remote from inside the view that holds focus.
 *
 * ⭐ Why the view handles the keys itself (not the Activity): on a TV the app window's input focus is
 * racy right after the player opens — in a release build the Activity's dispatchKeyEvent got no keys
 * at all, so OK/seek/BACK did nothing (measured on tv30, 2026-11-30). A focused VIEW's own
 * dispatchKeyEvent is deterministic: it fires for every key, BACK included, as soon as the view holds
 * focus. So this view is made focusable, takes focus, and handles the whole remote here. A Compose
 * `focusable()` was the opposite trap — it SWALLOWED BACK before the Activity ever saw it.
 *
 * OK = play/pause, ←/→ = ±10 s, media keys as labelled, BACK = leave the player (via [onBack]).
 * The controller is off; the app draws its own HUD.
 */
@UnstableApi
class RemotePlayerView(context: Context) : PlayerView(context) {
    var seekStepMs = 10_000L

    /** Called on any transport key, so the app can show its HUD. */
    var onActivity: (() -> Unit)? = null

    /** Open the settings/quality menu (remote ↑ or MENU). */
    var onMenu: (() -> Unit)? = null

    /** OK/←/→ are routed to the Activity's state machine (navigate the on-screen buttons vs. seek).
     *  Media-transport keys stay a direct play/pause so a dedicated remote key always works. */
    var onOk: (() -> Unit)? = null
    var onLeft: (() -> Unit)? = null
    var onRight: (() -> Unit)? = null
    var onPlayPause: (() -> Unit)? = null

    /** Dedicated remote skip keys: ⏭ to the next video, ⏮ back to the start. */
    var onNext: (() -> Unit)? = null
    var onPrev: (() -> Unit)? = null

    /** ↑ / ↓ on the remote: move between the seek bar and the buttons (the Activity decides). */
    var onUp: (() -> Unit)? = null
    var onDown: (() -> Unit)? = null

    /** When set and it returns true, it fully handles the key (used while the quality menu is open). */
    var keyInterceptor: ((KeyEvent) -> Boolean)? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        useController = false
        // A quality switch replaces the stream: keep the last frame on screen meanwhile instead of going
        // black, so the change happens «on the same picture» — a short freeze at most.
        setKeepContentOnPlayerReset(true)
        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        keyInterceptor?.let { if (it(event)) return true }
        val p = player
        // BACK is deliberately NOT handled here — it bubbles to the Activity's OnBackPressedDispatcher,
        // which fires regardless of which view holds focus (the focused-view path was unreliable on a TV
        // whose window focus can drift; measured 2026-11-30). keyInterceptor still gets BACK first so the
        // open quality menu can swallow it.
        if (p == null) return super.dispatchKeyEvent(event)
        val isDown = event.action == KeyEvent.ACTION_DOWN
        val handled = when (event.keyCode) {
            // OK and ←/→ go to the Activity, which decides navigate-the-buttons vs. seek (bar up vs. down).
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE ->
                { if (down(event)) onOk?.invoke(); true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (down(event)) onLeft?.invoke(); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down(event)) onRight?.invoke(); true }
            // Dedicated media keys stay a direct play/pause and direct seek, bar or no bar.
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { if (down(event)) onPlayPause?.invoke(); true }
            KeyEvent.KEYCODE_MEDIA_PLAY -> { if (down(event)) p.playWhenReady = true; true }
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { if (down(event)) p.playWhenReady = false; true }
            KeyEvent.KEYCODE_MEDIA_REWIND -> { if (down(event)) p.seekTo((p.currentPosition - seekStepMs).coerceAtLeast(0)); true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { if (down(event)) p.seekTo(p.currentPosition + seekStepMs); true }
            KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> { if (down(event)) onNext?.invoke(); true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> { if (down(event)) onPrev?.invoke(); true }
            // ↑ goes to the seek bar (it used to open the quality menu, so the timeline was unreachable from
            // the remote); MENU still opens the quality menu, and so does the quality button.
            KeyEvent.KEYCODE_DPAD_UP -> { if (down(event)) onUp?.invoke(); true }
            KeyEvent.KEYCODE_MENU -> { if (down(event)) onMenu?.invoke(); true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { if (down(event)) onDown?.invoke(); true }
            else -> false
        }
        if (!handled) return super.dispatchKeyEvent(event)
        if (isDown) onActivity?.invoke()
        return true
    }

    private fun down(e: KeyEvent) = e.action == KeyEvent.ACTION_DOWN && e.repeatCount % 3 == 0
}
