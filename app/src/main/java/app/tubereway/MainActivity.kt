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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.systemBarsPadding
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
import kotlinx.coroutines.async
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
/** A phone held upright (narrow screen): bottom navigation, 16dp gutters, two-column grids, smaller type. */
private val LocalCompact = androidx.compose.runtime.staticCompositionLocalOf { false }
@Composable private fun gutter() = if (LocalCompact.current) 16.dp else 48.dp
@Composable private fun pageTitle() = if (LocalCompact.current) 26.sp else 40.sp
@Composable private fun cols(tv: Int) = if (LocalCompact.current) 2 else tv
@Composable private fun gridCard(): androidx.compose.ui.unit.Dp =
    if (LocalCompact.current) ((LocalConfiguration.current.screenWidthDp - 32 - 12) / 2).dp else 280.dp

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
    // «بیشتر»: the next page of whatever grid is showing (search or a category), and the advanced filters.
    var searchNext by remember { mutableStateOf<String?>(null) }
    var gridNext by remember { mutableStateOf<String?>(null) }
    var loadingMore by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(Yt.Filters()) }
    var filtered by remember { mutableStateOf<Pair<String, List<SearchHit>>?>(null) }
    var cont by remember { mutableStateOf<List<ContinueWatching.Entry>>(emptyList()) }
    var history by remember { mutableStateOf<List<History.Entry>>(emptyList()) }
    var region by remember { mutableStateOf(Prefs.region(ctx)) }
    var topics by remember { mutableStateOf(Prefs.topics(ctx)) }

    var marks by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    fun refresh() {
        marks = runCatching { app.tubereway.play.Bookmarks.list(ctx) }.getOrDefault(emptyList())
        cont = runCatching { ContinueWatching.list(ctx) }.getOrDefault(emptyList())
        history = runCatching { History.list(ctx) }.getOrDefault(emptyList())
    }

    // An open series / playlist: its episodes, so playing one queues the rest in order.
    var series by remember { mutableStateOf<List<SearchHit>?>(null) }
    var seriesBusy by remember { mutableStateOf(false) }
    var seriesHit by remember { mutableStateOf<SearchHit?>(null) }

    fun play(hit: SearchHit) {
        // Playing from a series keeps its episodes as the queue; any other card clears it.
        playback.queue = series?.takeIf { l -> l.any { it.id == hit.id } } ?: emptyList()
        playback.currentHit = hit
        playback.open(hit.id)
        // Open the full-screen player on EVERY device. The old code only did this on a wide (TV/landscape)
        // screen and left phones with nothing (no inline player was ever built), so tapping a video on a
        // phone appeared to do nothing. PlayerActivity is key-driven for the TV remote and also takes touch.
        ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
    }
    fun playId(id: String) = play(SearchHit(id, "", "", "", ""))

    fun openList(list: SearchHit) {
        seriesHit = list; gridNext = null
        seriesBusy = true; error = null
        filtered = list.title to emptyList()
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Yt.playlist(list.id) } }
                .onSuccess { eps -> series = eps; filtered = list.title to eps; if (eps.isEmpty()) error = "قسمتی پیدا نشد." }
                .onFailure { error = "در برقراری ارتباط مشکلی پیش آمده است."; filtered = null }
            seriesBusy = false
        }
    }
    /** A card was chosen: a series opens its episode list, a video plays. */
    fun choose(hit: SearchHit) { if (hit.list) openList(hit) else play(hit) }

    fun moreSearch() {
        val tok = searchNext ?: return
        if (loadingMore) return
        loadingMore = true
        scope.launch {
            val f = filters
            runCatching { withContext(Dispatchers.IO) { Yt.searchPage("", null, tok, f.locale) } }.onSuccess { p ->
                val have = searchHits.orEmpty().map { it.id }.toHashSet()
                searchHits = searchHits.orEmpty() + p.items.filter { have.add(it.id) }
                searchNext = p.next
            }.onFailure { searchNext = null }
            loadingMore = false
        }
    }

    // The category grid's next page (rows remember their search).
    var gridQuery by remember { mutableStateOf<Yt.Row?>(null) }
    fun moreGrid() {
        val tok = gridNext ?: return
        val cur = filtered ?: return
        if (loadingMore) return
        loadingMore = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Yt.searchPage("", null, tok) } }.onSuccess { p ->
                val have = cur.second.map { it.id }.toHashSet()
                if (filtered?.first == cur.first) filtered = cur.first to (cur.second + p.items.filter { Yt.lengthSeconds(it.length) >= 60 && have.add(it.id) })
                gridNext = p.next
            }.onFailure { gridNext = null }
            loadingMore = false
        }
    }

    fun search(typed: String) {
        val id = Yt.videoId(typed)
        if (id != null) { error = null; playId(id); return }
        // ⚠ With the advanced filters chosen but nothing typed (typing with a TV remote is slow), «جستجو» did
        // nothing at all. An empty box now searches a general word in the chosen language and type.
        val f0 = filters
        val text = typed.ifBlank {
            if (f0.isDefault) return
            val fa = f0.locale == null || f0.locale.hl == "fa"
            when { f0.type == 3 -> if (fa) "سریال" else "series"; f0.duration == 1 -> if (fa) "کلیپ" else "shorts"; else -> if (fa) "فیلم" else "movie" }
        }
        busy = true; error = null; nav = Nav.SEARCH
        scope.launch {
            // Series and playlists first (up to 8), then the videos — both asked at once. The filters decide
            // which of the two are asked for («فقط سریال» = lists only, «فقط ویدیو» = no lists).
            val f = filters
            runCatching {
                withContext(Dispatchers.IO) {
                    val lists = async { if (f.type == 1 || (f.type == 0 && !f.isDefault)) emptyList() else runCatching { Yt.searchLists(text) }.getOrDefault(emptyList()).take(if (f.type == 3) 40 else 8) }
                    val page = if (f.type == 3) Yt.Page(emptyList(), null) else Yt.searchPage(text, f.sp(), null, f.locale)
                    searchNext = page.next
                    lists.await() + page.items
                }
            }
                .onSuccess { searchHits = it; if (it.isEmpty()) error = "نتیجه‌ای برای جستجوی شما پیدا نشد." }
                .onFailure { e -> error = "در برقراری ارتباط مشکلی پیش آمده است." + (e.message?.let { " ($it)" } ?: " (${e.javaClass.simpleName})") }
            busy = false
        }
    }

    // Self-update: once per launch, ask the GitHub release page whether a newer version is out.
    var update by remember { mutableStateOf<app.tubereway.update.Updater.Release?>(null) }
    var checkMsg by remember { mutableStateOf<String?>(null) }
    fun checkUpdate(manual: Boolean) {
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { app.tubereway.update.Updater.check() } }
            r.onSuccess { rel -> if (rel != null) update = rel else if (manual) checkMsg = "نسخه شما به‌روز است" }
                .onFailure { if (manual) checkMsg = "اتصال به گیت‌هاب برقرار نشد" }
        }
    }
    LaunchedEffect(Unit) { checkUpdate(false) }
    update?.let { rel -> UpdateDialog(rel) { update = null } }

    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(region, topics) {
        busy = true
        runCatching { withContext(Dispatchers.IO) { Yt.homeRows(region.key, topics) } }.onSuccess { rows = it }
        busy = false
    }
    val lifecycle = (LocalContext.current as androidx.activity.ComponentActivity).lifecycle
    DisposableEffect(lifecycle) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) refresh() }
        lifecycle.addObserver(obs); onDispose { lifecycle.removeObserver(obs) }
    }
    if (incoming != null) { consumed(); if (Yt.videoId(incoming) == null) input = incoming; search(incoming) }

    // BACK: a filtered grid or search results → back to the list; a phone inline player → grid; otherwise Home.
    BackHandler(enabled = filtered != null) { filtered = null; series = null }
    BackHandler(enabled = filtered == null && searchHits != null && nav == Nav.SEARCH) { searchHits = null }
    BackHandler(enabled = !wide && st.videoId != null) { playback.close() }
    BackHandler(enabled = nav != Nav.HOME && searchHits == null && filtered == null) { nav = Nav.HOME }

    val compact = LocalConfiguration.current.screenWidthDp < 600
    val onNav: (Nav) -> Unit = { sel ->
        nav = sel
        if (sel != Nav.SEARCH) { searchHits = null }
        filtered = null; series = null
    }
    androidx.compose.runtime.CompositionLocalProvider(LocalCompact provides compact) {
    // A phone held upright gets the sections in a bottom bar; a TV or a landscape screen keeps the side menu.
    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(Tube.bg).let { if (compact) it.systemBarsPadding() else it }) {
    Row(Modifier.fillMaxWidth().weight(1f)) {
        // RTL: first child sits on the RIGHT → the sidebar. It self-manages its expand-on-focus.
        if (!compact) Sidebar(nav, onNav)
        Box(Modifier.weight(1f).fillMaxHeight()) {
            when {
                busy && rows.isEmpty() && nav == Nav.HOME -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
                filtered != null && seriesBusy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
                filtered != null -> {
                    val sh = seriesHit?.takeIf { series != null }
                    ResultsGrid(filtered!!.first, filtered!!.second,
                        mark = sh?.let { h -> (marks.any { it.id == h.id }) to { runCatching { app.tubereway.play.Bookmarks.toggle(ctx, h) }; refresh() } },
                        onMore = if (sh == null && gridNext != null) ({ moreGrid() }) else null, loadingMore = loadingMore) { choose(it) }
                }
                nav == Nav.HOME -> HomeScreen(rows, cont, onPlay = { play(it) })
                nav == Nav.SEARCH -> SearchScreen(input, { input = it }, { search(input) }, searchHits, busy, error, filters, { filters = it },
                    onMore = if (searchNext != null) ({ moreSearch() }) else null, loadingMore = loadingMore) { choose(it) }
                nav == Nav.CATEGORIES -> CategoriesScreen(rows) { row -> series = null; gridNext = row.next; filtered = row.title to row.items }
                nav == Nav.LIBRARY -> LibraryScreen(marks, onOpen = { choose(it) }, onClearAll = { runCatching { app.tubereway.play.Bookmarks.clear(ctx) }; refresh() })
                nav == Nav.HISTORY -> HistoryScreen(history, onPlay = { play(it) }, onDelete = { id -> runCatching { History.remove(ctx, id) }; refresh() }, onClearAll = { runCatching { History.clear(ctx) }; refresh() })
                nav == Nav.SETTINGS -> SettingsScreen(region, topics, checkMsg, onCheck = { checkMsg = "در حال بررسی…"; checkUpdate(true) }) { r, t -> Prefs.save(ctx, r, t); region = r; topics = t }
                else -> {}
            }
        }
    }
    if (compact) app.tubereway.ui.BottomBar(nav, onNav)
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
            Row2("ادامه دیدن", "▶", cont.map { it.hit }, cont.map { e -> val t = lenSeconds(e.hit.length); if (t > 0) (e.positionMs / 1000f) / t else 0f }, onPlay)
        }
        itemsIndexed(rows, key = { i, _ -> "r$i" }) { i, row ->
            val icon = if (i == 0) "🔥" else if (i == 1) "✨" else "•"
            val title = if (i == 0) "داغ امروز" else if (i == 1) "برای شما" else row.title
            PagedRow(title, icon, row, onPlay)
        }
    }
}

