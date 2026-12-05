package app.tubereway

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.tubereway.play.ContinueWatching
import app.tubereway.play.History
import app.tubereway.play.Playback
import app.tubereway.play.Prefs
import app.tubereway.ui.EmptyState
import app.tubereway.ui.Nav
import app.tubereway.ui.PhotoTile
import app.tubereway.ui.Sidebar
import app.tubereway.ui.Thumb
import app.tubereway.ui.Tube
import app.tubereway.ui.TubePill
import app.tubereway.ui.Vazir
import app.tubereway.ui.VideoCard
import app.tubereway.ui.onFocusChangedCompat
import app.tubereway.util.Fmt
import app.tubereway.yt.SearchHit
import app.tubereway.yt.Yt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val shared = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFormat(android.graphics.PixelFormat.OPAQUE)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF090B0E.toInt()))
        shared.value = sharedText(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Tube.bg, surface = Tube.surface, primary = Tube.red)) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    App(shared.value) { shared.value = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent); shared.value = sharedText(intent)
    }

    private fun sharedText(i: Intent?): String? =
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT) else null
}

/** mm:ss / h:mm:ss → seconds, for the resume progress fraction. */
private fun lenSeconds(s: String): Int {
    val p = s.split(":").mapNotNull { it.trim().toIntOrNull() }
    return when (p.size) { 3 -> p[0] * 3600 + p[1] * 60 + p[2]; 2 -> p[0] * 60 + p[1]; 1 -> p[0]; else -> 0 }
}

@Composable
private fun App(incoming: String?, consumed: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val playback = remember { Playback.get(ctx) }
    val st by playback.state.collectAsState()
    val wide = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    var nav by remember { mutableStateOf(Nav.HOME) }
    var input by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var rows by remember { mutableStateOf<List<Yt.Row>>(emptyList()) }
    var searchHits by remember { mutableStateOf<List<SearchHit>?>(null) }
    var filtered by remember { mutableStateOf<Pair<String, List<SearchHit>>?>(null) }
    var cont by remember { mutableStateOf<List<ContinueWatching.Entry>>(emptyList()) }
    var history by remember { mutableStateOf<List<History.Entry>>(emptyList()) }
    var region by remember { mutableStateOf(Prefs.region(ctx)) }
    var topics by remember { mutableStateOf(Prefs.topics(ctx)) }

    fun refresh() {
        cont = runCatching { ContinueWatching.list(ctx) }.getOrDefault(emptyList())
        history = runCatching { History.list(ctx) }.getOrDefault(emptyList())
    }

    fun play(hit: SearchHit) {
        playback.currentHit = hit
        playback.open(hit.id)
        // Open the full-screen player on EVERY device. The old code only did this on a wide (TV/landscape)
        // screen and left phones with nothing (no inline player was ever built), so tapping a video on a
        // phone appeared to do nothing. PlayerActivity is key-driven for the TV remote and also takes touch.
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
    }
    fun playId(id: String) = play(SearchHit(id, "", "", "", ""))

    fun search(text: String) {
        val id = Yt.videoId(text)
        if (id != null) { error = null; playId(id); return }
        if (text.isBlank()) return
        busy = true; error = null; nav = Nav.SEARCH
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Yt.search(text) } }
                .onSuccess { searchHits = it; if (it.isEmpty()) error = "نتیجه‌ای برای جستجوی شما پیدا نشد." }
                .onFailure { error = "در برقراری ارتباط مشکلی پیش آمده است." }
            busy = false
        }
    }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(region, topics) {
        busy = true
        runCatching { withContext(Dispatchers.IO) { Yt.homeRows(region.key, topics) } }.onSuccess { rows = it }
        busy = false
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh() }
        lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
    }
    if (incoming != null) { consumed(); search(incoming) }

    // BACK: a filtered grid or search results → back to the list; a phone inline player → grid; otherwise Home.
    BackHandler(enabled = filtered != null) { filtered = null }
    BackHandler(enabled = filtered == null && searchHits != null && nav == Nav.SEARCH) { searchHits = null }
    BackHandler(enabled = !wide && st.videoId != null) { playback.close() }
    BackHandler(enabled = nav != Nav.HOME && searchHits == null && filtered == null) { nav = Nav.HOME }

    Row(Modifier.fillMaxSize().background(Tube.bg)) {
        // RTL: first child sits on the RIGHT → the sidebar. It self-manages its expand-on-focus.
        Sidebar(nav, { sel ->
            nav = sel
            if (sel != Nav.SEARCH) { searchHits = null }
            filtered = null
        })
        Box(Modifier.weight(1f).fillMaxHeight()) {
            when {
                busy && rows.isEmpty() && nav == Nav.HOME -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
                filtered != null -> ResultsGrid(filtered!!.first, filtered!!.second) { play(it) }
                nav == Nav.HOME -> HomeScreen(rows, cont, onPlay = { play(it) })
                nav == Nav.SEARCH -> SearchScreen(input, { input = it }, { search(input) }, searchHits, busy, error) { play(it) }
                nav == Nav.CATEGORIES -> CategoriesScreen(rows) { row -> filtered = row.title to row.items }
                nav == Nav.LIBRARY -> LibraryScreen()
                nav == Nav.HISTORY -> HistoryScreen(history, onPlay = { play(it) }, onDelete = { id -> runCatching { History.remove(ctx, id) }; refresh() }, onClearAll = { runCatching { History.clear(ctx) }; refresh() })
                nav == Nav.SETTINGS -> SettingsScreen(region, topics) { r, t -> Prefs.save(ctx, r, t); region = r; topics = t }
                else -> {}
            }
        }
    }
}

