package app.tubereway.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.tubereway.R

/**
 * TubeReway TV design system. Premium cinematic dark theme, selective red accent.
 * Every value here is the spec's exact token. Reference resolution is 1920×1080; sizes are applied as sp/dp and
 * scale responsively. Vazirmatn is bundled locally (no network font).
 */
object Tube {
    // ---- colors (spec §3) ----
    val bg = Color(0xFF090B0E)          // main background
    val sidebar = Color(0xFF0C0D10)     // sidebar background
    val surface = Color(0xFF171A20)     // secondary surfaces
    val elevated = Color(0xFF22262E)    // elevated surfaces
    val red = Color(0xFFE92D46)         // primary brand red
    val redBright = Color(0xFFFF354D)   // bright accent red
    val navActive = Color(0xFF65242D)   // selected navigation background (dark red)
    val text = Color(0xFFF5F5F7)        // primary text
    val text2 = Color(0xFFA1A1AA)       // secondary text
    val textDisabled = Color(0xFF62656D)
    val divider = Color(0xFF292D34)
    val focus = Color(0xFFFFFFFF)       // focus outline
    val success = Color(0xFF32D583)
    val error = Color(0xFFFF5252)
    val scrim = Color(0xCC090B0E)       // gradient toward text over hero/thumbnails
}

val Vazir = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
    Font(R.font.vazirmatn_extrabold, FontWeight.ExtraBold),
)