@Composable
private fun Hero(hit: SearchHit, index: Int, count: Int, playFocus: androidx.compose.ui.focus.FocusRequester, onPlay: () -> Unit) {
    val compact = LocalCompact.current
    Box(Modifier.fillMaxWidth().height(if (compact) 230.dp else 430.dp)) {
        Thumb(hit.thumb, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0x00090B0E), Color(0xE6090B0E)))))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x00090B0E), Color(0xCC090B0E)))))
        Column(Modifier.align(if (compact) Alignment.BottomEnd else Alignment.CenterEnd).fillMaxWidth(if (compact) 1f else 0.55f).padding(end = gutter(), start = if (compact) 16.dp else 0.dp, bottom = if (compact) 12.dp else 0.dp), horizontalAlignment = Alignment.End) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🔥 پیشنهاد ویژه امروز", color = Tube.text, fontSize = 15.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(Tube.red).padding(horizontal = 14.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(if (compact) 8.dp else 14.dp))
            Text(hit.title.ifBlank { "ویدیوی منتخب" }, color = Tube.text, fontSize = if (compact) 20.sp else 40.sp, fontFamily = Vazir, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            if (hit.author.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(hit.author, color = Tube.text2, fontSize = 18.sp, fontFamily = Vazir, maxLines = 1)
            }
            Spacer(Modifier.height(if (compact) 10.dp else 18.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // «جزئیات» opens nothing yet; on a phone it only took room (it wrapped onto two lines).
                if (!compact) { HeroButton("جزئیات", Icons.Outlined.Info, filled = false) {}; Spacer(Modifier.width(14.dp)) }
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
            .onFocusChangedCompat { focused = it }.clickable { onClick() }
            .padding(horizontal = if (LocalCompact.current) 18.dp else 28.dp, vertical = if (LocalCompact.current) 8.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = Tube.text, fontSize = if (LocalCompact.current) 16.sp else 20.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(8.dp))
        Icon(icon, contentDescription = null, tint = Tube.text, modifier = Modifier.size(22.dp))
    }
}

/**
 * A home row that keeps going: near its end it loads the next page of the search it came from.
 * ⚠ Rows used to stop after 16 cards («ویدیوهای بیشتری نشون میدن ولی بعد قطع میشه»).
 */
@Composable
private fun PagedRow(title: String, icon: String, row: Yt.Row, onPlay: (SearchHit) -> Unit) {
    var items by remember(row) { mutableStateOf(row.items) }
    var next by remember(row) { mutableStateOf(row.next) }
    var loading by remember(row) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun more() {
        val tok = next ?: return
        if (loading) return
        loading = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { Yt.searchPage("", null, tok) } }.onSuccess { p ->
                val have = items.map { it.id }.toHashSet()
                items = items + p.items.filter { Yt.lengthSeconds(it.length) >= 60 && have.add(it.id) }
                next = p.next
            }.onFailure { next = null }
            loading = false
        }
    }
    Row2(title, icon, items, null, onPlay, onNearEnd = if (next != null) ({ more() }) else null)
}