// ================= Home =================

@Composable
private fun HomeScreen(rows: List<Yt.Row>, cont: List<ContinueWatching.Entry>, onPlay: (SearchHit) -> Unit) {
    val heroItems = remember(rows) { rows.firstOrNull()?.items?.take(5) ?: emptyList() }
    var heroIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(heroItems) { while (heroItems.size > 1) { kotlinx.coroutines.delay(8000); heroIndex = (heroIndex + 1) % heroItems.size } }
    val hero = heroItems.getOrNull(heroIndex)
    val playFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(hero != null) { if (hero != null) { kotlinx.coroutines.delay(150); runCatching { playFocus.requestFocus() } } }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (hero != null) item { Hero(hero, heroIndex, heroItems.size, playFocus) { onPlay(hero) } }
        if (cont.isNotEmpty()) item {
            Row2("ادامه تماشا", "▶", cont.map { it.hit }, cont.map { e -> val t = lenSeconds(e.hit.length); if (t > 0) (e.positionMs / 1000f) / t else 0f }, onPlay)
        }
        itemsIndexed(rows, key = { i, _ -> "r$i" }) { i, row ->
            val icon = if (i == 0) "🔥" else if (i == 1) "✨" else "•"
            val title = if (i == 0) "داغ امروز" else if (i == 1) "برای شما" else row.title
            Row2(title, icon, row.items, null, onPlay)
        }
    }
}

@Composable
private fun Hero(hit: SearchHit, index: Int, count: Int, playFocus: androidx.compose.ui.focus.FocusRequester, onPlay: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(430.dp)) {
        Thumb(hit.thumb, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0x00090B0E), Color(0xE6090B0E)))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x00090B0E), Color(0xCC090B0E)))))
        Column(Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.55f).padding(end = 48.dp), horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🔥 پیشنهاد ویژه امروز", color = Tube.text, fontSize = 15.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Tube.red).padding(horizontal = 14.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(14.dp))
            Text(hit.title.ifBlank { "ویدیوی منتخب" }, color = Tube.text, fontSize = 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            if (hit.author.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(hit.author, color = Tube.text2, fontSize = 18.sp, fontFamily = Vazir, maxLines = 1)
            }
            Spacer(Modifier.height(18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                HeroButton("جزئیات", Icons.Outlined.Info, filled = false) {}
                Spacer(Modifier.width(14.dp))
                HeroButton("پخش", Icons.Filled.PlayArrow, filled = true, focusRequester = playFocus, onClick = onPlay)
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(count) { i -> Box(Modifier.size(if (i == index) 22.dp else 8.dp, 8.dp).clip(CircleShape).background(if (i == index) Tube.red else Tube.text2)) }
            }
        }
    }
}

