package com.shoosman.bookapp.ui.library

import androidx.compose.foundation.clickable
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

private class SeriesGroup(override val key: String, val title: String, val author: String, val books: List<BookEntity>) : Entry

private fun surnameKey(author: String): String =
    author.substringBefore(',').substringBefore(" и др").trim().lowercase().replace('ё', 'е').split(' ', '.').lastOrNull { it.isNotBlank() }.orEmpty()

/** Группируем серии за линейное время, включая первый том без поля «Цикл». */
private fun groupSeries(list: List<BookEntity>): List<Entry> {
    val exact = HashMap<String, String>()
    val blankAuthor = HashMap<String, String>()
    val anyAuthor = HashMap<String, String>()
    for (book in list) {
        if (book.series.isBlank()) continue
        val seriesKey = SeriesGuess.key(book.series)
        val authorKey = surnameKey(book.author)
        exact.putIfAbsent("$seriesKey|$authorKey", book.series)
        if (authorKey.isBlank()) blankAuthor.putIfAbsent(seriesKey, book.series)
        anyAuthor.putIfAbsent(seriesKey, book.series)
    }

    fun nameFor(book: BookEntity): String {
        if (book.series.isNotBlank()) return book.series
        SeriesGuess.guess(book.title)?.let { return it.series }
        val titleKey = SeriesGuess.key(book.title)
        val authorKey = surnameKey(book.author)
        return exact["$titleKey|$authorKey"]
            ?: blankAuthor[titleKey]
            ?: (if (authorKey.isBlank()) anyAuthor[titleKey] else null)
            ?: ""
    }

    val keys = HashMap<Long, String>(list.size)
    val names = HashMap<Long, String>(list.size)
    val groups = HashMap<String, MutableList<BookEntity>>()
    for (book in list) {
        val series = nameFor(book)
        if (series.isEmpty()) continue
        val key = SeriesGuess.key(series) + "|" + surnameKey(book.author)
        keys[book.id] = key
        names[book.id] = series
        groups.getOrPut(key) { ArrayList() }.add(book)
    }

    val placed = HashSet<String>()
    val result = ArrayList<Entry>(list.size)
    for (book in list) {
        val key = keys[book.id]
        val members = if (key == null) emptyList() else groups[key].orEmpty()
        if (members.size < 2) {
            result.add(Single(book))
            continue
        }
        if (key != null && placed.add(key)) {
            val series = names[book.id].orEmpty()
            val seriesKey = SeriesGuess.key(series)
            val sorted = members.sortedWith(compareBy<BookEntity>(
                {
                    if (it.seriesIndex > 0f) it.seriesIndex
                    else if (it.series.isBlank() && SeriesGuess.key(it.title) == seriesKey) 1f
                    else Float.MAX_VALUE
                },
                { it.title.lowercase() },
            ))
            result.add(SeriesGroup("s$key", series, book.author, sorted))
        }
    }
    return result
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
    var searching by rememberSaveable { mutableStateOf(false) }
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Название или автор") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text("Библиотека", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    }
                },
                actions = {
                    if (searching) {
                        IconButton(onClick = {
                            if (query.isNotEmpty()) query = "" else searching = false
                        }) { Icon(Icons.Filled.Close, if (query.isNotEmpty()) "Очистить поиск" else "Закрыть поиск") }
                    } else {
                        IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Поиск") }
                    }
                    if (!searching) {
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
                            Icon(Icons.Filled.Add, "Добавить книгу", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val all = books ?: return@Scaffold
        val shelfCounts = remember(all) { BookStatus.ordered.associateWith { status -> all.count { it.status == status } } }
        val downloadedCount = remember(all) { all.count { it.hasText || it.hasAudio } }
        val genres = remember(all) {
            all.flatMap { it.genreList }.groupingBy { it }.eachCount()
                .entries.sortedByDescending { it.value }.map { it.key to it.value }
        }
        val q = query.trim().lowercase()
        val shown = remember(all, shelf, downloadedOnly, genre, q, sort) {
            all.asSequence()
                .filter { q.isNotBlank() || shelf == SHELF_ALL || it.status == shelf }
                .filter { !downloadedOnly || it.hasText || it.hasAudio }
                .filter { genre.isEmpty() || genre in it.genreList }
                .filter {
                    BookSearch.matches(q, it.title, it.author, it.series, it.genres)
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
        val entries = remember(shown, grouped) {
            if (grouped) groupSeries(shown) else shown.map { Single(it) }
        }
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (importer.busy || cleaning) LinearProgressIndicator(Modifier.fillMaxWidth())

            val palette = MaterialTheme.colorScheme
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
                    (listOf(SHELF_ALL) + BookStatus.ordered).forEach { s ->
                        val count = if (s == SHELF_ALL) all.size else shelfCounts[s] ?: 0
                        val selected = if (q.isNotBlank()) s == SHELF_ALL else shelf == s
                        TextButton(
                            onClick = { query = ""; searching = false; onShelfChange(s) },
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = if (selected) palette.primary else palette.onSurfaceVariant,
                                containerColor = if (selected) palette.primary.copy(alpha = 0.09f) else Color.Transparent,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp),
                        ) {
                            Text((if (s == SHELF_ALL) "Все" else BookStatus.label(s)) + "  $count",
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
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
                                    items(e.books, key = { "${e.key}/${it.id}" }) { book ->
                                        BookRow(book, showSeries = false, nested = true) { onOpenBook(book.id) }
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
            Text(group.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (group.author.isNotBlank()) {
                Text(
                    group.author,
                    style = MaterialTheme.typography.bodyMedium,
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
private fun BookRow(book: BookEntity, showSeries: Boolean, nested: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = if (nested) 12.dp else 16.dp, end = 16.dp, top = if (nested) 5.dp else 8.dp, bottom = if (nested) 5.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (nested) {
            Text(
                if (book.seriesIndex > 0f) SeriesGuess.format(book.seriesIndex) else "·",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.width(28.dp),
            )
            Spacer(Modifier.width(10.dp))
        }
        Cover(book.title, book.author, book.coverPath, if (nested) Modifier.size(40.dp, 58.dp) else Modifier.size(52.dp, 76.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                book.title,
                style = if (nested) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (showSeries && book.series.isNotBlank()) {
                Text(
                    book.series + if (book.seriesIndex > 0f) " · ${SeriesGuess.format(book.seriesIndex)}" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (book.author.isNotBlank() && !nested) {
                Text(
                    book.author,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (book.hasText || book.hasAudio || book.rating > 0 || book.progress > 0f) {
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tint = MaterialTheme.colorScheme.onSurfaceVariant
                    if (book.hasText) Icon(Icons.AutoMirrored.Filled.MenuBook, "Есть текст", Modifier.size(16.dp), tint = tint)
                    if (book.hasAudio) Icon(Icons.Filled.Headphones, "Есть аудио", Modifier.size(16.dp), tint = tint)
                    if (book.rating > 0) {
                        Icon(Icons.Filled.Star, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                        Text("${book.rating}", style = MaterialTheme.typography.labelMedium, color = tint)
                    }
                    if (book.progress > 0f) {
                        LinearProgressIndicator(progress = { book.progress }, modifier = Modifier.weight(1f).padding(start = 4.dp))
                        Text("${(book.progress * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = tint)
                    }
                }
            }
        }
    }
}