@Composable
private fun Row2(title: String, icon: String, items: List<SearchHit>, resumes: List<Float>?, onPlay: (SearchHit) -> Unit, onNearEnd: (() -> Unit)? = null) {
    val rowState = androidx.compose.foundation.lazy.rememberLazyListState()
    val nearEnd by remember(items.size) { androidx.compose.runtime.derivedStateOf {
        (rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= items.size - 4
    } }
    LaunchedEffect(nearEnd, items.size, onNearEnd != null) { if (nearEnd && items.isNotEmpty()) onNearEnd?.invoke() }
    if (items.isEmpty()) return
    Column(Modifier.padding(top = 10.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = gutter(), bottom = 10.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Tube.text, fontSize = if (LocalCompact.current) 19.sp else 24.sp, fontFamily = Vazir, fontWeight = FontWeight.Bold)
            Spacer(Modifier.width(8.dp)); Text(icon, fontSize = 20.sp)
        }
        val compact = LocalCompact.current
        LazyRow(state = rowState, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = gutter()), horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp)) {
            itemsIndexed(items, key = { _, h -> h.id }) { i, h ->
                VideoCard(h, width = if (compact) 250.dp else 300.dp, resumeFraction = resumes?.getOrNull(i) ?: 0f) { onPlay(h) }
            }
        }
    }
}

