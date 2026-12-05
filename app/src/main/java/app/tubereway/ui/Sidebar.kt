package app.tubereway.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CalendarViewMonth
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The seven primary sections (spec §5) — no Subscriptions, no YouTube-account items. */
enum class Nav(val label: String, val icon: ImageVector) {
    HOME("خانه", Icons.Outlined.Home),
    SEARCH("جستجو", Icons.Outlined.Search),
    CATEGORIES("دسته‌بندی‌ها", Icons.Outlined.CalendarViewMonth),
    LIBRARY("نشان‌شده‌ها", Icons.Outlined.VideoLibrary),
    HISTORY("تاریخچه", Icons.Outlined.History),
    SETTINGS("به‌روزرسانی", Icons.Outlined.Settings),
}

/**
 * The persistent right-side navigation (spec §5). Expands to labels when focus is inside it, otherwise stays
 * icon-only to give the content more room. The currently active section carries the dark-red rounded background.
 */
@Composable
fun Sidebar(active: Nav, onSelect: (Nav) -> Unit, modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val width = if (expanded) 280.dp else 100.dp
    Column(
        modifier.fillMaxHeight().width(width).animateContentSize(tween(200)).background(Tube.sidebar)
            .onFocusChangedCompatGroup { expanded = it }
            .padding(vertical = 22.dp, horizontal = 14.dp),
        horizontalAlignment = if (expanded) Alignment.End else Alignment.CenterHorizontally,
    ) {
        // brand
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
            if (expanded) {
                Text("TubeReway", color = Tube.text, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Vazir)
                Spacer(Modifier.width(8.dp))
            }
            // brand mark — the YouTube-style red play logo was removed; neutral «TR» placeholder
            // until a brand icon is dropped in.
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(9.dp)).background(Tube.surface), contentAlignment = Alignment.Center) {
                Text("TR", color = Tube.text, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, fontFamily = Vazir)
            }
        }
        Spacer(Modifier.height(28.dp))
        // the content sections (Settings is pushed to the bottom)
        val top = listOf(Nav.HOME, Nav.SEARCH, Nav.CATEGORIES, Nav.LIBRARY, Nav.HISTORY)
        top.forEach { item ->
            NavItem(item, item == active, expanded) { onSelect(item) }
            Spacer(Modifier.height(8.dp))
        }
        Spacer(Modifier.height(1.dp).weight(1f))
        Box(Modifier.height(1.dp).width(width - 28.dp).background(Tube.divider))
        Spacer(Modifier.height(12.dp))
        NavItem(Nav.SETTINGS, Nav.SETTINGS == active, expanded) { onSelect(Nav.SETTINGS) }
    }
}

@Composable
private fun NavItem(item: Nav, active: Boolean, expanded: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.then(if (expanded) Modifier.width(252.dp) else Modifier.size(56.dp))
            .clip(shape)
            .background(if (active) Tube.navActive else Color.Transparent)
            .border(if (focused) 2.dp else 0.dp, if (focused) Tube.focus else Color.Transparent, shape)
            .onFocusChangedCompat { f -> focused = f }
            .clickable { onClick() }
            .padding(horizontal = if (expanded) 16.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (expanded) Arrangement.End else Arrangement.Center,
    ) {
        if (expanded) {
            Text(item.label, color = if (active || focused) Tube.text else Tube.text2, fontSize = 20.sp, fontFamily = Vazir, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.padding(end = 12.dp).height(56.dp).padding(top = 15.dp))
        }
        Icon(item.icon, contentDescription = item.label, tint = if (active || focused) Tube.text else Tube.text2, modifier = Modifier.size(26.dp).then(if (expanded) Modifier else Modifier.height(56.dp).padding(top = 15.dp)))
    }
}

/**
 * The same sections as [Sidebar], as a bottom bar for a phone held upright — the side menu took a third of a
 * narrow screen and cut every card in half.
 */
@Composable
fun BottomBar(active: Nav, onSelect: (Nav) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Tube.sidebar).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Nav.entries.forEach { item ->
            val on = item == active
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable { onSelect(item) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.clip(RoundedCornerShape(12.dp)).background(if (on) Tube.navActive else Color.Transparent).padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Icon(item.icon, contentDescription = item.label, tint = if (on) Tube.text else Tube.text2, modifier = Modifier.size(22.dp))
                }
                Text(item.label, color = if (on) Tube.text else Tube.text2, fontSize = 10.sp, fontFamily = Vazir, maxLines = 1, softWrap = false)
            }
        }
    }
}
