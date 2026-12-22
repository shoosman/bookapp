import androidx.compose.animation.core.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import kotlin.math.abs
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import com.shoosman.bookapp.text.*
import com.shoosman.bookapp.ui.reader.*

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Reader(s: State, c: BookContent, back: () -> Unit) {
    val b = s.selected ?: return
    val list = rememberLazyListState(c.paragraphAt(b.textChar))
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var hit by remember { mutableStateOf<ReaderSearchResult?>(null) }
    var results by remember { mutableStateOf(emptyList<ReaderSearchResult>()) }
    var searching by remember { mutableStateOf(false) }
    var paged by remember { mutableStateOf(s.prefs.getBoolean("paged", false)) }
    var modeMenu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    val chapter = c.chapterAt(b.textChar)
    val size = s.size
    val density = LocalDensity.current
    val gap = with(density) { 13.dp.roundToPx() }
    val headingGap = with(density) { 18.dp.roundToPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val scrollMeasure = rememberTextMeasurer()
    val pages = key(c, paged, viewport, size, measurer) {
        produceState<List<BookPage>>(emptyList()) {
            if (paged && viewport.width > 0 && viewport.height > 0) {
                delay(90) // Wait for live window resizing to settle.
                value = withContext(Dispatchers.Default) {
                    paginate(c, viewport.height - 2, gap, headingGap) { p ->
                        measurer.lines(p, size, viewport.width)
                    }
                }
            }
        }.value
    }
    val index = pages.pageAt(b.textChar)
    val gesture = remember(paged) { PageGesture() }
    val focus = remember { FocusRequester() }
    val bookFocus = remember { FocusRequester() }
    LaunchedEffect(query) {
        results = emptyList()
        searching = query.trim().length >= 2
        if (searching) {
            delay(180)
            results = withContext(Dispatchers.Default) { ReaderSearch.find(c, query) }
            searching = false
        }
    }
    LaunchedEffect(s.panel) {
        if (s.panel == "Поиск") focus.requestFocus() else bookFocus.requestFocus()
    }
    suspend fun scrollTo(pos: Int) {
        val i = c.paragraphAt(pos)
        val p = c.paragraphs[i]
        val offset = if (pos <= p.start || viewport.width <= 0) 0 else {
            val layout = scrollMeasure.wrap(p, size, viewport.width)
            val line = layout.getLineForOffset((pos - p.start).coerceAtMost(p.text.length))
            layout.getLineTop(line).toInt() + if (p.heading) headingGap else 0
        }
        list.scrollToItem(i, offset)
    }
    LaunchedEffect(list, paged, viewport.width > 0) {
        if (paged || viewport.width <= 0) return@LaunchedEffect
        scrollTo(s.selected?.textChar ?: 0)
        snapshotFlow { list.firstVisibleItemIndex }.collect { i ->
            if (!paged && i != c.paragraphAt(s.selected?.textChar ?: 0)) s.position(c.paragraphs[i].start)
        }
    }
    fun setMode(enabled: Boolean) {
        modeMenu = false
        if (paged == enabled) return
        if (enabled && viewport.width > 0) {
            val p = c.paragraphs[list.firstVisibleItemIndex]
            val y = list.firstVisibleItemScrollOffset - if (p.heading) headingGap else 0
            val layout = scrollMeasure.wrap(p, size, viewport.width)
            val line = layout.getLineForVerticalPosition(y.coerceAtLeast(0).toFloat())
            val start = p.start + layout.getLineStart(line)
            val end = p.start + layout.getLineEnd(line)
            if (b.textChar !in start until end) s.position(start)
        }
        paged = enabled
        s.prefs.putBoolean("paged", enabled)
        bookFocus.requestFocus()
    }
    fun jump(pos: Int, result: ReaderSearchResult? = null) {
        hit = result
        if (paged) s.position(pos) else scope.launch {
            scrollTo(pos)
            s.position(pos)
        }
        bookFocus.requestFocus()
    }
    fun turn(dir: Int) {
        if (paged) {
            val current = pages.pageAt(s.selected?.textChar ?: 0)
            pages.getOrNull(current + dir)?.let { s.position(it.start) }
        } else {
            scope.launch { list.scroll { scrollBy(dir * list.layoutInfo.viewportSize.height * .85f) } }
        }
    }
    fun toggle(panel: String) { s.panel = if (s.panel == panel) "" else panel }
    Column(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        if (editing || modeMenu || e.type != KeyEventType.KeyDown ||
            e.isMetaPressed || e.isCtrlPressed || e.isAltPressed) return@onPreviewKeyEvent false
        val dir = when (e.key) {
            Key.PageDown, Key.DirectionRight -> 1
            Key.Spacebar -> if (e.isShiftPressed) -1 else 1
            Key.PageUp, Key.DirectionLeft -> -1
            else -> return@onPreviewKeyEvent false
        }
        turn(dir)
        true
    }) {
        Row(Modifier.background(palette.surface).fillMaxWidth().padding(12.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton({ s.panel = ""; back() }) { Text("‹  Библиотека") }
            Text(b.title, Modifier.padding(horizontal = 16.dp).weight(1f), fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box {
                TextButton({ modeMenu = true }) {
                    Text(if (paged) "Страницы" else "Прокрутка")
                    Icon(Icons.Default.ArrowDropDown, "Режим чтения")
                }
                DropdownMenu(modeMenu, { modeMenu = false }) {
                    for ((mode, title) in listOf(false to "Прокрутка", true to "Страницы")) {
                        DropdownMenuItem(text = { Text(title) }, onClick = { setMode(mode) },
                            trailingIcon = { if (mode == paged) Icon(Icons.Default.Check, "Выбрано") })
                    }
                }
            }
            TextButton({ toggle("Главы") }) { Text("Главы") }
            TextButton({ toggle("Закладки") }) { Text("Закладки") }
            TextButton({ toggle("Поиск") }) { Text("Поиск  ⌘F") }
            Symbol(Icons.Default.BookmarkAdd, "Добавить закладку  ⌘D", s::mark)
            TextButton({ s.size = (s.size-1).coerceAtLeast(14); s.prefs.putInt("size",s.size) }) { Text("А−") }
            TextButton({ s.size = (s.size+1).coerceAtMost(36); s.prefs.putInt("size",s.size) }) { Text("А+") }
            Symbol(if (s.dark) Icons.Default.LightMode else Icons.Default.DarkMode, "Сменить тему") {
                s.dark = !s.dark; s.prefs.putBoolean("dark", s.dark)
            }
        }
        HorizontalDivider()
        Row(Modifier.weight(1f)) {
            if (s.panel.isNotEmpty()) {
                Column(Modifier.width(302.dp).fillMaxHeight().background(palette.surface).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(s.panel, Modifier.weight(1f), fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                        Symbol(Icons.Default.Close, "Скрыть панель") { s.panel = "" }
                    }
                    if (s.panel == "Поиск") {
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus).onFocusChanged { editing = it.isFocused },
                            singleLine = true, placeholder = { Text("Найти в книге") }, shape = round)
                        Text(when {
                            query.trim().length < 2 -> "Введите хотя бы два символа"
                            searching -> "Ищу…"
                            results.isEmpty() -> "Совпадений нет"
                            results.size == 500 -> "Первые 500 совпадений"
                            else -> "Найдено · ${results.size}"
                        }, Modifier.padding(vertical = 12.dp), fontSize = 13.sp)
                    }
                    LazyColumn {
                        when (s.panel) {
                            "Поиск" -> items(results) { r ->
                                PanelItem(r.chapter, r.excerpt, hit == r) { jump(r.charPos, r) }
                            }
                            "Главы" -> itemsIndexed(c.chapters) { i, ch ->
                                PanelItem("", ch.title, chapter == i) { jump(ch.start) }
                            }
                            "Закладки" -> {
                                val marks = b.bookmarks.filterNot { it.deleted || it.charPos < 0 }
                                if (marks.isEmpty()) item { Text("Нажмите ⌘D, чтобы сохранить место.", fontSize = 14.sp) }
                                items(marks) { mark ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(Modifier.weight(1f)) {
                                            PanelItem(percent(mark.charPos.toDouble()/c.totalChars),
                                                mark.note.ifEmpty { mark.snippet }, false) { jump(mark.charPos) }
                                        }
                                        Symbol(Icons.Default.Close, "Удалить закладку") {
                                            s.change(b.copy(bookmarks = b.bookmarks.map {
                                                if (it.id == mark.id) it.copy(deleted = true) else it
                                            }))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val highlight = if (s.dark) Color(0xff865428) else Color(0xffffdf7e)
            Box(Modifier.weight(1f).fillMaxHeight().focusRequester(bookFocus).focusable()
                .onPointerEvent(PointerEventType.Scroll) { event ->
                    if (paged && pages.isNotEmpty()) {
                        val change = event.changes.first()
                        val d = change.scrollDelta
                        val dir = gesture.scroll(change.uptimeMillis, if (abs(d.x) > abs(d.y)) d.x else d.y)
                        if (dir != 0) turn(dir)
                        change.consume()
                    }
                }, contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 820.dp).fillMaxSize().padding(44.dp, 24.dp)
                    .onSizeChanged { viewport = it }) {
                    if (paged) {
                        if (pages.isEmpty()) CircularProgressIndicator(Modifier.align(Alignment.Center).size(28.dp))
                        else key(pages) { SinglePage(c, pages, index, size, hit, highlight) }
                    } else {
                        SelectionContainer {
                            LazyColumn(Modifier.fillMaxSize(), state = list) {
                                items(c.paragraphs) { p ->
                                    BasicText(searchHighlighted(p.text, p.start, hit, highlight),
                                        Modifier.fillMaxWidth().padding(top = if (p.heading) 18.dp else 0.dp, bottom = 13.dp),
                                        style = p.readerStyle(size).copy(color = palette.onBackground))
                                }
                            }
                        }
                    }
                }
                if (!paged) VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(c.chapters.getOrNull(chapter)?.title.orEmpty(), Modifier.weight(1f), fontSize = 13.sp,
                color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (paged && pages.isNotEmpty()) {
                IconButton({ turn(-1) }, enabled = index > 0) {
                    Icon(Icons.Default.ChevronLeft, "Предыдущая страница")
                }
                Text("${index + 1} / ${pages.size}", fontSize = 13.sp)
                IconButton({ turn(1) }, enabled = index < pages.lastIndex) {
                    Icon(Icons.Default.ChevronRight, "Следующая страница")
                }
                Spacer(Modifier.weight(1f))
            }
            Text(percent(b.textPercent), color = palette.primary, fontSize = 13.sp)
        }
    }
}

// Swap the text edge-on, so even during the turn only one page is visible.
@Composable
private fun SinglePage(c: BookContent, pages: List<BookPage>, index: Int, size: Int,
                       hit: ReaderSearchResult?, highlight: Color) {
    var shown by remember { mutableIntStateOf(index) }
    val angle = remember { Animatable(0f) }
    LaunchedEffect(index) {
        val step = index - shown
        if (abs(step) == 1) {
            angle.animateTo(-90f * step, tween(115, easing = FastOutLinearInEasing))
            shown = index
            angle.snapTo(90f * step)
            angle.animateTo(0f, tween(130, easing = LinearOutSlowInEasing))
        } else {
            shown = index
            angle.snapTo(0f)
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds().graphicsLayer {
        rotationY = angle.value
        cameraDistance = 32f * density
        alpha = 1f - abs(angle.value) / 100f
    }) {
        key(shown) {
            val density = LocalDensity.current
            SelectionContainer {
                Column(Modifier.fillMaxWidth()) {
                    for (piece in pages[shown].parts) {
                        val p = c.paragraphs[piece.paragraph]
                        val text = p.text.substring(piece.from, piece.until).removeSuffix("\n").removeSuffix("\r")
                        BasicText(searchHighlighted(text, p.start + piece.from, hit, highlight),
                            Modifier.fillMaxWidth().padding(top = with(density) { piece.gap.toDp() }),
                            style = p.readerStyle(size).copy(color = palette.onBackground))
                    }
                }
            }
        }
    }
}

@Composable
private fun PanelItem(title: String, body: String, active: Boolean, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(round).background(if (active) palette.primaryContainer else Color.Transparent)
        .clickable(onClick = click).padding(10.dp)) {
        if (title.isNotEmpty()) Text(title, fontSize = 12.sp, color = palette.primary)
        Text(body, fontSize = 14.sp, lineHeight = 19.sp)
    }
}