// ================= Search =================

@Composable
private fun SearchScreen(input: String, onInput: (String) -> Unit, onSubmit: () -> Unit, hits: List<SearchHit>?, busy: Boolean, error: String?,
                         filters: Yt.Filters, onFilters: (Yt.Filters) -> Unit, onMore: (() -> Unit)?, loadingMore: Boolean, onPlay: (SearchHit) -> Unit) {
    var showFilters by remember { mutableStateOf(false) }
    // TV remote: ↓ in the search box went back to the side menu (the box swallows the key and the focus search
    // picked the nearest thing below on the other side), so nothing under the box could be reached. ↓ now goes
    // to «جستجوی پیشرفته» explicitly, and opening the panel puts the focus on its «جستجو» button.
    val advFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val goFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var panelSeen by remember { mutableStateOf(false) }
    LaunchedEffect(showFilters) {
        if (showFilters) { panelSeen = true; kotlinx.coroutines.delay(150); runCatching { goFocus.requestFocus() } }
        // Closing the panel removed the focused button; without this the focus fell into the search box and
        // the on-screen keyboard popped up over the results.
        else if (panelSeen) { kotlinx.coroutines.delay(100); runCatching { advFocus.requestFocus() } }
    }
    Column(Modifier.fillMaxSize().padding(gutter())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Tube.red), contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Mic, contentDescription = "جستجوی صوتی", tint = Tube.text, modifier = Modifier.size(26.dp))
            }
            Spacer(Modifier.width(16.dp))
            Box(Modifier.weight(1f).clip(RoundedCornerShape(16.dp)).background(Tube.surface)) {
                OutlinedTextField(
                    input, onInput, Modifier.fillMaxWidth().onPreviewKeyEvent { e ->
                        if (e.type == androidx.compose.ui.input.key.KeyEventType.KeyDown && e.key == androidx.compose.ui.input.key.Key.DirectionDown) {
                            runCatching { advFocus.requestFocus() }; true
                        } else false
                    }, singleLine = true,
                    placeholder = { Text("جستجو در TubeReway", color = Tube.text2, fontFamily = Vazir) },
                    textStyle = androidx.compose.ui.text.TextStyle(color = Tube.text, fontFamily = Vazir, fontSize = 20.sp),
                    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = Color.Transparent, focusedBorderColor = Tube.red, cursorColor = Tube.red),
                    keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            item { TubePill(if (filters.isDefault) "⚙ جستجوی پیشرفته" else "⚙ جستجوی پیشرفته ●", showFilters, Modifier.focusRequester(advFocus)) { showFilters = !showFilters } }
            items(listOf("سفر و طبیعت", "فناوری", "موسیقی آرام", "ورزش")) { s -> TubePill(s, false) { onInput(s); onSubmit() } }
        }
        if (showFilters) {
            Spacer(Modifier.height(12.dp))
            // The panel is taller than a TV screen: it scrolls (the remote's focus brings each row into view),
            // and «جستجو» sits first so it is always one press away. It closes on «جستجو» to show the results.
            Column(Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TubePill("🔎 جستجو", true, Modifier.focusRequester(goFocus)) { showFilters = false; onSubmit() }
                    if (!filters.isDefault) TubePill("پاک کردن فیلترها", false) { onFilters(Yt.Filters()) }
                }
                FiltersPanel(filters) { f -> onFilters(f) }
                // …and again at the end: with the remote, the last row is where the viewer ends up after
                // choosing, and the top button has scrolled away («بعد دیگه چیزی نیست که انتخاب کنی تا بگرده»).
                Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TubePill("🔎 جستجو با این فیلترها", true) { showFilters = false; onSubmit() }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        if (!showFilters) when {
            busy -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
            error != null -> EmptyState(error)
            hits == null -> EmptyState("برای جستجو تایپ کنید و دکمه جستجو را بزنید.")
            hits.isEmpty() -> EmptyState("نتیجه‌ای برای جستجوی شما پیدا نشد.")
            else -> ResultsGrid("نتایج جستجو", hits, inScreen = true, onMore = onMore, loadingMore = loadingMore, onPlay = onPlay)
        }
    }
}