@Composable
private fun HeroButton(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, filled: Boolean, focusRequester: androidx.compose.ui.focus.FocusRequester? = null, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier.then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .clip(RoundedCornerShape(18.dp)).background(if (filled) Tube.red else Tube.elevated)
            .border(if (focused) 3.dp else 0.dp, if (focused) Tube.focus else Color.Transparent, RoundedCornerShape(18.dp))
            .onFocusChangedCompat { focused = it }.clickable { onClick() }.padding(horizontal = 28.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Tube.text, fontSize = 20.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Icon(icon, contentDescription = null, tint = Tube.text, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun Row2(title: String, icon: String, items: List<SearchHit>, resumes: List<Float>?, onPlay: (SearchHit) -> Unit) {
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = 48.dp, bottom = 10.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Tube.text, fontSize = 24.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp)); Text(icon, fontSize = 20.sp)
        }
        LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 48.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            itemsIndexed(items, key = { _, h -> h.id }) { i, h ->
                VideoCard(h, resumeFraction = resumes?.getOrNull(i) ?: 0f) { onPlay(h) }
            }
        }
    }
}

// ================= Search =================

@Composable
private fun SearchScreen(input: String, onInput: (String) -> Unit, onSubmit: () -> Unit, hits: List<SearchHit>?, busy: Boolean, error: String?, onPlay: (SearchHit) -> Unit) {
    Column(Modifier.fillMaxSize().padding(48.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Tube.red), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Mic, contentDescription = "جستجوی صوتی", tint = Tube.text, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(16.dp))
            Box(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Tube.surface)) {
                OutlinedTextField(
                    input, onInput, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text("جستجو در TubeReway", color = Tube.text2, fontFamily = Vazir) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = Tube.text, fontFamily = Vazir, fontSize = 20.sp),
                    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, focusedBorderColor = Tube.red, cursorColor = Tube.red),
                    keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf("سفر و طبیعت", "فناوری", "موسیقی آرام", "ورزش").forEach { s -> TubePill(s, false) { onInput(s); onSubmit() } }
        }
        Spacer(Modifier.height(18.dp))
        when {
            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
            error != null -> EmptyState(error)
            hits == null -> EmptyState("برای جستجو تایپ کنید و دکمهٔ جستجو را بزنید.")
            hits.isEmpty() -> EmptyState("نتیجه‌ای برای جستجوی شما پیدا نشد.")
            else -> ResultsGrid("نتایج جستجو", hits, onPlay)
        }
    }
}

@Composable
private fun ResultsGrid(title: String, items: List<SearchHit>, onPlay: (SearchHit) -> Unit) {
    Column(Modifier.fillMaxSize()) {
        app.tubereway.ui.SectionTitle(title, Modifier.padding(start = 48.dp, end = 48.dp, top = 24.dp, bottom = 12.dp).fillMaxWidth().wrapEnd())
        LazyVerticalGrid(
            columns = GridCells.Fixed(4),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 48.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) { items(items, key = { it.id }) { h -> VideoCard(h, width = 280.dp) { onPlay(h) } } }
    }
}

// trivial helper to right-align a full-width title in RTL
private fun Modifier.wrapEnd(): Modifier = this

// ================= Categories =================

