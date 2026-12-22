package com.shoosman.bookapp.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.PauseCircleOutline
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.sp
import com.shoosman.bookapp.data.BookCycle
import com.shoosman.bookapp.data.SeriesIndex
import com.shoosman.bookapp.data.VolumeRow
import com.shoosman.bookapp.data.volumeRows
import com.shoosman.bookapp.ui.book.EditionsDialog
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.draw.shadow
import com.shoosman.bookapp.App
import kotlinx.coroutines.launch
import com.shoosman.bookapp.data.BookSearch
import com.shoosman.bookapp.data.BookEntity
import com.shoosman.bookapp.data.BookStatus
import com.shoosman.bookapp.data.SeriesGuess
import com.shoosman.bookapp.data.genreList
import com.shoosman.bookapp.data.hasAudio
import com.shoosman.bookapp.data.hasText
import com.shoosman.bookapp.data.progress
import com.shoosman.bookapp.ui.common.Cover
import com.shoosman.bookapp.ui.home.Importer
import com.shoosman.bookapp.ui.home.SHELF_ALL

private val sorts = listOf("Недавно открытые", "Название", "Автор", "Дата добавления", "Оценка")

/** Строка списка: отдельная книга или цикл из нескольких книг. */
private sealed interface Entry {
    val key: String
}

private class Single(val book: BookEntity) : Entry {
    override val key = "b${book.id}"
}

private class SeriesGroup(val cycle: BookCycle, val rows: List<VolumeRow>) : Entry {
    override val key = "s" + cycle.key
    val books = rows.map { it.book }
    val title = cycle.name
    val author = cycle.author
}