@Composable
private fun ResultsGrid(title: String, items: List<SearchHit>, inScreen: Boolean = false, mark: Pair<Boolean, () -> Unit>? = null,
                        onMore: (() -> Unit)? = null, loadingMore: Boolean = false, onPlay: (SearchHit) -> Unit) {
    val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    // Near the end of the grid (scrolled by touch or by the remote's focus), load the next page.
    val nearEnd by remember(items.size) { androidx.compose.runtime.derivedStateOf {
        val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        items.isNotEmpty() && last >= items.size - 6
    } }
    LaunchedEffect(nearEnd, items.size, onMore != null) { if (nearEnd && onMore != null && !loadingMore) onMore() }
    Column(Modifier.fillMaxSize()) {
        val compact = LocalCompact.current
        // Inside SearchScreen the screen's own gutter is already applied.
        val inner = if (inScreen) 0.dp else gutter()
        app.tubereway.ui.SectionTitle(title, Modifier.padding(start = inner, end = inner, top = if (compact) 12.dp else 24.dp, bottom = 12.dp).fillMaxWidth().wrapEnd())
        // A series page: «نشان کردن سریال» keeps the whole series in «نشان‌شده‌ها».
        mark?.let { (on, toggle) ->
            Row(Modifier.fillMaxWidth().padding(horizontal = inner).padding(bottom = 12.dp), horizontalArrangement = Arrangement.End) {
                TubePill(if (on) "★ سریال نشان شد" else "☆ نشان کردن سریال", on) { toggle() }
            }
        }
        val w = if (compact) ((LocalConfiguration.current.screenWidthDp - 2 * 16 - 12) / 2).dp else 280.dp
        LazyVerticalGrid(
            columns = GridCells.Fixed(cols(4)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = inner, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp),
            modifier = Modifier.fillMaxSize(),
            state = gridState,
        ) {
            items(items, key = { it.id }) { h -> VideoCard(h, width = w) { onPlay(h) } }
            if (loadingMore) item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Tube.red) }
            }
        }
    }
}

