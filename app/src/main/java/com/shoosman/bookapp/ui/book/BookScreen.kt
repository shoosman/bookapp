package com.shoosman.bookapp.ui.book

import com.shoosman.bookapp.ErrorText
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.shoosman.bookapp.data.SeriesIndex
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoosman.bookapp.App
import com.shoosman.bookapp.data.AppSettings
import com.shoosman.bookapp.data.BookEntity
import com.shoosman.bookapp.data.BookStatus
import com.shoosman.bookapp.data.SeriesGuess
import com.shoosman.bookapp.data.genreList
import com.shoosman.bookapp.data.audioProgress
import com.shoosman.bookapp.data.hasAudio
import com.shoosman.bookapp.data.hasText
import com.shoosman.bookapp.data.textProgress
import com.shoosman.bookapp.CrashLog
import com.shoosman.bookapp.ui.common.Cover
import com.shoosman.bookapp.data.ImportProgress
import com.shoosman.bookapp.data.OnProgress
import com.shoosman.bookapp.ui.common.ErrorDialog
import com.shoosman.bookapp.ui.common.NoticeDialog
import com.shoosman.bookapp.ui.common.ProgressDialog
import com.shoosman.bookapp.ui.common.MiniPlayer
import com.shoosman.bookapp.ui.common.SectionTitle
import com.shoosman.bookapp.ui.common.fmtDuration
import com.shoosman.bookapp.ui.common.fmtTime
import com.shoosman.bookapp.ui.common.plural
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookScreen(
    bookId: Long,
    settings: AppSettings,
    onBack: () -> Unit,
    /** Открыть читалку; -1 — с сохранённого места. */
    onRead: (Int) -> Unit,
    /** Открыть плеер; -1 — с сохранённого места. */
    onListen: (Long) -> Unit,
    /** Открыть другую книгу (например, том того же цикла). */
    onOpenOther: (Long) -> Unit = {},
) {
    val app = App.instance
    val repo = app.repo
    val book by repo.dao.observe(bookId).collectAsStateWithLifecycle(initialValue = null)
    val tracks by repo.dao.observeTracks(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val bookmarks by repo.dao.observeBookmarks(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val anchors by repo.dao.observeAnchors(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var annotationExpanded by remember { mutableStateOf(false) }
    var editingNotes by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<String?>(null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    var progress by remember { mutableStateOf<ImportProgress?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }

    /** Долгая операция с файлами: показывает ход, предупреждение и ошибку. */
    fun runTask(audioChanges: Boolean, block: suspend (OnProgress) -> String?) {
        busy = true
        progress = ImportProgress("Подождите…", null)
        if (audioChanges) app.player.forget(bookId)
        repo.appScope.launch {
            val r = runCatching { block { progress = it } }
            withContext(Dispatchers.Main) {
                busy = false
                progress = null
                r.onSuccess { notice = it }
                r.onFailure {
                    CrashLog.note("Ошибка: ${it.javaClass.simpleName}")
                    error = ErrorText.ru(it, "Ошибка") to CrashLog.describe(it, "Ошибка на странице книги")
                }
            }
        }
    }

    // Любые файлы — текст заменит текст книги, аудио — аудио; архивы разбираются сами
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) runTask(true) { p ->
            repo.importFiles(uris, bookId, p).notice.also { app.enricher.schedule(bookId) }
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runTask(true) { p ->
            repo.attachAudioTree(bookId, uri, p).also { app.enricher.schedule(bookId) }
        }
    }

    val b = book
    val library by remember(repo) { repo.dao.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val index = remember(library) { repo.seriesIndex(library) }
    var showSeries by remember(bookId) { mutableStateOf(false) }
    var editCycle by remember(bookId) { mutableStateOf(false) }
    if (b != null && showSeries) SeriesSheet(index.display(b), index,
        onDismiss = { showSeries = false },
        onEdit = { showSeries = false; editCycle = true },
        onOpen = { id -> showSeries = false; if (id != b.id) onOpenOther(id) })
    val lookups by app.enricher.looking.collectAsStateWithLifecycle()
    var confetti by remember { mutableStateOf(0) }
    com.shoosman.bookapp.ui.common.Confetti(confetti)
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                },
                actions = {
                    IconButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, "Изменить") }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Удалить") }
                },
            )
        },
        bottomBar = { MiniPlayer(onOpen = { onListen(-1L) }, skipBackSec = settings.skipBackSec) },
    ) { padding ->
        if (b == null) return@Scaffold
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 40.dp),
        ) {
            item {
                val shown = index.display(b)
                Header(shown) {
                    if (shown.series.isBlank()) editCycle = true else showSeries = true
                }
            }
            item { Column {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
                if (!b.hasText && !b.hasAudio) {
                    Text(
                        "Файлы можно добавить в разделе «Файлы книги».",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    )
                }
                Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (b.hasText) {
                        Button(onClick = { onRead(-1) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                            Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (b.readPos > 0) "Читать · ${(b.textProgress * 100).toInt()}%" else "Читать")
                        }
                    }
                    if (b.hasAudio) {
                        val listenLabel = if (b.audioGlobalMs > 0) "Слушать · ${(b.audioProgress * 100).toInt()}%" else "Слушать"
                        if (b.hasText) {
                            FilledTonalButton(onClick = { onListen(-1L) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.Headphones, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(listenLabel)
                            }
                        } else {
                            Button(onClick = { onListen(-1L) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                                Icon(Icons.Filled.Headphones, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(listenLabel)
                            }
                        }
                    }
                }
            } }

            item {
                var menu by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box {
                        OutlinedButton(onClick = { menu = true }, shape = RoundedCornerShape(12.dp)) {
                            Text(BookStatus.label(b.status))
                            Icon(Icons.Filled.ArrowDropDown, "Сменить полку")
                        }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            BookStatus.ordered.forEach { status ->
                                DropdownMenuItem(text = { Text(BookStatus.label(status)) }, onClick = {
                                    menu = false
                                    if (status == BookStatus.FINISHED && b.status != status && settings.confetti) confetti++
                                    scope.launch { repo.setStatus(bookId, status) }
                                })
                            }
                        }
                    }
                    if (b.genreList.isNotEmpty()) Text(b.genreList.joinToString(" · "), fontSize = 13.sp,
                        textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp))
                }
            }

            if (b.coverPath == null || b.annotation.isBlank() || b.genres.isBlank() || b.author.isBlank() || b.series.isBlank() || b.seriesIndex <= 0f) {
                item {
                    val looking = bookId in lookups
                    var feedback by remember(bookId) { mutableStateOf<String?>(null) }
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        TextButton(
                            enabled = !looking,
                            onClick = {
                                feedback = null
                                scope.launch {
                                    try {
                                        val updated = app.enricher.enrichOne(bookId)
                                        feedback = when {
                                            updated -> null
                                            b.coverPath == null -> app.enricher.coverStatus(b.uid)?.message
                                            else -> "Не нашлось новых данных. Попробуйте позже или уточните название и автора."
                                        }
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        feedback = ErrorText.ru(e, "Не удалось получить данные книги")
                                    }
                                }
                            },
                        ) { Text(if (looking) "ЛитРес и Author.Today…" else "Дополнить данные книги") }
                        feedback?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }

            // Аннотация после основных действий с книгой.
            if (b.annotation.isNotBlank()) {
                item {
                    HorizontalDivider(Modifier.padding(top = 14.dp))
                    Text("О книге", Modifier.padding(top = 14.dp), fontWeight = FontWeight.SemiBold)
                    Column(Modifier.padding(top = 8.dp).clickable { annotationExpanded = !annotationExpanded }) {
                        Text(
                            b.annotation,
                            fontSize = 15.sp, lineHeight = 23.sp,
                            maxLines = if (annotationExpanded) Int.MAX_VALUE else 6,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!annotationExpanded && b.annotation.length > 300) {
                            Text("Читать полностью", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }

            item { Column {
                SectionTitle("Моя оценка")
                Row(Modifier.padding(start = 0.dp)) {
                    for (i in 1..5) {
                        IconButton(onClick = { scope.launch { repo.setRating(bookId, if (b.rating == i) 0 else i) } }) {
                            Icon(
                                if (i <= b.rating) Icons.Filled.Star else Icons.Filled.StarBorder,
                                contentDescription = "$i",
                                tint = MaterialTheme.colorScheme.secondary,
                            )
                        }
                    }
                }

                // Даты чтения
                SectionTitle("Даты")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DateChip("Начал", b.startedAt) { picking = "start" }
                    DateChip("Закончил", b.finishedAt) { picking = "finish" }
                }

                // Заметки
                SectionTitle("Заметки")
                Text(
                    b.notes.ifBlank { "Мысли, цитаты, отзыв — нажмите, чтобы написать" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (b.notes.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { editingNotes = true }
                        .padding(vertical = 6.dp),
                )

                if (b.sourceUrl.isNotBlank()) {
                    SectionTitle("Страница книги")
                    Text(
                        b.sourceUrl.removePrefix("https://").removePrefix("http://").removePrefix("www.").take(60),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable {
                            runCatching {
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(b.sourceUrl)))
                            }
                        },
                    )
                }
            } }

            item { Column {
                SectionTitle("Файлы книги")
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Текст", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (b.hasText) "${b.textFormat} · ${b.chapterCount} ${plural(b.chapterCount, "глава", "главы", "глав")}"
                            else "Не добавлен",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(Modifier.height(12.dp))
                        Text("Аудио", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (b.hasAudio) "${tracks.size} ${plural(tracks.size, "файл", "файла", "файлов")} · ${fmtDuration(b.audioTotalMs)}"
                            else "Не добавлено",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.Button(onClick = { pickFiles.launch(arrayOf("*/*")) }) { Text("Добавить файлы") }
                            OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Папка") }
                        }
                        Text(
                            "Текст, аудио или архив — Чтец сам разберётся. Новый текст заменит старый, новое аудио — старое.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        if (tracks.any { repo.isExternal(it.uri) }) {
                            Text(
                                "Аудио лежит вне приложения: если удалить файлы, оно перестанет играть.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                            TextButton(onClick = { runTask(true) { p -> repo.moveAudioIntoApp(bookId, p) } }) {
                                Text("Перенести аудио в приложение")
                            }
                        }
                        if (tracks.isNotEmpty()) {
                            // Аудио хранится внутри приложения — отдаём наружу через «Поделиться»
                            TextButton(onClick = {
                                runCatching {
                                    val uris = ArrayList(tracks.map { t ->
                                        val u = android.net.Uri.parse(t.uri)
                                        if (u.scheme == "file") androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(u.path!!)) else u
                                    })
                                    val send = if (uris.size == 1) {
                                        android.content.Intent(android.content.Intent.ACTION_SEND).putExtra(android.content.Intent.EXTRA_STREAM, uris[0])
                                    } else {
                                        android.content.Intent(android.content.Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(android.content.Intent.EXTRA_STREAM, uris)
                                    }
                                    send.setType("audio/*").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    com.shoosman.bookapp.CrashLog.note("Книга: отправка аудио, файлов ${uris.size}")
                                    ctx.startActivity(android.content.Intent.createChooser(send, "Отправить аудио"))
                                }.onFailure { error = com.shoosman.bookapp.ErrorText.ru(it, "Не удалось отправить файл") to null }
                            }) { Text(if (tracks.size == 1) "Поделиться аудиофайлом" else "Поделиться аудиофайлами (${tracks.size})") }
                        }

                        if (b.hasText && b.hasAudio) {
                            Spacer(Modifier.height(16.dp))
                            Text("Синхронизация", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (anchors.isEmpty()) {
                                    "Автоматически по главам и длительности. Если текст и аудио расходятся, остановите аудио, перейдите к тексту, задержите палец на нужном абзаце и выберите «Аудио остановилось здесь»."
                                } else {
                                    "Ручных точек привязки: ${anchors.size}. Между ними позиция рассчитывается автоматически."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (anchors.isNotEmpty()) {
                                TextButton(onClick = { scope.launch { repo.clearAnchors(bookId) } }) { Text("Сбросить привязки") }
                            }
                        }
                    }
                }
            } }

            if (bookmarks.isNotEmpty()) {
                item { SectionTitle("Закладки") }
                items(bookmarks, key = { it.id }) { bm ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (bm.charPos >= 0 && b.hasText) onRead(bm.charPos) else if (bm.audioMs >= 0) onListen(bm.audioMs)
                            }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(bm.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                            val date = SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(bm.createdAt))
                            val audio = if (bm.audioMs >= 0) " · 🎧 ${fmtTime(bm.audioMs)}" else ""
                            Text("$date$audio", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { scope.launch { repo.deleteBookmark(bm.id) } }) {
                            Icon(Icons.Filled.Delete, "Удалить закладку", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    if (confirmDelete && b != null) {
        val hasFiles = b.hasText || b.hasAudio
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Удалить «${b.title}»?") },
            text = {
                Text(
                    if (hasFiles) {
                        "«Только файлы» — освободить место: текст и аудио удалятся, а книга останется в списке с полкой, оценкой, заметками и закладками.\n\n«Совсем» — книга исчезнет из библиотеки целиком. Отменить это нельзя."
                    } else {
                        "Книга исчезнет из библиотеки вместе с оценкой и заметками. Отменить это нельзя."
                    },
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (hasFiles) {
                        TextButton(onClick = {
                            confirmDelete = false
                            app.player.forget(bookId)
                            repo.appScope.launch { repo.deleteFiles(bookId) }
                        }) { Text("Только файлы") }
                    }
                    TextButton(onClick = {
                        confirmDelete = false
                        app.player.forget(bookId)
                        repo.appScope.launch { repo.delete(bookId) }
                        onBack()
                    }) { Text("Удалить совсем", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { confirmDelete = false }) { Text("Отмена") }
                }
            },
        )
    }

    if (editing && b != null) {
        var title by remember { mutableStateOf(b.title) }
        var author by remember { mutableStateOf(b.author) }
        var url by remember { mutableStateOf(b.sourceUrl) }
        var annotation by remember { mutableStateOf(b.annotation) }
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("О книге") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Название") })
                    OutlinedTextField(value = author, onValueChange = { author = it }, label = { Text("Автор") })
                    TextButton(onClick = { editCycle = true }) {
                        Text(index[b]?.let { "Изменить цикл «${it.name}»" } ?: "Добавить в цикл")
                    }
                    OutlinedTextField(value = url, onValueChange = { url = it }, label = { Text("Ссылка") }, singleLine = true)
                    OutlinedTextField(value = annotation, onValueChange = { annotation = it }, label = { Text("Аннотация") }, maxLines = 6)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    editing = false
                    scope.launch {
                        repo.updateInfo(
                            bookId, title, author, url, annotation,
                            b.series, b.seriesIndex,
                        )
                    }
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editing = false }) { Text("Отмена") } },
        )
    }

    if (b != null && editCycle) CycleEditor(b, index) { editCycle = false }

    if (editingNotes && b != null) {
        var text by remember { mutableStateOf(b.notes) }
        AlertDialog(
            onDismissRequest = { editingNotes = false },
            title = { Text("Заметки") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Мысли, цитаты, отзыв…") },
                    minLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    editingNotes = false
                    scope.launch { repo.setNotes(bookId, text) }
                }) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { editingNotes = false }) { Text("Отмена") } },
        )
    }

    val pickingWhat = picking
    if (pickingWhat != null && b != null) {
        val initial = if (pickingWhat == "start") b.startedAt else b.finishedAt
        val state = rememberDatePickerState(initialSelectedDateMillis = initial.takeIf { it > 0 } ?: System.currentTimeMillis())
        DatePickerDialog(
            onDismissRequest = { picking = null },
            confirmButton = {
                TextButton(onClick = {
                    val ms = state.selectedDateMillis ?: 0L
                    picking = null
                    scope.launch {
                        if (pickingWhat == "start") repo.setDates(bookId, ms, b.finishedAt) else repo.setDates(bookId, b.startedAt, ms)
                    }
                }) { Text("Готово") }
            },
            dismissButton = {
                TextButton(onClick = {
                    picking = null
                    scope.launch {
                        if (pickingWhat == "start") repo.setDates(bookId, 0, b.finishedAt) else repo.setDates(bookId, b.startedAt, 0)
                    }
                }) { Text("Убрать дату") }
            },
        ) { DatePicker(state = state) }
    }

    progress?.let { ProgressDialog(it) }
    notice?.let { NoticeDialog(it) { notice = null } }

    error?.let { (msg, details) ->
        ErrorDialog(msg, details, onDismiss = { error = null })
    }
}

