package app.tubereway.play

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tubereway.util.Fmt

/** Player-chrome colours. */
object Chrome {
    val scrim = Color(0xE6070A0F)
    val surface = Color(0xF21A2029)
    val surfaceHi = Color(0xFF252C37)
    val ink = Color(0xFFF5F1E8)       // warm white (never pure white — it blooms on a panel)
    val ink2 = Color(0xFFC8CCD4)
    val muted = Color(0xFF8B93A1)
    val accent = Color(0xFFF4B942)    // the one saturated colour: focus / current state only
    val accentInk = Color(0xFF1B1305)
    val track = Color(0x24FFFFFF)
    val buffer = Color(0x47FFFFFF)
}

/** The transport controls, left to right in the row as the remote moves across them. */
enum class Control { REWIND, PLAYPAUSE, FORWARD, NEXT, BOOKMARK, QUALITY }

private fun timeText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

/** One round transport button; the [selected] one gets the accent disc for focus. On a phone
 *  [onTap] (touch, pointer only — never focus, so the TV remote is untouched) runs the button. */
@Composable
private fun RoundBtn(glyph: String, selected: Boolean, big: Boolean = false, label: String, onTap: (() -> Unit)? = null, compact: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.size(if (compact) (if (big) 60.dp else 48.dp) else if (big) 72.dp else 56.dp).clip(CircleShape)
                .background(if (selected) Chrome.accent else Color(0x1FFFFFFF))
                .border(if (selected) 0.dp else 1.dp, Chrome.track, CircleShape)
                .let { if (onTap != null) it.pointerInput(Unit) { detectTapGestures { onTap() } } else it },
            contentAlignment = Alignment.Center,
        ) { Text(glyph, color = if (selected) Chrome.accentInk else Chrome.ink, fontSize = if (big) 26.sp else 20.sp) }
        Text(label, color = if (selected) Chrome.accent else Chrome.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * The player's bar: bottom scrim, title, a LEFT-TO-RIGHT progress bar
 * (elapsed left, remaining right), the time row, and a visible transport row — rewind, play/pause,
 * forward, quality — of which [selected] is highlighted. Nothing here is a focusable Compose element
 * (that stole the remote from the player); selection + keys are handled in the Activity.
 */
@Composable
fun PlayerChrome(
    visible: Boolean,
    title: String,
    positionMs: Long,
    durationMs: Long,
    bufferedMs: Long,
    playing: Boolean,
    quality: String,
    selected: Control,
    menuOpen: Boolean,
    qualities: List<Int>,
    menuIndex: Int,
    loading: Boolean,
    note: String? = null,
    error: String? = null,
    onTap: (() -> Unit)? = null,
    onControl: ((Control) -> Unit)? = null,
    onPick: ((Int) -> Unit)? = null,
    touch: Boolean = false,
    onDoubleTap: ((forward: Boolean) -> Unit)? = null,
    onScrub: ((phase: Int, fraction: Float) -> Unit)? = null,
    scrubText: String? = null,
    bookmarked: Boolean = false,
    barFocused: Boolean = false,
) {
    val sel: Control? = if (barFocused) null else selected
    Box(
        Modifier.fillMaxSize().let {
            // Touch (phones): a tap anywhere shows the controls / toggles play; a double tap on the right or
            // left half jumps ±10 s. The TV remote uses keys and never produces a tap, so this changes
            // nothing on Android TV.
            if (onTap != null) it.pointerInput(onDoubleTap != null) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = onDoubleTap?.let { dt -> { o: androidx.compose.ui.geometry.Offset -> dt(o.x > size.width / 2f) } },
                )
            } else it
        }.let {
            // A horizontal swipe across the picture scrubs: [onScrub] gets 0 at the start, 1 while moving
            // (with the drag as a fraction of the screen width, left→right positive) and 2 at the end.
            if (onScrub != null) it.pointerInput(Unit) {
                var dx = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dx = 0f; onScrub(0, 0f) },
                    onDragEnd = { onScrub(2, dx / size.width) },
                    onDragCancel = { onScrub(3, 0f) },
                    onHorizontalDrag = { ch, d -> ch.consume(); dx += d; onScrub(1, dx / size.width) },
                )
            } else it
        },
    ) {
        if (scrubText != null) Text(
            scrubText, color = Chrome.ink, fontSize = 30.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(16.dp)).background(Color(0x99000000)).padding(horizontal = 22.dp, vertical = 12.dp),
        )
        if (loading) Box(Modifier.align(Alignment.Center).size(96.dp).clip(CircleShape).background(Color(0x66000000)), contentAlignment = Alignment.Center) {
            Text("…", color = Chrome.ink, fontSize = 40.sp)
        }
        // A video that would not play at all (e.g. SABR-only music with the token refused): show WHY, centered.
        if (!error.isNullOrBlank()) {
            Text(
                error, color = Chrome.accent, fontSize = 15.sp, textAlign = TextAlign.Center, maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.Center).padding(horizontal = 40.dp),
            )
        }
        if (visible && !menuOpen) {
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color(0x00000000), Chrome.scrim)))
                    .padding(start = if (touch) 16.dp else 48.dp, end = if (touch) 16.dp else 48.dp, top = 56.dp, bottom = 27.dp)
            ) {
                Text(title, color = Chrome.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!note.isNullOrBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(note, color = Chrome.accent, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(16.dp))
                val frac = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                val bufFrac = if (durationMs > 0) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    // Focused from the remote (↑): thicker, outlined, with a knob — ←/→ then move through the video.
                    val barH = if (barFocused) 12.dp else 6.dp
                    Box(Modifier.fillMaxWidth().height(barH).clip(RoundedCornerShape(6.dp)).background(Chrome.track)
                        .border(if (barFocused) 2.dp else 0.dp, if (barFocused) Chrome.ink else Color.Transparent, RoundedCornerShape(6.dp))) {
                        Box(Modifier.fillMaxWidth(bufFrac).height(barH).background(Chrome.buffer))
                        Box(Modifier.fillMaxWidth(frac).height(barH).clip(RoundedCornerShape(6.dp)).background(Chrome.accent))
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(timeText(positionMs), color = Chrome.ink2, fontSize = 15.sp)
                        Text(timeText(durationMs), color = Chrome.ink2, fontSize = 15.sp)
                    }
                }
                Spacer(Modifier.height(16.dp))
                // LTR so the remote's ← / → match the on-screen order: rewind (left) … quality (right).
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (touch) Arrangement.SpaceEvenly else Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        RoundBtn("⏪", sel == Control.REWIND, label = "۱۰ ثانیه", onTap = onControl?.let { { it(Control.REWIND) } }, compact = touch)
                        RoundBtn(if (playing) "⏸" else "▶", sel == Control.PLAYPAUSE, big = true, label = if (playing) "مکث" else "پخش", onTap = onControl?.let { { it(Control.PLAYPAUSE) } }, compact = touch)
                        RoundBtn("⏩", sel == Control.FORWARD, label = "۱۰ ثانیه", onTap = onControl?.let { { it(Control.FORWARD) } }, compact = touch)
                        RoundBtn("⏭", sel == Control.NEXT, label = "بعدی", onTap = onControl?.let { { it(Control.NEXT) } }, compact = touch)
                        RoundBtn(if (bookmarked) "★" else "☆", sel == Control.BOOKMARK, label = if (bookmarked) "نشان شد" else "نشان کردن", onTap = onControl?.let { { it(Control.BOOKMARK) } }, compact = touch)
                        RoundBtn("⚙", sel == Control.QUALITY, label = "کیفیت $quality", onTap = onControl?.let { { it(Control.QUALITY) } }, compact = touch)
                    }
                }
                if (!touch) Spacer(Modifier.height(10.dp))
                if (!touch) Text(if (barFocused) "چپ/راست: جلو و عقب   ·   OK: پرش   ·   ↓: دکمه‌ها" else "چپ/راست: انتخاب دکمه   ·   OK: اجرا   ·   ↑: نوار زمان", color = Chrome.muted, fontSize = 13.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
        if (menuOpen) {
            Column(
                Modifier.align(Alignment.Center).width(300.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Chrome.surface).padding(vertical = 14.dp)
            ) {
                Text("کیفیت", color = Chrome.muted, fontSize = 15.sp, modifier = Modifier.padding(horizontal = 22.dp, vertical = 8.dp))
                qualities.forEachIndexed { i, h ->
                    val sel = i == menuIndex
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp)
                            .clip(RoundedCornerShape(10.dp)).background(if (sel) Chrome.accent else Color.Transparent)
                            .let { if (onPick != null) it.pointerInput(i) { detectTapGestures { onPick(i) } } else it }
                            .padding(horizontal = 18.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("${h}p", color = if (sel) Chrome.accentInk else Chrome.ink, fontSize = 18.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                        if (quality == "${h}p") Text("✓", color = if (sel) Chrome.accentInk else Chrome.accent, fontSize = 18.sp)
                    }
                }
                Text("↑/↓ انتخاب · OK تأیید · بازگشت", color = Chrome.muted, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
    }
}

/**
 * The autoplay card: when a video ends, the next related one is shown bottom-left with a countdown.
 * OK plays it now, BACK cancels. Non-focusable like the rest of the chrome; keys handled in the Activity.
 */
@Composable
fun NextUpCard(title: String, author: String, seconds: Int) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
        Column(
            Modifier.padding(48.dp).width(380.dp).clip(RoundedCornerShape(16.dp))
                .background(Chrome.surface).border(1.dp, Chrome.accent, RoundedCornerShape(16.dp)).padding(20.dp)
        ) {
            Text("ویدیوی بعدی تا ${Fmt.faNum(seconds.toLong())} ثانیه", color = Chrome.accent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(title, color = Chrome.ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (author.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(author, color = Chrome.ink2, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(14.dp))
            Text("OK: همین حالا   ·   بازگشت: لغو", color = Chrome.muted, fontSize = 13.sp)
        }
    }
}