// trivial helper to right-align a full-width title in RTL
private fun Modifier.wrapEnd(): Modifier = this

// ================= Categories =================

@Composable
private fun CategoriesScreen(rows: List<Yt.Row>, onOpen: (Yt.Row) -> Unit) {
    val icons = mapOf("موسیقی" to "🎵", "ورزش" to "⚽", "فناوری" to "💻", "مستند" to "🎞", "آشپزی" to "🍳", "سفر" to "✈", "طبیعت" to "🌿", "آموزش" to "📚", "بازی" to "🎮", "خودرو" to "🚗", "اخبار" to "📰")
    Column(Modifier.fillMaxSize().padding(gutter())) {
        Text("دسته‌بندی‌ها", color = Tube.text, fontSize = pageTitle(), fontFamily = Vazir, fontWeight = FontWeight.ExtraBold, modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Spacer(Modifier.height(18.dp))
        val cats = rows.filter { it.items.isNotEmpty() }
        LazyVerticalGrid(columns = GridCells.Fixed(cols(3)), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxSize()) {
            items(cats, key = { it.title }) { row ->
                val icon = icons.entries.firstOrNull { row.title.contains(it.key) }?.value ?: "▦"
                PhotoTile(row.title, row.items.first().thumb, icon, Modifier.fillMaxWidth().aspectRatio(16f / 9f)) { onOpen(row) }
            }
        }
    }
}

// ================= Library (Phase 1: tabs + local-only states) =================

@Composable
private fun LibraryScreen(items: List<SearchHit>, onOpen: (SearchHit) -> Unit, onClearAll: () -> Unit) {
    // «نشان‌شده‌ها»: what the viewer marked with ☆ in the player or on a series page.
    Column(Modifier.fillMaxSize().padding(gutter())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (items.isNotEmpty()) TubePill("پاک کردن همه", false) { onClearAll() } else Spacer(Modifier.width(1.dp))
            Text("نشان‌شده‌ها", color = Tube.text, fontSize = pageTitle(), fontFamily = Vazir, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.height(18.dp))
        if (items.isEmpty()) { EmptyState("هنوز چیزی نشان نکرده‌اید. موقع دیدن ☆ را بزنید."); return }
        LazyVerticalGrid(columns = GridCells.Fixed(cols(4)), horizontalArrangement = Arrangement.spacedBy(if (LocalCompact.current) 12.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxSize()) {
            items(items, key = { it.id }) { h -> VideoCard(h, width = gridCard()) { onOpen(h) } }
        }
    }
}

// ================= History =================

@Composable
private fun HistoryScreen(entries: List<History.Entry>, onPlay: (SearchHit) -> Unit, onDelete: (String) -> Unit, onClearAll: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(gutter())) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (entries.isNotEmpty()) TubePill("پاک کردن همه", false) { onClearAll() } else Spacer(Modifier.width(1.dp))
            Text("تاریخچه دیدن", color = Tube.text, fontSize = pageTitle(), fontFamily = Vazir, fontWeight = FontWeight.ExtraBold)
        }
        Spacer(Modifier.height(18.dp))
        if (entries.isEmpty()) { EmptyState("هنوز ویدیویی ندیده‌اید."); return }
        LazyVerticalGrid(columns = GridCells.Fixed(cols(4)), horizontalArrangement = Arrangement.spacedBy(if (LocalCompact.current) 12.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(20.dp), modifier = Modifier.fillMaxSize()) {
            items(entries, key = { it.hit.id }) { e -> VideoCard(e.hit, width = gridCard()) { onPlay(e.hit) } }
        }
    }
}

// ================= Account (Phase 1 placeholder; Google sign-in is Phase 2) =================