@Composable
private fun Header(b: BookEntity, openCycle: () -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Cover(b.title, b.author, b.coverPath, Modifier.size(132.dp, 189.dp))
        TextButton(onClick = openCycle) {
            Text(if (b.series.isBlank()) "Добавить в цикл" else b.series +
                if (b.seriesIndex > 0) " · № ${SeriesGuess.format(b.seriesIndex)}" else "",
                textAlign = TextAlign.Center)
        }
        Text(b.title, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
            fontSize = 27.sp, lineHeight = 32.sp, textAlign = TextAlign.Center)
        if (b.author.isNotBlank()) Text(b.author, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun DateChip(label: String, date: Long, onClick: () -> Unit) {
    androidx.compose.material3.AssistChip(
        onClick = onClick,
        label = {
            Text(
                if (date > 0) "$label: ${SimpleDateFormat("d MMM yyyy", Locale("ru")).format(Date(date))}" else "$label: —",
            )
        },
    )
}

/** Тома цикла: что уже есть в библиотеке и чего не хватает (по данным Литреса). */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SeriesSheet(b: BookEntity, index: SeriesIndex, onDismiss: () -> Unit, onEdit: () -> Unit, onOpen: (Long) -> Unit) {
    val app = App.instance
    val scope = rememberCoroutineScope()
    val mine = index[b]?.rows.orEmpty()
    var versions by remember { mutableStateOf<List<BookEntity>?>(null) }
    versions?.let { EditionsDialog(it, { versions = null }, onOpen) }
    var vols by remember { mutableStateOf<List<com.shoosman.bookapp.data.Enricher.Volume>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var addedMsg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(b.id) {
        vols = runCatching { app.enricher.seriesVolumes(b.id) }.getOrNull()
        loaded = true
    }
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text(b.series, style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onEdit) { Text("Изменить цикл или номер тома") }
            Text("В библиотеке: ${mine.size}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            mine.forEach { row ->
                val m = row.book
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(m.id) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (m.seriesIndex > 0f) SeriesGuess.format(m.seriesIndex) else "·",
                        modifier = Modifier.width(32.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(m.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(BookStatus.label(m.status), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (row.copies.size > 1) TextButton(onClick = { versions = row.copies }) {
                        Text("Версии · ${row.copies.size}")
                    }
                }
            }
            SectionTitle("На Литресе")
            val v = vols
            when {
                !loaded -> Text("Ищу цикл на Литресе…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                v == null -> Text("Цикл на Литресе не найден.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> {
                    val missing = v.count { it.ownedId == null }
                    v.forEach { vol ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (vol.art.seriesOrder > 0f) SeriesGuess.format(vol.art.seriesOrder) else "·",
                                modifier = Modifier.width(32.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(vol.art.title, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                if (vol.ownedId != null) "есть" else "нет",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (vol.ownedId != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (missing > 0) {
                        androidx.compose.material3.Button(
                            enabled = !adding,
                            onClick = {
                                adding = true
                                scope.launch {
                                    val n = app.enricher.addMissingVolumes(b.id, v)
                                    addedMsg = "Добавлено в «Хочу прочитать»: $n"
                                    vols = app.enricher.seriesVolumes(b.id)
                                    adding = false
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        ) { Text(if (adding) "Добавляю…" else "Добавить недостающие ($missing) в «Хочу прочитать»") }
                    }
                    addedMsg?.let { Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp)) }
                }
            }
        }
    }
}
