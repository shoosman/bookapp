package com.shoosman.bookapp.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.remember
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoStories
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import com.shoosman.bookapp.App
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.shoosman.bookapp.data.BookEntity
import com.shoosman.bookapp.data.BookStatus
import com.shoosman.bookapp.data.ReadingMode
import com.shoosman.bookapp.data.audioProgress
import com.shoosman.bookapp.data.hasAudio
import com.shoosman.bookapp.data.hasText
import com.shoosman.bookapp.data.progress
import com.shoosman.bookapp.data.textProgress
import com.shoosman.bookapp.ui.common.Cover

/** Размер обложек на полках главной (настройка «Обложки на главной»). */
val LocalTileScale = androidx.compose.runtime.compositionLocalOf { 1f }

const val SHELF_ALL = -1
const val SHELF_RECENT = -2

private class Shelf(val title: String, val filter: Int, val books: List<BookEntity>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeTab(
    books: List<BookEntity>?,
    importer: Importer,
    onOpenBook: (Long) -> Unit,
    onRead: (Long) -> Unit,
    onListen: (Long) -> Unit,
    onShelf: (Int) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.AutoStories, null, Modifier.size(29.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(10.dp))
                        Text("Чтец", fontSize = 25.sp, fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    IconButton(enabled = !importer.busy, onClick = { importer.open() }) {
                        Icon(Icons.Filled.Add, "Добавить книгу", tint = MaterialTheme.colorScheme.primary)
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        if (books == null) return@Scaffold
        if (books.isEmpty()) {
            Box(Modifier.padding(padding).fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "Здесь будут ваши книги.\n\nНажмите «+» и выберите файл книги или аудиокниги — текст и аудио одной книги потом можно объединить.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            return@Scaffold
        }

        val visible = remember(books) { App.instance.repo.seriesIndex(books).representatives(books) }
        val reading = visible.filter { it.status == BookStatus.READING }
        val current = reading.filter { it.lastOpenedAt > 0 }.maxByOrNull { it.lastOpenedAt } ?: reading.firstOrNull()
        // Главная показывает превью полок, а не пытается отрисовать всю библиотеку.
        // Полный список и группировка циклов доступны во вкладке «Библиотека».
        val shelves = remember(visible) {
            listOf(
                Shelf("Читаю", BookStatus.READING,
                    visible.filter { it.status == BookStatus.READING && it.id != current?.id }.take(12)),
                Shelf("Хочу прочитать", BookStatus.WANT,
                    visible.filter { it.status == BookStatus.WANT }.take(12)),
                Shelf("Недавно добавленные", SHELF_RECENT,
                    if (visible.size > 4) visible.sortedByDescending { it.addedAt }.take(12) else emptyList()),
                Shelf("Прочитано", BookStatus.FINISHED,
                    visible.filter { it.status == BookStatus.FINISHED }
                        .sortedByDescending { it.finishedAt }.take(12)),
            ).filter { it.books.isNotEmpty() }
        }

        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            if (current != null) {
                item { ContinueCard(current, onOpenBook, onRead, onListen) }
            }
            items(shelves, key = { it.title }) { shelf ->
                ShelfRow(shelf, onOpenBook, onShelf)
            }
        }
    }
}

@Composable
private fun ContinueCard(
    book: BookEntity,
    onOpenBook: (Long) -> Unit,
    onRead: (Long) -> Unit,
    onListen: (Long) -> Unit,
) {
    val ctx = LocalContext.current
    fun resumeLastMode() {
        when (ReadingMode.get(ctx, book.id)) {
            ReadingMode.TEXT -> when {
                book.hasText -> onRead(book.id)
                book.hasAudio -> onListen(book.id)
                else -> onOpenBook(book.id)
            }
            ReadingMode.AUDIO -> when {
                book.hasAudio -> onListen(book.id)
                book.hasText -> onRead(book.id)
                else -> onOpenBook(book.id)
            }
            else -> when {
                book.hasText -> onRead(book.id)
                book.hasAudio -> onListen(book.id)
                else -> onOpenBook(book.id)
            }
        }
    }
    val palette = MaterialTheme.colorScheme
    val hasFiles = book.hasText || book.hasAudio
    Card(
        colors = CardDefaults.cardColors(containerColor = palette.surfaceContainerLow),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable(onClickLabel = if (hasFiles) "Продолжить" else "О книге") { resumeLastMode() },
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(book.title, book.author, book.coverPath,
                Modifier.size(88.dp, 128.dp).clickable(onClickLabel = "О книге") { onOpenBook(book.id) })
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(if (hasFiles) "Продолжить" else "Читаю",
                    style = MaterialTheme.typography.labelMedium, color = palette.primary)
                Text(book.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 19.sp, lineHeight = 23.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp).clickable { onOpenBook(book.id) })
                if (book.author.isNotBlank()) {
                    Text(book.author, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                }
                if (hasFiles) {
                    LinearProgressIndicator(progress = { book.progress },
                        modifier = Modifier.padding(top = 10.dp).fillMaxWidth().height(3.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    val compact = PaddingValues(horizontal = 2.dp)
                    if (book.hasText) {
                        TextButton(onClick = { onRead(book.id) }, contentPadding = compact, modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, "Читать", Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("${(book.textProgress * 100).toInt()}%", maxLines = 1)
                        }
                    }
                    if (book.hasAudio) {
                        TextButton(onClick = { onListen(book.id) }, contentPadding = compact, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Filled.Headphones, "Слушать", Modifier.size(18.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("${(book.audioProgress * 100).toInt()}%", maxLines = 1)
                        }
                    }
                    if (!hasFiles) Spacer(Modifier.weight(1f))
                    IconButton(onClick = { onOpenBook(book.id) }) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "О книге и статус", tint = palette.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun ShelfRow(shelf: Shelf, onOpenBook: (Long) -> Unit, onShelf: (Int) -> Unit) {
    Column(Modifier.padding(top = 12.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { onShelf(if (shelf.filter == SHELF_RECENT) SHELF_ALL else shelf.filter) }
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(shelf.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Вся полка", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(shelf.books, key = { it.id }) { book ->
                BookTile(book) { onOpenBook(book.id) }
            }
        }
    }
}

@Composable
private fun BookTile(book: BookEntity, onClick: () -> Unit) {
    val k = LocalTileScale.current
    Column(Modifier.width(104.dp * k).clickable(onClick = onClick)) {
        Cover(book.title, book.author, book.coverPath, Modifier.size(104.dp * k, 152.dp * k))
        if (book.progress > 0f && book.status != BookStatus.FINISHED) {
            LinearProgressIndicator(
                progress = { book.progress },
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp),
            )
        }
        Text(
            book.title,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (book.author.isNotBlank()) {
            Text(
                book.author,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