// ================= Settings (region + topics; playback prefs placeholder rows) =================

@Composable
private fun SettingsScreen(region: Prefs.Region, topics: Set<String>, checkMsg: String?, onCheck: () -> Unit, onSave: (Prefs.Region, Set<String>) -> Unit) {
    var selRegion by remember { mutableStateOf(region) }
    var selTopics by remember { mutableStateOf(if (topics.isEmpty()) Yt.TOPICS.map { it.key }.toSet() else topics) }
    val topicCols = cols(3)
    Column(Modifier.fillMaxSize().padding(gutter()), horizontalAlignment = Alignment.End) {
        Text("به‌روزرسانی", color = Tube.text, fontSize = pageTitle(), fontFamily = Vazir, fontWeight = FontWeight.ExtraBold)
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
            items(Yt.TOPICS.chunked(topicCols)) { chunk ->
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
            Text("نسخه " + app.tubereway.util.Fmt.faDigits(app.tubereway.BuildConfig.VERSION_NAME).replace('.', '٫'), color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                checkMsg?.let { Text(it, color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir) }
                TubePill("بررسی به‌روزرسانی", false) { onCheck() }
            }
        }
    }
}

/** «نسخه جدید آمده»: download from GitHub, then hand it to the system installer. */
@Composable
private fun UpdateDialog(rel: app.tubereway.update.Updater.Release, onDismiss: () -> Unit) {
    if (app.tubereway.update.Updater.isTv) TvUpdateDialog(rel, onDismiss) else PhoneUpdateDialog(rel, onDismiss)
}

/**
 * Phone build: the app does not download or install APKs itself — Google Play Protect blocked an app that does
 * as «Harmful app». The notice names the official GitHub page and opens the new APK's download in the browser.
 */
@Composable
private fun PhoneUpdateDialog(rel: app.tubereway.update.Updater.Release, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val page = "github.com/Stanleyhardi99/TubeReway/releases/latest"
    var noBrowser by remember { mutableStateOf(false) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Tube.surface,
        title = { Text("نسخه جدید " + app.tubereway.util.Fmt.faDigits(rel.version).replace('.', '٫'), color = Tube.text, fontFamily = Vazir, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text("نسخه جدید TubeReway آمده است. فقط از صفحه رسمی برنامه در گیت‌هاب دانلود و نصب کنید:", color = Tube.text2, fontFamily = Vazir)
                Spacer(Modifier.height(8.dp))
                Text(page, color = Tube.text, fontSize = 15.sp, fontFamily = Vazir)
                if (noBrowser) {
                    Spacer(Modifier.height(8.dp))
                    Text("مرورگری روی این دستگاه پیدا نشد؛ همین آدرس را در مرورگر بزنید.", color = Tube.textDisabled, fontSize = 13.sp, fontFamily = Vazir)
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                runCatching {
                    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(rel.apkUrl))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    onDismiss()
                }.onFailure { noBrowser = true }
            }) { Text("دانلود از گیت‌هاب", color = Tube.red, fontFamily = Vazir) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("بعداً", color = Tube.text2, fontFamily = Vazir) } },
    )
}

/**
 * TV build: downloads the new APK from the official GitHub page and opens the installer — typing a link with a
 * remote is not an option. Only a file signed with this app's own key is handed to the installer.
 */
