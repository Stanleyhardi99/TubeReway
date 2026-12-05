package app.tubereway.ui

import android.graphics.BitmapFactory
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tubereway.net.Front
import app.tubereway.util.Fmt
import app.tubereway.yt.SearchHit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request

/** A thumbnail fetched through [Front] (i.ytimg.com is fronted like the rest). Shared across the TV screens. */
@Composable
fun Thumb(url: String, modifier: Modifier) {
    val img by produceState<ImageBitmap?>(null, url) {
        value = if (url.isBlank()) null else withContext(Dispatchers.IO) {
            runCatching {
                Front.call(Request.Builder().url(url).build()).execute().use { r ->
                    BitmapFactory.decodeStream(r.body!!.byteStream())?.asImageBitmap()
                }
            }.getOrNull()
        }
    }
    Box(modifier.background(Tube.surface)) {
        img?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
    }
}

/** Title helper that keeps section headers consistent (optional leading emoji/icon handled by caller). */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Tube.text, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = Vazir, modifier = modifier)
}

/**
 * A cinematic 16:9 video card (spec §8): thumbnail, duration badge, thin red progress for resume, white 1.05x
 * focus outline, title + channel below. [resumeMs]/[totalMs] draw the progress bar when > 0.
 */
@Composable
fun VideoCard(
    hit: SearchHit,
    modifier: Modifier = Modifier,
    width: androidx.compose.ui.unit.Dp = 300.dp,
    resumeFraction: Float = 0f,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.05f else 1f, tween(160), label = "card")
    Column(
        modifier.width(width)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .onFocusChangedCompat { focused = it }
            .clickable { onClick() },
    ) {
        Box(
            Modifier.width(width).height(width * 9f / 16f).clip(RoundedCornerShape(14.dp))
                .border(if (focused) 3.dp else 0.dp, if (focused) Tube.focus else Color.Transparent, RoundedCornerShape(14.dp))
                .background(Tube.surface),
        ) {
            Thumb(hit.thumb, Modifier.fillMaxSize())
            if (hit.length.isNotBlank()) {
                Text(
                    if (hit.list) "☰ " + hit.length else hit.length, color = Tube.text, fontSize = 13.sp, fontFamily = Vazir,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000)).padding(horizontal = 7.dp, vertical = 2.dp),
                )
            }
            if (resumeFraction > 0f) {
                Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp).background(Color(0x55000000))) {
                    Box(Modifier.fillMaxWidth(resumeFraction.coerceIn(0.03f, 1f)).height(4.dp).background(Tube.red))
                }
            }
        }
        Text(hit.title, color = Tube.text, fontSize = 16.sp, fontFamily = Vazir, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        if (hit.author.isNotBlank()) {
            Text(hit.author, color = Tube.text2, fontSize = 13.sp, fontFamily = Vazir, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
        val views = Fmt.views(hit.views)
        if (views.isNotBlank()) Text(views, color = Tube.textDisabled, fontSize = 12.sp, fontFamily = Vazir, maxLines = 1)
    }
}

/** A photographic category / tile card (spec §10): image, bottom gradient, white title + icon, focus outline. */
@Composable
fun PhotoTile(title: String, thumbUrl: String, icon: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.05f else 1f, tween(160), label = "tile")
    Box(
        modifier.graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(RoundedCornerShape(16.dp))
            .border(if (focused) 3.dp else 0.dp, if (focused) Tube.focus else Color.Transparent, RoundedCornerShape(16.dp))
            .background(Tube.surface)
            .onFocusChangedCompat { focused = it }
            .clickable { onClick() },
    ) {
        Thumb(thumbUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x00000000), Color(0xCC000000)))))
        Row(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Tube.text, fontSize = 22.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp))
            Text(icon, fontSize = 20.sp)
        }
    }
}

/** A focusable pill (tabs, chips, toggles) in the Tube look. */
@Composable
fun TubePill(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier.clip(RoundedCornerShape(16.dp))
            .background(if (selected) Tube.navActive else Tube.surface)
            .border(if (focused) 2.dp else 0.dp, if (focused) Tube.focus else Color.Transparent, RoundedCornerShape(16.dp))
            .onFocusChangedCompat { focused = it }
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 11.dp),
    ) { Text(label, color = Tube.text, fontSize = 17.sp, fontFamily = Vazir, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false) }
}

/** A centered empty-state message (spec §19). */
@Composable
fun EmptyState(text: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(text, color = Tube.text2, fontSize = 18.sp, fontFamily = Vazir)
    }
}

/** onFocusChanged that reports focus-or-has-focus as one boolean, and makes the node focusable (TV D-pad). */
fun Modifier.onFocusChangedCompat(cb: (Boolean) -> Unit): Modifier =
    this.onFocusChanged { cb(it.isFocused || it.hasFocus) }.focusable()

/** A focus GROUP (not itself focusable): reports whether any descendant holds focus. For the sidebar's expand. */
fun Modifier.onFocusChangedCompatGroup(cb: (Boolean) -> Unit): Modifier =
    this.onFocusChanged { cb(it.hasFocus) }.focusGroup()
