package com.shoosman.bookapp.ui.reader

import com.shoosman.bookapp.ErrorText
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import android.view.WindowManager
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.LocationSearching
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shoosman.bookapp.App
import com.shoosman.bookapp.CrashLog
import com.shoosman.bookapp.data.AnchorEntity
import com.shoosman.bookapp.data.AppSettings
import com.shoosman.bookapp.data.BookEntity
import com.shoosman.bookapp.data.BookmarkEntity
import com.shoosman.bookapp.data.ReadingMode
import com.shoosman.bookapp.player.ListenHandoff
import com.shoosman.bookapp.data.TrackEntity
import com.shoosman.bookapp.sync.SyncMapper
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.ui.common.fmtTime
import com.shoosman.bookapp.ui.settings.TextSettingsPanel
import com.shoosman.bookapp.ui.theme.isDarkTheme
import com.shoosman.bookapp.ui.theme.schemeFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun ReaderScreen(
    bookId: Long,
    startPos: Int,
    settings: AppSettings,
    onBack: () -> Unit,
    /** Переключиться на аудио с этой позиции (мс от начала книги). */
    onOpenPlayer: (Long) -> Unit,
) {
    val repo = App.instance.repo
    val readerCtx = LocalContext.current
    val book by repo.dao.observe(bookId).collectAsStateWithLifecycle(initialValue = null)
    val tracks by repo.dao.observeTracks(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val anchors by repo.dao.observeAnchors(bookId).collectAsStateWithLifecycle(initialValue = emptyList())
    val bookmarks by repo.dao.observeBookmarks(bookId).collectAsStateWithLifecycle(initialValue = emptyList())

    var content by remember { mutableStateOf<BookContent?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }

    // Переключились на текст — останавливаем аудио этой книги. Только при входе,
    // а не при повороте экрана, чтобы не прерывать чтение под аудио.
    var pausedOnOpen by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(bookId) {
        if (!pausedOnOpen) {
            pausedOnOpen = true
            val player = App.instance.player
            if (player.ui.value.bookId == bookId && player.ui.value.isPlaying) {
                CrashLog.note("Читалка: открыт текст — аудио на паузу")
                player.pause()
            }
        }
    }

    LaunchedEffect(bookId) {
        // Обычное открытие из библиотеки/главной — не продолжение перехода из аудиоплеера.
        if (startPos < 0) ListenHandoff.clear()
        val b = repo.book(bookId) ?: return@LaunchedEffect
        CrashLog.note("Читалка: открыта книга $bookId (${b.textFormat})")
        try {
            content = repo.content(b) ?: run { loadError = "У этой книги нет текста"; null }
        } catch (e: Exception) {
            loadError = "Не удалось открыть текст. " + ErrorText.ru(e)
        }
        if (content != null) ReadingMode.set(readerCtx, bookId, ReadingMode.TEXT)
        repo.markOpened(bookId)
    }

    val c = content
    val b = book
    // Независимая цветовая схема для текста, без смены темы всего приложения.
    val readerTheme = settings.readerTheme.takeIf { it == "light" || it == "dark" } ?: settings.theme
    val readerColors = schemeFor(readerTheme, settings.accent)
    val activity = remember(readerCtx) { readerCtx.findActivity() }
    // enableEdgeToEdge() управляет значками системной строки по общей теме.
    // У текстовой читалки своя тема: переключаем цвет значков отдельно,
    // сохраняя исходный режим после закрытия читалки.
    val darkReader = isDarkTheme(readerTheme, isSystemInDarkTheme())
    DisposableEffect(activity, darkReader) {
        val window = activity?.window
        if (window == null) {
            onDispose { }
        } else {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            val previousLightIcons = controller.isAppearanceLightStatusBars
            controller.isAppearanceLightStatusBars = !darkReader
            onDispose {
                controller.isAppearanceLightStatusBars = previousLightIcons
            }
        }
    }
    MaterialTheme(colorScheme = readerColors) {
        CompositionLocalProvider(LocalContentColor provides readerColors.onBackground) {
            if (c == null || b == null) {
                Box(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.Center,
                ) {
                    val err = loadError
                    if (err != null) Text(err, modifier = Modifier.padding(32.dp)) else CircularProgressIndicator()
                }
            } else {
                ReaderContent(b, c, tracks, anchors, bookmarks, startPos, settings, onBack, onOpenPlayer)
            }
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderContent(
    book: BookEntity,
    c: BookContent,
    tracks: List<TrackEntity>,
    anchors: List<AnchorEntity>,
    bookmarks: List<BookmarkEntity>,
    startPos: Int,
    settings: AppSettings,
    onBack: () -> Unit,
    /** Переключиться на аудио с этой позиции (мс от начала книги). */
    onOpenPlayer: (Long) -> Unit,
) {
    val app = App.instance
    val repo = app.repo
    val player = app.player
    val bookId = book.id
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val ctx = LocalContext.current
    val ps by player.ui.collectAsStateWithLifecycle()

    var marks by remember { mutableStateOf<List<Long>>(emptyList()) }
    LaunchedEffect(tracks) { marks = repo.embeddedMarks(book, tracks).map { it.startMs } }
    val mapper = remember(c, tracks, anchors, marks) {
        if (tracks.isNotEmpty()) SyncMapper.build(c, tracks, anchors, marks) else null
    }
    val hasAudio = tracks.isNotEmpty()
    val audioActive = ps.bookId == bookId

    var showUi by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var readerMenu by remember { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResults by remember(c) { mutableStateOf<List<ReaderSearchResult>>(emptyList()) }
    var searchBusy by remember { mutableStateOf(false) }
    var searchIndex by remember { mutableIntStateOf(-1) }
    var searchActive by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ReaderTextHit?>(null) }
    var follow by rememberSaveable { mutableStateOf(true) }

    // Текущее место чтения — общее для обоих режимов.
    var curChar by rememberSaveable { mutableIntStateOf(if (startPos >= 0) startPos else book.readPos) }
    val jumps = remember { MutableSharedFlow<Int>(extraBufferCapacity = 4) }
    fun jumpTo(char: Int) {
        // Это явный переход, в отличие от автоматической переразметки страницы.
        ListenHandoff.invalidate(bookId)
        follow = false
        jumps.tryEmit(char.coerceIn(0, c.totalChars))
    }

    LaunchedEffect(c, searchQuery) {
        val q = searchQuery.trim()
        searchResults = emptyList()
        searchBusy = q.length >= 2
        if (q.length < 2) return@LaunchedEffect
        delay(220)
        try {
            searchResults = withContext(Dispatchers.Default) { ReaderSearch.find(c, q) }
        } finally {
            searchBusy = false
        }
    }

    fun goToSearch(index: Int) {
        if (searchResults.isEmpty()) return
        val safeIndex = ((index % searchResults.size) + searchResults.size) % searchResults.size
        searchIndex = safeIndex
        searchActive = true
        sheet = null
        showUi = false
        jumpTo(searchResults[safeIndex].charPos)
    }
    val searchTarget = if (searchActive) searchResults.getOrNull(searchIndex) else null

    LaunchedEffect(Unit) {
        snapshotFlow { curChar }.collectLatest {
            delay(600)
            repo.saveReadPos(bookId, it)
        }
    }

    val curPara = c.paragraphAt(curChar)
    val curChapter = c.chapterAt(curChar)
    val chapterTitle = c.chapters.getOrNull(curChapter)?.title.orEmpty()
    val readerDark = when (settings.readerTheme) {
        "dark" -> true
        "light" -> false
        else -> isDarkTheme(settings.theme, isSystemInDarkTheme())
    }
    fun toggleReaderTheme() {
        scope.launch { app.settings.update { it.copy(readerTheme = if (readerDark) "light" else "dark") } }
    }

    // Где сейчас звучит аудио.
    // Текст и аудио — разные режимы: в читалке аудио не играет и не подсвечивается.
    val audioChar = -1
    val audioPara = -1

    // Экран не гаснет, пока открыта книга.
    val view = LocalView.current
    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    // Яркость: своя для читалки, меняется вертикальным свайпом в режиме книги.
    val activity = remember(ctx) { ctx.findActivity() }
    var brightness by remember { mutableFloatStateOf(settings.brightness) }
    var brightnessHint by remember { mutableStateOf(false) }
    var brightnessHintVersion by remember { mutableIntStateOf(0) }
    LaunchedEffect(settings.brightness) { brightness = settings.brightness }
    LaunchedEffect(brightness) {
        activity?.window?.let { w ->
            w.attributes = w.attributes.apply {
                screenBrightness = if (brightness < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            activity?.window?.let { w ->
                w.attributes = w.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
            }
        }
    }
    // Сбрасываем таймер при КАЖДОМ движении, а не только первом показе.
    // Защита от зависшей подсказки при прерывании жеста и повторных свайпах.
    LaunchedEffect(brightnessHintVersion) {
        if (brightnessHint) {
            delay(850)
            brightnessHint = false
        }
    }
    fun systemBrightness(): Float = runCatching {
        Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    }.getOrDefault(0.5f).coerceIn(0.02f, 1f)

    fun listenFromChar(char: Int) {
        val m = mapper ?: return
        // Используем именно выбранную строку, а не начало её абзаца.
        ListenHandoff.clear()
        val ms = m.msAt(char)
        CrashLog.note("Читалка: переход к аудио с символа $char (${fmtTime(ms)})")
        repo.appScope.launch { repo.saveReadPos(bookId, char) }
        onOpenPlayer(ms)
    }

    fun listenFrom(i: Int) = listenFromChar(c.paragraphs[i].start)

    /** Кнопка «слушать»: без ручного листания возвращаемся на исходную миллисекунду. */
    fun backToAudio() {
        val exact = ListenHandoff.consumeResumeMs(bookId)
        if (exact != null) {
            CrashLog.note("Читалка: точный возврат в аудио (${fmtTime(exact)}, без пересчёта по тексту)")
            repo.appScope.launch { repo.saveReadPos(bookId, curChar) }
            onOpenPlayer(exact)
        } else {
            CrashLog.note("Читалка: место в тексте изменено, используем приближённую синхронизацию")
            listenFrom(curPara)
        }
    }

    fun syncHere(char: Int) {
        if (!audioActive) {
            scope.launch { snackbar.showSnackbar("Сначала послушайте аудио, остановите его и вернитесь к тексту") }
            return
        }
        val ms = ps.globalMs
        CrashLog.note("Читалка: точная привязка символа $char к ${fmtTime(ms)}")
        scope.launch {
            repo.addAnchor(bookId, ms, char)
            player.refreshChapters(bookId)
            snackbar.showSnackbar("Готово: ${fmtTime(ms)} в аудио = выбранная строка")
        }
    }

    fun addBookmark(i: Int, char: Int = c.paragraphs[i].start) {
        val p = c.paragraphs.getOrNull(i) ?: return
        val offset = (char - p.start).coerceIn(0, p.text.length)
        val snippet = p.text.drop(offset).trimStart().ifBlank { p.text }
        val ms = mapper?.msAt(char) ?: -1L
        scope.launch {
            repo.addBookmark(bookId, char, ms, snippet)
            snackbar.showSnackbar("Закладка добавлена")
        }
    }

    fun userMoved() {
        ListenHandoff.invalidate(bookId)
        if (audioActive && ps.isPlaying) follow = false
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        key(settings.pageMode) {
            if (settings.pageMode) {
                PagedBody(
                    c = c,
                    settings = settings,
                    initialChar = curChar,
                    jumps = jumps,
                    audioChar = audioChar,
                    audioPara = audioPara,
                    follow = follow,
                    isPlaying = audioActive && ps.isPlaying,
                    chapterTitle = chapterTitle,
                    searchTarget = searchTarget,
                    searchNavigationVisible = searchActive,
                    onCharChange = { curChar = it },
                    onTapCenter = { showUi = !showUi },
                    onLongPress = { selected = it },
                    onUserTurn = { userMoved() },
                    onBrightnessDelta = { d ->
                        val base = if (brightness < 0) systemBrightness() else brightness
                        brightness = (base + d * 1.3f).coerceIn(0.02f, 1f)
                        brightnessHint = true
                        brightnessHintVersion++
                    },
                    onBrightnessEnd = {
                        brightnessHintVersion++
                        val v = brightness
                        scope.launch { app.settings.update { it.copy(brightness = v) } }
                    },
                )
            } else {
                ScrollBody(
                    c = c,
                    settings = settings,
                    initialChar = curChar,
                    jumps = jumps,
                    audioPara = audioPara,
                    follow = follow,
                    isPlaying = audioActive && ps.isPlaying,
                    searchTarget = searchTarget,
                    onCharChange = { curChar = it },
                    onTap = { showUi = !showUi },
                    onLongPress = { selected = it },
                    onUserScroll = { userMoved() },
                )
            }
        }

        // Подсказка яркости
        AnimatedVisibility(
            visible = brightnessHint,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center),
        ) {
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 6.dp) {
                Row(Modifier.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WbSunny, null)
                    Spacer(Modifier.width(10.dp))
                    Text("${(brightness.coerceAtLeast(0f) * 100).roundToInt()}%", style = MaterialTheme.typography.titleMedium)
                }
            }
        }

        // Верхняя панель
        AnimatedVisibility(
            visible = showUi,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Surface(tonalElevation = 3.dp, shadowElevation = 4.dp) {
                Row(
                    Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                    Column(Modifier.weight(1f)) {
                        Text(book.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            chapterTitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(onClick = ::toggleReaderTheme) {
                        Icon(if (readerDark) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            if (readerDark) "Светлая тема" else "Тёмная тема")
                    }
                    IconButton(onClick = { addBookmark(curPara) }) {
                        Icon(Icons.Filled.BookmarkAdd, "Добавить закладку")
                    }
                    // Поиск, оглавление и оформление сгруппированы, чтобы
                    // верхняя панель не разрасталась дополнительными кнопками.
                    Box {
                        IconButton(onClick = { readerMenu = true }) {
                            Icon(Icons.Filled.MoreVert, "Меню читалки")
                        }
                        DropdownMenu(
                            expanded = readerMenu,
                            onDismissRequest = { readerMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Поиск по тексту") },
                                leadingIcon = { Icon(Icons.Filled.Search, null) },
                                onClick = { readerMenu = false; sheet = "search" },
                            )
                            DropdownMenuItem(
                                text = { Text("Оглавление") },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.List, null) },
                                onClick = { readerMenu = false; sheet = "toc" },
                            )
                            DropdownMenuItem(
                                text = { Text("Закладки") },
                                leadingIcon = { Icon(Icons.Filled.Bookmarks, null) },
                                onClick = { readerMenu = false; sheet = "bookmarks" },
                            )
                            DropdownMenuItem(
                                text = { Text("Оформление") },
                                leadingIcon = { Icon(Icons.Filled.FormatSize, null) },
                                onClick = { readerMenu = false; sheet = "text" },
                            )
                        }
                    }
                }
            }
        }

        // Нижняя панель
        AnimatedVisibility(
            visible = showUi,
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(tonalElevation = 3.dp, shadowElevation = 4.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    var sliderValue by remember { mutableStateOf<Float?>(null) }
                    val progress = curChar.toFloat() / c.totalChars.coerceAtLeast(1)
                    val shown = sliderValue ?: progress
                    Row {
                        Text("${(shown * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.weight(1f))
                        Text(
                            "Глава ${curChapter + 1} из ${c.chapters.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Slider(
                        value = shown.coerceIn(0f, 1f),
                        onValueChange = { sliderValue = it },
                        onValueChangeFinished = {
                            val target = ((sliderValue ?: progress) * c.totalChars).roundToInt()
                            sliderValue = null
                            jumpTo(target)
                        },
                    )
                    if (hasAudio) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            ReadListenSwitch(enabled = mapper != null) { backToAudio() }
                        }
                    }
                }
            }
        }

        if (searchActive && sheet != "search") {
            Surface(
                shape = MaterialTheme.shapes.large,
                tonalElevation = 4.dp,
                shadowElevation = 4.dp,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .navigationBarsPadding().padding(bottom = if (showUi) 156.dp else 12.dp),
            ) {
                Row(
                    Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { sheet = "search" }) {
                        Icon(Icons.Filled.Search, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("${searchIndex + 1} / ${searchResults.size}")
                    }
                    IconButton(
                        onClick = { goToSearch(searchIndex - 1) },
                        enabled = searchResults.isNotEmpty(),
                    ) { Icon(Icons.Filled.ChevronLeft, "Предыдущее совпадение") }
                    IconButton(
                        onClick = { goToSearch(searchIndex + 1) },
                        enabled = searchResults.isNotEmpty(),
                    ) { Icon(Icons.Filled.ChevronRight, "Следующее совпадение") }
                    IconButton(onClick = { searchActive = false; searchIndex = -1 }) {
                        Icon(Icons.Filled.Close, "Закрыть поиск")
                    }
                }
            }
        }

        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = if (showUi) 160.dp else 16.dp),
        )
    }

    // ---------- Действия с абзацем ----------
    selected?.let { hit ->
        val i = hit.paragraph
        val p = c.paragraphs[i]
        val lineStart = (hit.charPos - p.start).coerceIn(0, p.text.length)
        val preview = p.text.drop(lineStart).trimStart().ifBlank { p.text }
        ModalBottomSheet(onDismissRequest = { selected = null }) {
            Text(
                preview,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )
            if (hasAudio) {
                ListItem(
                    headlineContent = { Text("Слушать с этого места") },
                    leadingContent = { Icon(Icons.Filled.Headphones, null) },
                    modifier = Modifier.clickable { selected = null; listenFromChar(hit.charPos) },
                )
                ListItem(
                    headlineContent = { Text("Аудио остановилось здесь") },
                    supportingContent = { Text("Привязать место остановки аудио к началу выбранной строки") },
                    leadingContent = { Icon(Icons.Filled.Link, null) },
                    modifier = Modifier.clickable { selected = null; syncHere(hit.charPos) },
                )
            }
            ListItem(
                headlineContent = { Text("Добавить закладку") },
                leadingContent = { Icon(Icons.Filled.BookmarkAdd, null) },
                modifier = Modifier.clickable { selected = null; addBookmark(i, hit.charPos) },
            )
            ListItem(
                headlineContent = { Text("Копировать текст") },
                leadingContent = { Icon(Icons.Filled.ContentCopy, null) },
                modifier = Modifier.clickable {
                    clipboard.setText(AnnotatedString(p.text))
                    selected = null
                },
            )
            Spacer(Modifier.height(24.dp))
        }
    }

    // ---------- Нижние листы ----------
    when (sheet) {
        "search" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp),
            ) {
                Text("Поиск по книге", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { value ->
                        searchQuery = value
                        searchResults = emptyList()
                        searchIndex = -1
                        searchActive = false
                    },
                    label = { Text("Слово или фраза") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) IconButton(onClick = {
                            searchQuery = ""
                            searchResults = emptyList()
                            searchIndex = -1
                            searchActive = false
                        }) { Icon(Icons.Filled.Close, "Очистить запрос") }
                    },
                )
                Spacer(Modifier.height(12.dp))
                when {
                    searchBusy -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text("Ищу в тексте…")
                        }
                    }
                    searchQuery.trim().length < 2 -> Text(
                        "Введите не менее двух символов.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    searchResults.isEmpty() -> Text("Совпадений нет.")
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (searchResults.size == 500) "Первые 500 совпадений"
                                else "Найдено: ${searchResults.size}",
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { goToSearch(if (searchIndex < 0) 0 else searchIndex + 1) }) {
                                Text("Следующее")
                                Icon(Icons.Filled.ChevronRight, null)
                            }
                        }
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 440.dp),
                        ) {
                            itemsIndexed(searchResults) { index, result ->
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable { goToSearch(index) }
                                        .padding(vertical = 10.dp, horizontal = 4.dp),
                                ) {
                                    Text(
                                        result.excerpt,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (result.chapter.isNotBlank()) {
                                        Text(
                                            result.chapter,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                androidx.compose.material3.HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }
        "toc" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Text("Оглавление", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            val tocState = rememberLazyListState(initialFirstVisibleItemIndex = (curChapter - 3).coerceAtLeast(0))
            LazyColumn(state = tocState) {
                itemsIndexed(c.chapters) { i, ch ->
                    val isCurrent = i == curChapter
                    Text(
                        ch.title,
                        color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                sheet = null
                                jumpTo(ch.start)
                            }
                            .padding(start = (24 + ch.depth * 16).dp, end = 24.dp, top = 12.dp, bottom = 12.dp),
                    )
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }

        "bookmarks" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Text("Закладки", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            val list = bookmarks.filter { it.charPos >= 0 }
            if (list.isEmpty()) {
                Text(
                    "Закладок пока нет. Нажмите на значок закладки сверху или удерживайте палец на абзаце.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
            LazyColumn {
                itemsIndexed(list) { _, bm ->
                    ListItem(
                        headlineContent = { Text(bm.snippet, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { Icon(Icons.Filled.Bookmark, null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable {
                            sheet = null
                            jumpTo(bm.charPos)
                        },
                    )
                }
                item { Spacer(Modifier.height(24.dp)) }
            }
        }

        "text" -> ModalBottomSheet(onDismissRequest = { sheet = null }) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                Text("Тема читалки", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("follow" to "Как в приложении", "light" to "Светлая", "dark" to "Тёмная").forEach { (key, label) ->
                        FilterChip(
                            selected = settings.readerTheme == key,
                            onClick = { scope.launch { app.settings.update { it.copy(readerTheme = key) } } },
                            label = { Text(label) },
                        )
                    }
                }
                TextSettingsPanel(settings, showTheme = false)
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

/** Переключатель «читать | слушать»: текущий режим — текст, нажатие на 🎧 открывает аудио. */
@Composable
private fun ReadListenSwitch(enabled: Boolean, onListen: () -> Unit) {
    Surface(
        shape = androidx.compose.foundation.shape.CircleShape,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                shape = androidx.compose.foundation.shape.CircleShape,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.size(52.dp, 38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        androidx.compose.material.icons.Icons.AutoMirrored.Filled.Notes, "Читать",
                        Modifier.size(22.dp), tint = MaterialTheme.colorScheme.background,
                    )
                }
            }
            Spacer(Modifier.width(4.dp))
            Box(
                Modifier
                    .size(52.dp, 38.dp)
                    .clickable(enabled = enabled, onClick = onListen),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Headphones, "Слушать с этого места", Modifier.size(22.dp),
                    tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                )
            }
        }
    }
}
