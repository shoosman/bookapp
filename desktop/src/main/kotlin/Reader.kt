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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.shoosman.bookapp.data.*
import com.shoosman.bookapp.sync.BookDoc
import kotlinx.coroutines.*
import java.io.File
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import com.shoosman.bookapp.text.*
import com.shoosman.bookapp.ui.reader.*

@Composable
fun Reader(s: State, c: BookContent, back: () -> Unit) {
    val b = s.selected ?: return
    val list = rememberLazyListState(c.paragraphAt(b.textChar))
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var hit by remember { mutableStateOf<ReaderSearchResult?>(null) }
    var results by remember { mutableStateOf(emptyList<ReaderSearchResult>()) }
    var searching by remember { mutableStateOf(false) }
    val chapter by remember { derivedStateOf { c.chapterAt(c.paragraphs[list.firstVisibleItemIndex].start) } }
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
    LaunchedEffect(list) {
        snapshotFlow { list.firstVisibleItemIndex }.collect { i ->
            if (i != c.paragraphAt(s.selected?.textChar ?: 0)) s.position(c.paragraphs[i].start)
        }
    }
    fun jump(pos: Int, result: ReaderSearchResult? = null) {
        hit = result
        scope.launch {
            list.scrollToItem(c.paragraphAt(pos))
            s.position(pos)
        }
    }
    fun toggle(panel: String) { s.panel = if (s.panel == panel) "" else panel }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.background(palette.surface).fillMaxWidth().padding(12.dp, 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            TextButton({ s.panel = ""; back() }) { Text("‹  Библиотека") }
            Text(b.title, Modifier.padding(horizontal = 16.dp).weight(1f), fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().focusRequester(focus),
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
            Box(Modifier.weight(1f).fillMaxHeight().focusRequester(bookFocus).onKeyEvent { e ->
                val dir = when (e.key) {
                    Key.PageDown, Key.Spacebar, Key.DirectionRight -> 1
                    Key.PageUp, Key.DirectionLeft -> -1
                    else -> 0
                }
                if (e.type == KeyEventType.KeyDown && dir != 0) {
                    scope.launch { list.scroll { scrollBy(dir * list.layoutInfo.viewportSize.height * .85f) } }
                    true
                } else false
            }.focusable(), contentAlignment = Alignment.TopCenter) {
                SelectionContainer {
                    LazyColumn(Modifier.widthIn(max = 820.dp).fillMaxHeight(), state = list,
                        contentPadding = PaddingValues(horizontal = 44.dp, vertical = 24.dp)) {
                        itemsIndexed(c.paragraphs) { _, p ->
                            val heading = p.kind in listOf(ParaKind.TITLE, ParaKind.SUBTITLE)
                            Text(searchHighlighted(p.text, p.start, hit,
                                if (s.dark) Color(0xff865428) else Color(0xffffdf7e)),
                                Modifier.fillMaxWidth().padding(top = if (heading) 18.dp else 0.dp, bottom = 13.dp),
                                fontFamily = FontFamily.Serif, fontWeight = if (heading) FontWeight.Bold else FontWeight.Normal,
                                fontSize = (if (heading) s.size + 5 else s.size).sp, lineHeight = (s.size * 1.56f).sp)
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text(c.chapters.getOrNull(chapter)?.title.orEmpty(), Modifier.weight(1f), fontSize = 13.sp,
                color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(percent(b.textPercent), color = palette.primary, fontSize = 13.sp)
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
