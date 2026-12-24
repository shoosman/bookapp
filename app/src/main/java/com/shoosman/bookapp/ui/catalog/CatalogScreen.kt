package com.shoosman.bookapp.ui.catalog

import com.shoosman.bookapp.ErrorText
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.toMutableStateList
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.shoosman.bookapp.App
import com.shoosman.bookapp.CrashLog
import com.shoosman.bookapp.data.BookSearch
import com.shoosman.bookapp.data.BookInfo
import com.shoosman.bookapp.data.BookStatus
import com.shoosman.bookapp.data.hasText
import com.shoosman.bookapp.data.hasAudio
import com.shoosman.bookapp.data.CoverFinder
import com.shoosman.bookapp.data.authorKey
import com.shoosman.bookapp.data.Opds
import com.shoosman.bookapp.data.OpdsCatalog
import com.shoosman.bookapp.data.OpdsEntry
import com.shoosman.bookapp.data.OpdsFeed
import com.shoosman.bookapp.data.SeriesGuess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLEncoder

/**
 * Каталог OPDS: разделы, жанры, новинки, поиск и скачивание доступных файлов.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(onOpenBook: (Long) -> Unit, onWebsite: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val localBooks by App.instance.repo.dao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val downloadedKeys = remember(localBooks) {
        localBooks.asSequence().filter { it.hasText || it.hasAudio }
            .map { CoverFinder.norm(it.title) to authorKey(it.author) }.toHashSet()
    }
    fun downloaded(entry: OpdsEntry): Boolean {
        val title = CoverFinder.norm(entry.title)
        return entry.authors.any { (title to authorKey(it)) in downloadedKeys }
    }
    val catalogs = Opds.presets
    // На главном экране каталога — один поиск по Флибусте.
    var catalogUrl by rememberSaveable { mutableStateOf("") }
    val catalog = catalogs.firstOrNull { it.url == catalogUrl }
    val stack = rememberSaveable(
        saver = androidx.compose.runtime.saveable.listSaver<androidx.compose.runtime.snapshots.SnapshotStateList<String>, String>(
            save = { it.toList() },
            restore = { it.filter(Opds::allowed).toMutableStateList() },
        ),
    ) { mutableStateListOf<String>().apply { if (catalogUrl.isNotEmpty()) add(catalogUrl) } }
    var feed by remember { mutableStateOf<OpdsFeed?>(null) }
    val extra = remember { mutableStateListOf<OpdsEntry>() }
    val listState = rememberLazyListState()
    var loadingMore by remember { mutableStateOf(false) }
    var next by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var byAuthor by rememberSaveable { mutableStateOf(false) }
    var localSearchResults by remember { mutableStateOf<List<OpdsEntry>?>(null) }
    var localJob by remember { mutableStateOf<Job?>(null) }
    var localSearchBusy by remember { mutableStateOf(false) }
    var localSearchError by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<OpdsEntry?>(null) }
    var reload by remember { mutableStateOf(0) }
    var template by remember { mutableStateOf<String?>(null) }
    var globalQuery by rememberSaveable { mutableStateOf("") }
    var globalSearching by remember { mutableStateOf(false) }
    var globalResults by remember { mutableStateOf<List<OpdsEntry>>(emptyList()) }
    var globalErrors by remember { mutableStateOf(0) }

    // После обновления старые источники удалены. Если был открыт другой
    // каталог, возвращаемся к единому поиску Флибусты.
    LaunchedEffect(catalogUrl, catalogs) {
        if (catalogUrl.isNotEmpty() && catalog == null) {
            catalogUrl = ""
            stack.clear()
        }
    }

    LaunchedEffect(globalQuery, catalogs, catalogUrl) {
        val q = globalQuery.trim()
        globalResults = emptyList()
        globalSearching = false
        globalErrors = 0
        if (catalogUrl.isNotEmpty() || q.length < 2) return@LaunchedEffect
        globalSearching = true
        try {
            delay(300)
            val unique = LinkedHashMap<String, OpdsEntry>()
            val normalized = CoverFinder.norm(q)
            fun publish(results: List<OpdsEntry>) {
                for (book in results) {
                    val key =
                        CoverFinder.norm(book.title) + "|" +
                            CoverFinder.norm(book.authors.firstOrNull().orEmpty())
                    val prev = unique[key]
                    unique[key] = if (prev == null) book else prev.copy(
                        downloads = (prev.downloads + book.downloads).distinctBy { it.second },
                        related = (prev.related + book.related).distinct(),
                        genres = (prev.genres + book.genres).distinct(),
                        coverUrl = prev.coverUrl ?: book.coverUrl,
                        summary = prev.summary.ifBlank { book.summary },
                    )
                }
                globalResults = unique.values.sortedByDescending { book ->
                    val title = CoverFinder.norm(book.title)
                    val author = CoverFinder.norm(book.authors.joinToString(" "))
                    when {
                        title == normalized -> 100
                        title.startsWith(normalized) -> 80
                        title.contains(normalized) -> 60
                        author.contains(normalized) -> 40
                        BookSearch.matches(q, book.authors.joinToString(" ")) -> 35
                        else -> 0
                    }
                }
            }
            Opds.searchBooks(catalogs.single(), q) { books ->
                if (q == globalQuery.trim() && catalogUrl.isEmpty()) publish(books)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            globalErrors++
        } finally {
            if (isActive) globalSearching = false
        }
    }

    fun cancelSearch() {
        localJob?.cancel()
        localJob = null
        localSearchBusy = false
        localSearchResults = null
        localSearchError = null
    }

    fun openCatalog(c: OpdsCatalog?) {
        cancelSearch()
        catalogUrl = c?.url.orEmpty()
        stack.clear()
        if (c != null) stack.add(c.url)
        searching = false
        query = ""
    }

    val current = stack.lastOrNull()?.takeIf(Opds::allowed)
    LaunchedEffect(current, reload) {
        feed = null
        extra.clear()
        next = null
        error = null
        if (current == null) return@LaunchedEffect
        loading = true
        try {
            val result = Opds.load(current, forceRefresh = reload > 0)
            feed = result
            next = result.nextUrl
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            CrashLog.note("Каталог: ${e.javaClass.simpleName} ${e.message}")
            error = ErrorText.ru(e, "Каталог не открылся")
        } finally {
            if (isActive) loading = false
        }
    }
    LaunchedEffect(catalogUrl) {
        template = catalog?.let { runCatching { Opds.searchTemplate(it) }.getOrNull() }
    }
    // Подгружаем следующую страницу до достижения конца списка.
    LaunchedEffect(current, next, feed, extra.size) {
        val url = next ?: return@LaunchedEffect
        val count = (feed?.entries?.size ?: 0) + extra.size
        if (count == 0 || loadingMore) return@LaunchedEffect
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .first { it >= count - 5 && it >= 0 }
        if (loadingMore || next != url) return@LaunchedEffect
        loadingMore = true
        try {
            val page = Opds.load(url)
            extra.addAll(page.entries)
            next = page.nextUrl?.takeUnless { it == url }
        } catch (e: Exception) {
            CrashLog.note("Каталог, следующая страница: ${e.message}")
        } finally {
            loadingMore = false
        }
    }


    fun go(url: String) {
        if (url != stack.lastOrNull()) stack.add(url)
    }

    BackHandler(enabled = stack.isNotEmpty()) {
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else openCatalog(null)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (stack.isNotEmpty()) {
                        IconButton(onClick = { if (stack.size > 1) stack.removeAt(stack.lastIndex) else openCatalog(null) }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                        }
                    }
                },
                title = {
                    if (searching && catalog != null) {
                        TextField(
                            value = query,
                            onValueChange = { cancelSearch(); query = it },
                            placeholder = { Text(if (byAuthor) "Автор" else "Название или автор") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (query.isNotBlank()) {
                                    cancelSearch()
                                    if (byAuthor && catalog.isFlibustaLike && template != null) {
                                        localSearchResults = null
                                        go(Opds.searchUrl(template!!, query, authors = true))
                                    } else {
                                        val submittedQuery = query
                                        val submittedCatalog = catalog
                                        localJob = scope.launch {
                                            localSearchBusy = true
                                            localSearchResults = null
                                            localSearchError = null
                                            try {
                                                val matches = Opds.searchBooks(submittedCatalog, submittedQuery) { partial ->
                                                    if (query == submittedQuery && catalogUrl == submittedCatalog.url) {
                                                        localSearchResults = partial
                                                    }
                                                }
                                                if (query == submittedQuery && catalogUrl == submittedCatalog.url) {
                                                    localSearchResults = matches
                                                }
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (e: Exception) {
                                                if (query == submittedQuery && catalogUrl == submittedCatalog.url) {
                                                    localSearchError = ErrorText.ru(e, "Поиск не удался")
                                                }
                                            } finally {
                                                if (isActive) localSearchBusy = false
                                            }
                                        }
                                    }
                                }
                            }),
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            when {
                                catalog == null -> "Флибуста · OPDS"
                                stack.size > 1 -> feed?.title ?: catalog.name
                                else -> catalog.name
                            },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = onWebsite) { Text("Сайт") }
                    if (catalog != null) {
                        if (template != null) {
                            if (searching) IconButton(onClick = {
                                cancelSearch()
                                if (query.isNotEmpty()) {
                                    query = ""
                                    localSearchResults = null
                                    localSearchError = null
                                } else {
                                    searching = false
                                    localSearchResults = null
                                    localSearchError = null
                                }
                            }) { Icon(Icons.Filled.Close, if (query.isNotEmpty()) "Очистить поиск" else "Закрыть поиск") }
                            else IconButton(onClick = { searching = true }) { Icon(Icons.Filled.Search, "Поиск") }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Ещё") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text("В начало каталога") },
                                    leadingIcon = { Icon(Icons.Filled.Home, null) },
                                    onClick = { menu = false; openCatalog(catalog) },
                                )
                                DropdownMenuItem(text = { Text("К поиску") }, onClick = { menu = false; openCatalog(null) })
                            }
                        }
                    }
                },
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (catalog == null) {
                OutlinedTextField(
                    value = globalQuery,
                    onValueChange = { globalQuery = it },
                    label = { Text("Поиск по Флибусте") },
                    placeholder = { Text("Название книги или автор") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (globalQuery.isNotEmpty()) IconButton(onClick = { globalQuery = "" }) {
                            Icon(Icons.Filled.Close, "Очистить поиск")
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                )
                if (globalQuery.trim().length >= 2) {
                    Text(
                        "Поиск по названию и автору на flibusta.is",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                    if (globalSearching) {
                        LinearSearchProgress()
                    }
                    if (globalErrors > 0 && !globalSearching) {
                        Text("Не удалось получить ответ от flibusta.is. Проверьте подключение.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
                    }
                    if (!globalSearching && globalErrors == 0 && globalResults.isEmpty()) {
                        Text("Совпадений нет", modifier = Modifier.padding(16.dp))
                    }
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(globalResults, key = { it.id + "|" + it.title + "|" + it.authors.firstOrNull() }) { book ->
                            BookRow(book, downloaded(book)) { selected = book }
                            HorizontalDivider()
                        }
                    }
                    return@Column
                }
                CatalogList(
                    catalogs,
                    onOpen = { openCatalog(it) },
                )
                return@Column
            }
            if (searching && catalog.isFlibustaLike) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !byAuthor, onClick = { cancelSearch(); byAuthor = false }, label = { Text("Книги") })
                    FilterChip(selected = byAuthor, onClick = { cancelSearch(); byAuthor = true }, label = { Text("Авторы") })
                }
            }
            val f = feed
            when {
                localSearchBusy && localSearchResults == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                localSearchError != null -> Box(
                    Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center
                ) { Text(localSearchError!!, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                localSearchResults != null -> {
                    val results = localSearchResults.orEmpty()
                    if (localSearchBusy) LinearSearchProgress()
                    if (results.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Совпадений нет", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
                            items(results, key = { it.id + "|" + it.title + "|" + it.authors.firstOrNull() }) { e ->
                                BookRow(e, downloaded(e)) { selected = e }
                                HorizontalDivider()
                            }
                        }
                    }
                }
                loading && f == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                error != null -> Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(error!!, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Адрес: ${catalog.url}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { reload++ }) { Text("Повторить") }
                    }
                }
                f != null -> {
                    val all = f.entries + extra
                    if (all.isEmpty()) {
                        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                            Text("Ничего не нашлось", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 32.dp)) {
                            items(all, key = { it.id + "|" + it.navUrl + "|" + it.title }) { e ->
                                if (e.isBook) BookRow(e, downloaded(e)) { selected = e } else NavRow(e) { e.navUrl?.let { go(it) } }
                                HorizontalDivider()
                            }
                            next?.let { url ->
                                item {
                                    var more by remember { mutableStateOf(false) }
                                    TextButton(
                                        enabled = !more && !loadingMore,
                                        onClick = {
                                            more = true
                                            scope.launch {
                                                runCatching { Opds.load(url) }.onSuccess {
                                                    extra.addAll(it.entries)
                                                    next = it.nextUrl?.takeUnless { newUrl -> newUrl == url }
                                                }
                                                more = false
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                                    ) { Text(if (more) "Загружаю…" else "Ещё") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selected?.let { e ->
        BookSheet(
            e,
            allowDownload = true,
            onDismiss = { selected = null },
            onRelated = { url -> selected = null; if (catalog == null) openCatalog(catalogs.single()); go(url) },
            onOpenBook = { id -> selected = null; onOpenBook(id) },
        )
    }

}

@Composable
private fun LinearSearchProgress() {
    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
}

@Composable
private fun CatalogList(
    catalogs: List<OpdsCatalog>,
    onOpen: (OpdsCatalog) -> Unit,
) {
    LazyColumn(contentPadding = PaddingValues(bottom = 32.dp)) {
        items(catalogs, key = { it.url }) { c ->
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(c) }
                    .padding(start = 16.dp, top = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Флибуста · книжный каталог",
                        style = MaterialTheme.typography.titleMedium)
                    Text(
                        c.host + " · OPDS · поиск по текстам и доступным файлам",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun NavRow(e: OpdsEntry, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.titleMedium)
            if (e.summary.isNotBlank()) {
                Text(
                    e.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CoverThumb(url: String?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(5.dp))) {
        if (url != null) {
            AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Box(Modifier.fillMaxSize().padding(0.dp)) {
                androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) { drawRect(Color(0xFF8A7F96)) }
            }
        }
    }
}

@Composable
private fun BookRow(e: OpdsEntry, isDownloaded: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        CoverThumb(e.coverUrl, Modifier.size(54.dp, 78.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(e.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (isDownloaded) Text("Скачано", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary)
            if (e.downloads.any { (mime, url) ->
                mime.startsWith("audio/") ||
                    url.substringBefore('?').lowercase().let { path ->
                        listOf(".mp3", ".m4a", ".m4b", ".ogg", ".opus", ".flac", ".aac", ".mp3.zip").any { path.endsWith(it) }
                    }
            }) {
                Text("Есть аудиофайл", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary)
            }
            if (e.authors.isNotEmpty()) {
                Text(
                    e.authors.joinToString(", "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (e.series.isNotBlank()) {
                Text(
                    e.series + if (e.seriesIndex > 0f) " · ${SeriesGuess.format(e.seriesIndex)}" else "",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (e.genres.isNotEmpty()) {
                Text(
                    e.genres.take(3).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookSheet(
    e: OpdsEntry,
    allowDownload: Boolean,
    onDismiss: () -> Unit,
    onRelated: (String) -> Unit,
    onOpenBook: (Long) -> Unit,
) {
    val repo = App.instance.repo
    val author = e.authors.joinToString(", ")
    val books by repo.dao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val existing = remember(books, e) {
        val titleKey = CoverFinder.norm(e.title)
        val authors = (e.authors + author).map(::authorKey).toSet()
        books.filter { CoverFinder.norm(it.title) == titleKey && authorKey(it.author) in authors }
            .maxByOrNull { (if (it.hasText) 1 else 0) + (if (it.hasAudio) 1 else 0) }
    }
    // Сначала файл и OPDS, затем недостающие данные из Литреса.
    suspend fun completeImport(id: Long, useCatalogTitle: Boolean = false) {
        repo.updateMetadata(id) { book ->
            book.copy(
                title = if (useCatalogTitle || book.title.isBlank() || book.title == "Без названия")
                    e.title.ifBlank { book.title } else book.title,
                author = book.author.ifBlank { author },
                annotation = book.annotation.ifBlank { e.summary },
                genres = book.genres.ifBlank { e.genres.joinToString("; ") },
                series = book.series.ifBlank { e.series },
                seriesIndex = if (book.seriesIndex == 0f &&
                    (book.series.isBlank() || CoverFinder.norm(book.series) == CoverFinder.norm(e.series)))
                    e.seriesIndex else book.seriesIndex,
            )
        }
        App.instance.enricher.schedule(id)
    }

    var adding by remember { mutableStateOf(false) }
    var addError by remember { mutableStateOf<String?>(null) }
    var replacementAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun askBeforeReplacing(files: List<Pair<String, String>>, action: () -> Unit) {
        val hasNewAudio = files.any { (type, url) ->
            type.startsWith("audio/") || url.substringBefore('?').endsWith(".zip", true)
        }
        val hasNewText = files.any { (type, url) ->
            type.contains("epub") || type.contains("fb2") ||
                url.substringBefore('?').endsWith(".epub", true) ||
                url.substringBefore('?').endsWith(".fb2", true)
        }
        if ((existing?.hasAudio == true && hasNewAudio) ||
            (existing?.hasText == true && hasNewText)) {
            replacementAction = action
        } else action()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Row {
                CoverThumb(e.coverUrl, Modifier.size(96.dp, 140.dp))
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(e.title, style = MaterialTheme.typography.titleLarge)
                    if (author.isNotBlank()) {
                        Text(author, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (e.series.isNotBlank()) {
                        Text(
                            e.series + if (e.seriesIndex > 0f) " · книга ${SeriesGuess.format(e.seriesIndex)}" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (e.genres.isNotEmpty()) {
                        Text(
                            e.genres.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            if (existing != null) {
                OutlinedButton(onClick = { onOpenBook(existing.id) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Уже в библиотеке: ${BookStatus.label(existing.status)}")
                }
            } else {
                Button(
                    enabled = !adding,
                    onClick = {
                        adding = true
                        addError = null
                        repo.appScope.launch {
                            try {
                                val cover = e.coverUrl?.let { download(it) }
                                val id = repo.createManual(
                                    BookInfo(
                                        title = e.title, author = author, annotation = e.summary,
                                        cover = cover, series = e.series, seriesIndex = e.seriesIndex,
                                    ),
                                    BookStatus.WANT,
                                )
                                completeImport(id)
                            } catch (ex: kotlinx.coroutines.CancellationException) {
                                throw ex
                            } catch (ex: Exception) {
                                addError = ErrorText.ru(ex, "Не удалось добавить книгу")
                            } finally {
                                adding = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (adding) "Добавляю…" else "Хочу прочитать") }
                addError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }

            // Флибуста: только фактически объявленные каталогом ссылки на файлы.
            val availableFiles = e.downloads.distinctBy { it.second }
            val textFile = availableFiles.firstOrNull {
                val mime = it.first.lowercase()
                val url = it.second.substringBefore('?').lowercase()
                mime.contains("fb2") || mime.contains("epub") || mime.startsWith("text/") ||
                    mime.contains("wordprocessingml") || url.endsWith(".fb2") ||
                    url.endsWith(".epub") || url.endsWith(".txt") || url.endsWith(".fb2.zip")
            }
            val audioFile = availableFiles.firstOrNull {
                val mime = it.first.lowercase()
                val url = it.second.substringBefore('?').lowercase()
                mime.startsWith("audio/") || url.endsWith(".mp3.zip") || url.endsWith(".m4b.zip") ||
                    url.endsWith(".mp3") ||
                    url.endsWith(".m4b") || url.endsWith(".m4a") ||
                    url.endsWith(".ogg") || url.endsWith(".opus") ||
                    url.endsWith(".flac")
            }
            val alternative = availableFiles.firstOrNull()
            if (availableFiles.isEmpty()) {
                Text(
                    "Каталог не предоставляет прямых файлов для этой записи.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            val audioTracks = availableFiles.filter { (mime, url) ->
                mime.startsWith("audio/") &&
                    !url.substringBefore('?').lowercase().endsWith(".zip")
            }.distinctBy { it.second }
            var dl by remember(e.id, e.title) { mutableStateOf<String?>(null) }
            fun downloadFiles(files: List<Pair<String, String>>) {
                if (dl != null || files.isEmpty()) return
                dl = "Скачиваю…"
                repo.appScope.launch {
                    val outcome = runCatching {
                        var bookId: Long? = existing?.id
                        for ((index, file) in files.withIndex()) {
                            dl = "Скачиваю ${index + 1} из ${files.size}…"
                            val downloaded = com.shoosman.bookapp.data.Downloader.download(
                                App.instance, file.second, mime = file.first,
                            )
                            val result = repo.importDownloaded(
                                downloaded.file, downloaded.name, downloaded.mime, bookId,
                            ) {}
                            bookId = result.bookId
                        }
                        bookId?.let { completeImport(it, useCatalogTitle = existing == null && files.none { file -> file == textFile }) }
                    }
                    dl = outcome.fold({ "Добавлено в библиотеку" }, { ErrorText.ru(it, "Не удалось скачать") })
                }
            }
            fun downloadAllAudioTracks(files: List<Pair<String, String>>) {
                if (dl != null || files.size < 2) return
                dl = "Скачиваю главы…"
                repo.appScope.launch {
                    val outcome = runCatching {
                        val local = files.mapIndexed { index, file ->
                            dl = "Скачиваю главу ${index + 1} из ${files.size}…"
                            com.shoosman.bookapp.data.Downloader.download(
                                App.instance, file.second, mime = file.first,
                            )
                        }
                        val uris = local.map { Uri.fromFile(it.file) }
                        val id = if (existing != null) {
                            repo.attachAudio(existing.id, uris)
                            existing.id
                        } else {
                            repo.createFromAudio(uris).bookId
                        }
                        completeImport(id, useCatalogTitle = existing == null)
                    }
                    dl = outcome.fold({ "Аудиокнига добавлена" }, { ErrorText.ru(it, "Не удалось скачать главы") })
                }
            }
            if (audioTracks.size > 1) {
                Button(
                    enabled = dl == null,
                    onClick = { askBeforeReplacing(audioTracks) { downloadAllAudioTracks(audioTracks) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text(dl ?: "Скачать все ${audioTracks.size} глав") }
            }
            if (textFile != null && audioFile != null) {
                Button(
                    enabled = dl == null,
                    onClick = {
                        val files = listOf(textFile, audioFile)
                        askBeforeReplacing(files) { downloadFiles(files) }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text(dl ?: "Скачать текст и аудио") }
            }
            if (textFile != null) {
                OutlinedButton(
                    enabled = dl == null,
                    onClick = { askBeforeReplacing(listOf(textFile)) { downloadFiles(listOf(textFile)) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text("Скачать текст") }
            }
            if (audioFile != null && audioTracks.size <= 1) {
                OutlinedButton(
                    enabled = dl == null,
                    onClick = { askBeforeReplacing(listOf(audioFile)) { downloadFiles(listOf(audioFile)) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text("Скачать аудио") }
            }
            if (textFile == null && audioFile == null && alternative != null) {
                OutlinedButton(
                    enabled = dl == null,
                    onClick = { askBeforeReplacing(listOf(alternative)) { downloadFiles(listOf(alternative)) } },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                ) { Text("Скачать доступный файл") }
            }
            if (dl != null) {
                Text(dl!!, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            if (e.summary.isNotBlank()) {
                Text("Аннотация", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                Text(e.summary, style = MaterialTheme.typography.bodyMedium)
            }
            if (e.related.isNotEmpty()) {
                Text("Ещё", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                e.related.forEach { (label, url) ->
                    TextButton(onClick = { onRelated(url) }) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
    if (replacementAction != null) {
        AlertDialog(
            onDismissRequest = { replacementAction = null },
            title = { Text("Заменить скачанные файлы?") },
            text = { Text("У этой книги уже есть файлы. Новая загрузка заменит соответствующие текст или аудиодорожки. Продолжить?") },
            confirmButton = {
                TextButton(onClick = {
                    val action = replacementAction
                    replacementAction = null
                    action?.invoke()
                }) { Text("Заменить") }
            },
            dismissButton = {
                TextButton(onClick = { replacementAction = null }) { Text("Отмена") }
            },
        )
    }
}

private fun download(url: String): ByteArray? = runCatching {
    Opds.client.newCall(Request.Builder().url(url).header("User-Agent", "Chtets/1.0").build()).execute().use { r ->
        if (r.isSuccessful) r.body?.bytes()?.takeIf { it.size > 1000 } else null
    }
}.getOrNull()