@Composable
private fun TvUpdateDialog(rel: app.tubereway.update.Updater.Release, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var apk by remember { mutableStateOf<java.io.File?>(null) }
    var needPermission by remember { mutableStateOf(false) }
    val U = app.tubereway.update.Updater
    fun installNow(f: java.io.File) {
        if (!U.sameSigner(ctx, f)) { apk = null; err = "فایل دانلودشده امضای TubeReway را ندارد و نصب نشد."; return }
        if (!U.canInstall(ctx)) { needPermission = true; return }
        needPermission = false
        runCatching { U.install(ctx, f) }.onFailure { err = "نصب باز نشد" }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (progress == null || apk != null || err != null) onDismiss() },
        containerColor = Tube.surface,
        title = { Text("نسخه جدید " + app.tubereway.util.Fmt.faDigits(rel.version).replace('.', '٫'), color = Tube.text, fontFamily = Vazir, fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Text(when {
                    err != null -> err!!
                    needPermission -> "تلویزیون برای بار اول اجازه نصب می‌خواهد. این عادی است و فقط یک بار لازم است.\n" +
                        "«رفتن به تنظیمات» را بزنید، اجازه نصب را برای TubeReway روشن کنید، برگردید و «نصب» را بزنید."
                    apk != null -> "دانلود تمام شد. امضای فایل بررسی شد و همان امضای TubeReway است ✓"
                    progress != null -> "در حال دانلود… " + (progress!!.takeIf { it >= 0 }?.let { app.tubereway.util.Fmt.faNum((it * 100).toLong()) + "٪" } ?: "")
                    else -> "نسخه جدید TubeReway آماده است. الان به‌روز شود؟"
                }, color = Tube.text2, fontFamily = Vazir)
                Spacer(Modifier.height(10.dp))
                Text("از صفحه رسمی برنامه در گیت‌هاب دانلود می‌شود:\ngithub.com/Stanleyhardi99/TubeReway", color = Tube.textDisabled, fontSize = 13.sp, fontFamily = Vazir)
                progress?.takeIf { it >= 0 && apk == null }?.let {
                    Spacer(Modifier.height(10.dp))
                    androidx.compose.material3.LinearProgressIndicator(progress = { it }, color = Tube.red, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            val busy = progress != null && apk == null && err == null
            androidx.compose.material3.TextButton(enabled = !busy, onClick = {
                val f = apk
                if (needPermission) { U.askInstallPermission(ctx); needPermission = false; return@TextButton }
                if (f != null) { installNow(f); return@TextButton }
                err = null; progress = 0f
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { U.download(ctx, rel) { p -> scope.launch { progress = p } } } }
                        .onSuccess { apk = it; installNow(it) }
                        .onFailure { err = "دانلود نشد؛ دوباره امتحان کنید."; progress = null }
                }
            }) { Text(when { needPermission -> "رفتن به تنظیمات"; apk != null -> "نصب"; err != null -> "دوباره"; else -> "به‌روزرسانی" }, color = Tube.red, fontFamily = Vazir) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("بعداً", color = Tube.text2, fontFamily = Vazir) } },
    )
}

/** «جستجوی پیشرفته»: what kind, how long, how sorted, how recent, which language/country, HD only. */
@Composable
private fun FiltersPanel(f: Yt.Filters, onChange: (Yt.Filters) -> Unit) {
    @Composable fun line(title: String, opts: List<Pair<String, Boolean>>, pick: (Int) -> Unit) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(opts.size) { i -> TubePill(opts[i].first, opts[i].second) { pick(i) } }
            }
            Spacer(Modifier.width(12.dp))
            Text(title, color = Tube.text2, fontSize = 15.sp, fontFamily = Vazir, maxLines = 1, softWrap = false)
        }
    }
    val types = listOf(0 to "همه", 1 to "فقط ویدیو", 3 to "فیلم و سریال")
    line("نوع", types.map { it.second to (f.type == it.first) }) { onChange(f.copy(type = types[it].first)) }
    val durs = listOf(0 to "همه", 1 to "کلیپ کوتاه (زیر ۴ دقیقه)", 3 to "متوسط", 2 to "بلند (بالای ۲۰ دقیقه)")
    line("مدت", durs.map { it.second to (f.duration == it.first) }) { onChange(f.copy(duration = durs[it].first)) }
    val sorts = listOf(0 to "مرتبط‌ترین", 3 to "پربازدیدترین", 2 to "جدیدترین")
    line("ترتیب", sorts.map { it.second to (f.sort == it.first) }) { onChange(f.copy(sort = sorts[it].first)) }
    val dates = listOf(0 to "همه", 2 to "امروز", 3 to "این هفته", 4 to "این ماه", 5 to "امسال")
    line("زمان", dates.map { it.second to (f.date == it.first) }) { onChange(f.copy(date = dates[it].first)) }
    val locs = listOf<Yt.Locale?>(null) + Yt.LOCALES.drop(1)
    line("زبان", locs.map { (it?.label ?: "فارسی") to (f.locale == it) }) { onChange(f.copy(locale = locs[it])) }
    line("کیفیت", listOf("همه" to !f.hd, "فقط HD" to f.hd)) { onChange(f.copy(hd = it == 1)) }
}