private fun groupSeries(shown: List<BookEntity>, index: SeriesIndex): List<Entry> {
    val visible = shown.mapTo(hashSetOf()) { it.id }
    val placed = hashSetOf<String>()
    return buildList {
        for (book in shown) {
            val cycle = index[book]
            if (cycle == null || cycle.books.size == 1) {
                add(Single(index.display(book)))
            } else if (placed.add(cycle.key)) {
                val rows = volumeRows(cycle.books.filter { it.id in visible })
                if (rows.size == 1 && rows.first().copies.size == 1) add(Single(rows.first().book))
                else add(SeriesGroup(cycle, rows))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTab(
    books: List<BookEntity>?,
    shelf: Int,
    onShelfChange: (Int) -> Unit,
    importer: Importer,
    onOpenBook: (Long) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) }
    var sortMenu by remember { mutableStateOf(false) }
    var grouped by rememberSaveable { mutableStateOf(true) }
    var genre by rememberSaveable { mutableStateOf("") }
    var downloadedOnly by rememberSaveable { mutableStateOf(false) }
    var confirmCleanup by remember { mutableStateOf(false) }
    var cleaning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var genreMenu by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(setOf<String>()) }

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val all = books ?: return
    val repo = App.instance.repo
    val index = remember(all) { repo.seriesIndex(all) }
    val distinct = remember(all, index) { index.representatives(all) }
    val counts = remember(distinct) { BookStatus.ordered.associateWith { status -> distinct.count { it.status == status } } }
    val downloadedCount = remember(all) { all.count { it.hasText || it.hasAudio } }
    val palette = MaterialTheme.colorScheme
    val genres = remember(all) {
        all.flatMap { it.genreList }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key to it.value }
    }
    var editions by remember { mutableStateOf<List<BookEntity>?>(null) }
    editions?.let { EditionsDialog(it, { editions = null }, onOpenBook) }
    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = palette.surfaceVariant, modifier = Modifier.width(284.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 14.dp)) {
                        Icon(Icons.Filled.AutoStories, null, tint = palette.primary, modifier = Modifier.size(29.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Чтец", fontWeight = FontWeight.Bold, fontSize = 25.sp)
                    }
                    Button(onClick = { scope.launch { drawer.close(); importer.open() } },
                        enabled = !importer.busy, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Add, null, Modifier.size(20.dp))
                        Text("Добавить книгу")
                    }
                    Spacer(Modifier.height(20.dp))
                    (listOf(SHELF_ALL) + BookStatus.ordered).forEach { status ->
                        if (status == BookStatus.READING) Text("ПОЛКИ", Modifier.padding(12.dp, 16.dp),
                            letterSpacing = 1.4.sp, fontSize = 11.sp, color = palette.onSurfaceVariant)
                        val selected = shelf == status
                        val symbol = when (status) {
                            BookStatus.READING -> Icons.AutoMirrored.Filled.MenuBook
                            BookStatus.WANT -> Icons.Filled.BookmarkBorder
                            BookStatus.FINISHED -> Icons.Filled.CheckCircleOutline
                            BookStatus.DROPPED -> Icons.Filled.PauseCircleOutline
                            else -> Icons.AutoMirrored.Filled.LibraryBooks
                        }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(if (selected) palette.surface else Color.Transparent)
                            .clickable { query = ""; onShelfChange(status); scope.launch { drawer.close() } }
                            .padding(12.dp, 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(symbol, null, Modifier.size(18.dp), tint = if (selected) palette.primary else palette.onSurfaceVariant)
                            Text(if (status == SHELF_ALL) "Все книги" else BookStatus.label(status),
                                Modifier.weight(1f).padding(start = 10.dp), fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                            Text((counts[status] ?: distinct.size).toString(), fontSize = 12.sp, color = palette.onSurfaceVariant)
                        }
                    }
                }
            }
        },
    ) {
    Scaffold(
        containerColor = palette.surface,
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { scope.launch { drawer.open() } }) {
                    Icon(Icons.Filled.Menu, "Полки")
                } },
                title = { Text(if (shelf == SHELF_ALL || query.isNotBlank()) "Библиотека" else BookStatus.label(shelf),
                    fontWeight = FontWeight.Bold, fontSize = 23.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                        Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.Sort, "Сортировка") }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                sorts.forEachIndexed { i, label ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        leadingIcon = { if (i == sort) Icon(Icons.Filled.Check, null) },
                                        onClick = { sort = i; sortMenu = false },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Освободить место: прочитанные") },
                                    enabled = !cleaning && books.orEmpty().any {
                                        it.status == BookStatus.FINISHED && (it.hasText || it.hasAudio)
                                    },
                                    onClick = { sortMenu = false; confirmCleanup = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("Циклы вместе") },
                                    leadingIcon = { Checkbox(checked = grouped, onCheckedChange = null) },
                                    onClick = { grouped = !grouped; sortMenu = false },
                                )
                            }
                        }
                    IconButton(enabled = !importer.busy, onClick = { importer.open() }) {
                        Icon(Icons.Filled.Add, "Добавить книгу", tint = palette.primary)
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val q = query.trim().lowercase()
        val shown = remember(all, shelf, downloadedOnly, genre, q, sort) {
            all.asSequence()
                .filter { q.isNotBlank() || shelf == SHELF_ALL || it.status == shelf }
                .filter { !downloadedOnly || it.hasText || it.hasAudio }
                .filter { genre.isEmpty() || genre in it.genreList }
                .filter {
                    BookSearch.matches(q, it.title, it.author, it.series, index[it]?.name.orEmpty(), it.genres)
                }
                .toList()
                .let { list ->
                    when (sort) {
                        1 -> list.sortedBy { it.title.lowercase() }
                        2 -> list.sortedBy { it.author.lowercase() }
                        3 -> list.sortedByDescending { it.addedAt }
                        4 -> list.sortedByDescending { it.rating }
                        else -> list.sortedByDescending { maxOf(it.lastOpenedAt, it.addedAt) }
                    }
                }
        }
        val entries = remember(shown, grouped, index) {
            if (grouped) groupSeries(shown, index) else shown.map { Single(it) }
        }
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (importer.busy || cleaning) LinearProgressIndicator(Modifier.fillMaxWidth())

            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(query, { query = it }, singleLine = true,
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp),
                    placeholder = { Text("Книга, автор, цикл", fontSize = 15.sp, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(21.dp)) },
                    trailingIcon = if (query.isBlank()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Close, "Очистить") }
                    }),
                )
                Box {
                    IconButton(onClick = { genreMenu = true }) {
                        Icon(Icons.Filled.Tune, "Жанры и скачанные книги",
                            tint = if (downloadedOnly || genre.isNotBlank()) palette.primary else palette.onSurfaceVariant)
                    }
                    DropdownMenu(expanded = genreMenu, onDismissRequest = { genreMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Скачанные · $downloadedCount") },
                            leadingIcon = { Checkbox(checked = downloadedOnly, onCheckedChange = null) },
                            onClick = { downloadedOnly = !downloadedOnly; genreMenu = false },
                        )
                        if (genres.isNotEmpty()) {
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text("Все жанры") },
                                leadingIcon = { if (genre.isEmpty()) Icon(Icons.Filled.Check, null) },
                                onClick = { genre = ""; genreMenu = false })
                            genres.forEach { (g, n) ->
                                DropdownMenuItem(text = { Text("$g · $n") },
                                    leadingIcon = { if (g == genre) Icon(Icons.Filled.Check, null) },
                                    onClick = { genre = g; genreMenu = false })
                            }
                        }
                    }
                }
            }
            if (downloadedOnly || genre.isNotEmpty()) {
                TextButton(onClick = { downloadedOnly = false; genre = "" }, modifier = Modifier.padding(start = 8.dp)) {
                    Text(listOfNotNull("Скачанные".takeIf { downloadedOnly }, genre.takeIf { it.isNotEmpty() })
                        .joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    Icon(Icons.Filled.Close, "Сбросить фильтры", Modifier.size(16.dp))
                }
            }
            HorizontalDivider(color = palette.outlineVariant.copy(alpha = 0.45f))
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        when {
                            all.isEmpty() -> "Здесь пока пусто.\nНажмите «+» и выберите файл книги или аудиокниги."
                            q.isNotEmpty() -> "Ничего не найдено"
                            else -> "На этой полке пока нет книг"
                        },
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    for (e in entries) {
                        when (e) {
                            is Single -> item(key = e.key) { BookRow(e.book, showSeries = true) { onOpenBook(e.book.id) } }
                            is SeriesGroup -> {
                                val open = q.isNotEmpty() || e.key in expanded
                                item(key = e.key) {
                                    SeriesRow(e, open) {
                                        expanded = if (e.key in expanded) expanded - e.key else expanded + e.key
                                    }
                                }
                                if (open) {
                                    items(e.rows, key = { "${e.key}/${it.book.id}" }) { row ->
                                        BookRow(row.book, showSeries = false, nested = true,
                                            copies = row.copies.size, showCopies = { editions = row.copies }) { onOpenBook(row.book.id) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
    if (confirmCleanup) {
        val removable = books.orEmpty().filter { it.status == BookStatus.FINISHED && (it.hasText || it.hasAudio) }
        AlertDialog(
            onDismissRequest = { confirmCleanup = false },
            title = { Text("Удалить скачанные файлы прочитанных книг?") },
            text = { Text("Будут удалены текст и аудио у ${removable.size} прочитанных книг. Карточки, оценки, заметки и полка «Прочитано» сохранятся. Восстановить файлы можно только повторной загрузкой.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmCleanup = false
                    cleaning = true
                    scope.launch {
                        try {
                            val app = App.instance
                            removable.forEach { book ->
                                app.player.forget(book.id)
                                app.repo.deleteFiles(book.id)
                            }
                        } finally {
                            cleaning = false
                        }
                    }
                }) { Text("Удалить файлы") }
            },
            dismissButton = { TextButton(onClick = { confirmCleanup = false }) { Text("Отмена") } },
        )
    }

}

@Composable
private fun SeriesRow(group: SeriesGroup, open: Boolean, onToggle: () -> Unit) {
    val finished = group.books.count { it.status == BookStatus.FINISHED }
    val reading = group.books.any { it.status == BookStatus.READING }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Стопка обложек: первая книга цикла сверху
        Box(Modifier.size(64.dp, 84.dp)) {
            group.books.getOrNull(2)?.let { Cover(it.title, it.author, it.coverPath, Modifier.size(50.dp, 72.dp).offset(14.dp, 0.dp)) }
            group.books.getOrNull(1)?.let { Cover(it.title, it.author, it.coverPath, Modifier.size(52.dp, 76.dp).offset(7.dp, 4.dp)) }
            val first = group.books.first()
            Cover(first.title, first.author, first.coverPath, Modifier.offset(0.dp, 4.dp).shadow(3.dp).size(56.dp, 80.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(group.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (group.author.isNotBlank()) {
                Text(
                    group.author,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val n = group.books.size
            Text(
                "Цикл · $n ${plural(n, "книга", "книги", "книг")}" +
                    (if (finished in 1 until n) " · прочитано $finished" else if (finished == n) " · всё прочитано" else "") +
                    (if (reading) " · читаю" else ""),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Icon(
            if (open) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            if (open) "Свернуть" else "Развернуть",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun plural(n: Int, one: String, few: String, many: String): String {
    val m10 = n % 10
    val m100 = n % 100
    return when {
        m10 == 1 && m100 != 11 -> one
        m10 in 2..4 && m100 !in 12..14 -> few
        else -> many
    }
}

@Composable
private fun BookRow(book: BookEntity, showSeries: Boolean, nested: Boolean = false,
                    copies: Int = 1, showCopies: () -> Unit = {}, onClick: () -> Unit) {
    val palette = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 2.dp)
        .clip(RoundedCornerShape(12.dp))
        .background(if (nested) palette.background else Color.Transparent)
        .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (nested) Text(if (book.seriesIndex > 0) SeriesGuess.format(book.seriesIndex) else "·",
            Modifier.width(32.dp), color = palette.primary, fontSize = 14.sp)
        Cover(book.title, book.author, book.coverPath, Modifier.size(45.dp, 64.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(book.title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (book.author.isNotBlank() && !nested) Text(book.author, fontSize = 13.sp, lineHeight = 17.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (showSeries && book.series.isNotBlank()) Text(book.series +
                if (book.seriesIndex > 0) " · № ${SeriesGuess.format(book.seriesIndex)}" else "",
                color = palette.primary, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val info = listOfNotNull(BookStatus.label(book.status),
                if (book.hasText) book.textFormat?.uppercase() ?: "Текст" else null,
                if (book.hasAudio) "Аудио" else null,
                if (book.progress > 0) "${(book.progress * 100).toInt()}%" else null,
                if (book.rating > 0) "★ ${book.rating}" else null)
            Text(info.joinToString(" · "), fontSize = 12.sp, lineHeight = 16.sp, color = palette.onSurfaceVariant)
        }
        if (copies > 1) TextButton(onClick = showCopies) { Text("Версии · $copies", fontSize = 12.sp) }
    }
}