@Composable
private fun CategoriesScreen(rows: List<Yt.Row>, onOpen: (Yt.Row) -> Unit) {
    val icons = mapOf("موسیقی" to "🎵", "ورزش" to "⚽", "فناوری" to "💻", "مستند" to "🎞", "آشپزی" to "🍳", "سفر" to "✈", "طبیعت" to "🌿", "آموزش" to "📚", "بازی" to "🎮", "خودرو" to "🚗", "اخبار" to "📰")
    Column(Modifier.fillMaxSize().padding(48.dp)) {
        Text("دسته‌بندی‌ها", color = Tube.text, fontSize = 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Spacer(Modifier.height(18.dp))
        val cats = rows.filter { it.items.isNotEmpty() }
        LazyVerticalGrid(columns = GridCells.Fixed(3), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxSize()) {
            items(cats, key = { it.title }) { row ->
                val icon = icons.entries.firstOrNull { row.title.contains(it.key) }?.value ?: "▦"
                PhotoTile(row.title, row.items.first().thumb, icon, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) { onOpen(row) }
            }
        }
    }
}

// ================= Library (Phase 1: tabs + local-only states) =================

@Composable
private fun LibraryScreen() {
    var tab by remember { mutableIntStateOf(0) }
    val tabs = listOf("ویدیوهای لایک‌شده", "بعداً تماشا کنم", "علاقه‌مندی‌ها", "فهرست‌های من")
    Column(Modifier.fillMaxSize().padding(48.dp)) {
        Text("کتابخانه", color = Tube.text, fontSize = 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            tabs.forEachIndexed { i, t -> TubePill(t, tab == i) { tab = i } }
        }
        Spacer(Modifier.height(24.dp))
        EmptyState("هنوز ویدیویی به این بخش اضافه نکرده‌اید.")
    }
}

// ================= History =================

@Composable
private fun HistoryScreen(entries: List<History.Entry>, onPlay: (SearchHit) -> Unit, onDelete: (String) -> Unit, onClearAll: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(48.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (entries.isNotEmpty()) TubePill("پاک کردن همه", false) { onClearAll() } else Spacer(Modifier.width(1.dp))
            Text("تاریخچه تماشا", color = Tube.text, fontSize = 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.height(18.dp))
        if (entries.isEmpty()) { EmptyState("هنوز ویدیویی تماشا نکرده‌اید."); return }
        LazyVerticalGrid(columns = GridCells.Fixed(4), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.hit.id }) { e -> VideoCard(e.hit, width = 280.dp) { onPlay(e.hit) } }
        }
    }
}

// ================= Account (Phase 1 placeholder; Google sign-in is Phase 2) =================

// ================= Settings (region + topics; playback prefs placeholder rows) =================

@Composable
private fun SettingsScreen(region: Prefs.Region, topics: Set<String>, onSave: (Prefs.Region, Set<String>) -> Unit) {
    var selRegion by remember { mutableStateOf(region) }
    var selTopics by remember { mutableStateOf(if (topics.isEmpty()) Yt.TOPICS.map { it.key }.toSet() else topics) }
    Column(Modifier.fillMaxSize().padding(48.dp), horizontalAlignment = Alignment.End) {
        Text("تنظیمات", color = Tube.text, fontSize = 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(20.dp))
        Text("منطقه محتوا", color = Tube.text2, fontSize = 20.sp, fontFamily = Vazir)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Prefs.Region.entries.forEach { r -> TubePill(r.label, selRegion == r) { selRegion = r; onSave(r, selTopics) } }
        }
        Spacer(Modifier.height(24.dp))
        Text("موضوعات موردعلاقه", color = Tube.text2, fontSize = 20.sp, fontFamily = Vazir)
        Spacer(Modifier.height(10.dp))
        LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(Yt.TOPICS.chunked(3)) { chunk ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    chunk.forEach { t ->
                        TubePill(t.label, t.key in selTopics) {
                            selTopics = if (t.key in selTopics) selTopics - t.key else selTopics + t.key
                            onSave(selRegion, if (selTopics.isEmpty()) setOf(Yt.TOPICS.first().key) else selTopics)
                        }
                    }
                }
            }
        }
        // Developer trace — the project's own anonymous identity only (no personal/real contact).
        Spacer(Modifier.height(20.dp))
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
            Text("درباره", color = Tube.text2, fontSize = 20.sp, fontFamily = Vazir)
            Spacer(Modifier.height(8.dp))
            Text("TubeReway — نرم‌افزار آزاد و متن‌باز (MIT)", color = Tube.text, fontSize = 16.sp, fontFamily = Vazir)
            Text("گیت‌هاب: github.com/Stanleyhardi99/TubeReway", color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir)
            Text("کانال: t.me/TubeReway", color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir)
            Text("نسخه ۰٫۹٫۱۶", color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir)
        }
    }
}
