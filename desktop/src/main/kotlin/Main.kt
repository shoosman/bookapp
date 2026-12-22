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
import androidx.compose.ui.window.*
import androidx.compose.ui.input.key.*
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Dimension
import java.net.URI
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

val rose = Color(0xffbb235f)
val paper = Color(0xfffaf9f7)
val night = Color(0xff1d1b20)
val ink = Color(0xff25222a)
val round = RoundedCornerShape(12.dp)
val palette @Composable get() = MaterialTheme.colorScheme

fun chooseFiles(frame: Frame, audioFiles: Boolean): List<File> {
    val dialog = FileDialog(frame, if (audioFiles) "Добавить аудио" else "Добавить книги", FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.setFilenameFilter { _, name ->
        name.substringAfterLast('.').lowercase() in if (audioFiles)
            listOf("mp3","m4a","m4b","wav","aiff","aac","flac")
        else listOf("fb2","zip","epub","txt","docx","html","htm","xhtml")
    }
    dialog.isVisible = true
    return dialog.files.toList().also { dialog.dispose() }
}

fun main() {
    System.setProperty("apple.awt.application.name", "Чтец")
    application {
        val scope = rememberCoroutineScope()
        val state = remember {
            State(scope, Library(File(System.getProperty("user.home"), "Library/Application Support/Chtets")))
        }
        fun back() {
            if (state.panel.isNotEmpty()) state.panel = ""
            else if (state.content != null) { state.flush(); state.content = null }
            else if (state.shelf == "catalog") state.shelf = ""
        }
        fun close() { state.pause(); state.flush(); exitApplication() }
        Window(onCloseRequest = { if (!state.installing) close() }, title = state.selected?.title?.let { "$it — Чтец" } ?: "Чтец",
            state = rememberWindowState(width = 1160.dp, height = 786.dp),
            onPreviewKeyEvent = { e ->
                if (e.type != KeyEventType.KeyDown || state.busy.isNotEmpty()) false
                else when {
                    e.key == Key.Escape -> { back(); true }
                    e.isMetaPressed && e.key == Key.F && state.content != null -> {
                        state.panel = "Поиск"; true
                    }
                    e.isMetaPressed && e.key == Key.D && state.content != null -> { state.mark(); true }
                    else -> false
                }
            }) {
            val frame = window
            fun add(audioFiles: Boolean, standalone: Boolean = false) {
                val files = chooseFiles(frame, audioFiles)
                if (files.isNotEmpty()) {
                    if (audioFiles) state.attach(files, standalone) else state.openFiles(files)
                }
            }
            LaunchedEffect(Unit) {
                frame.minimumSize = Dimension(950, 680)
                state.load()
                state.backgroundCheck()
                withFrameNanos { }
                MacUpdate.signalReady()
                state.tick()
            }
            val theme = if (state.dark) darkColorScheme(primary = Color(0xffff93b8),
                surface = night, background = night, onSurface = paper, onBackground = paper,
                surfaceVariant = Color(0xff2b2830), primaryContainer = Color(0xff552338), onPrimaryContainer = Color(0xffffd7e6))
            else lightColorScheme(primary = rose, surface = Color.White, background = paper,
                onSurface = ink, onBackground = ink, surfaceVariant = Color(0xfff0edef),
                primaryContainer = Color(0xffffe2ec), onPrimaryContainer = Color(0xff79103a))
            MaterialTheme(colorScheme = theme) {
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    Column {
                        Box(Modifier.weight(1f)) {
                            val c = state.content
                            if (c != null) Reader(state, c, ::back)
                            else Row(Modifier.fillMaxSize()) {
                                Sidebar(state, { add(false) }, { add(true, true) })
                                if (state.shelf == "catalog") Catalog(state)
                                else Books(state, { add(false) }, { add(true) })
                            }
                        }
                        if (state.playback.total > 0 && state.content == null) PlayerBar(state)
                    }
                    Dialogs(state, ::close)
                }
            }
        }
    }
}

@Composable
fun Symbol(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(icon, label, Modifier.size(21.dp)) }
}

@Composable
fun Sidebar(s: State, add: () -> Unit, newAudio: () -> Unit) {
    Column(Modifier.width(214.dp).fillMaxHeight().background(palette.surfaceVariant).padding(14.dp)) {
        Row(Modifier.padding(10.dp, 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.AutoStories, null, tint = palette.primary, modifier = Modifier.size(29.dp))
            Spacer(Modifier.width(10.dp))
            Text("Чтец", fontWeight = FontWeight.Bold, fontSize = 25.sp)
            Text(MacUpdate.version, Modifier.padding(start = 8.dp), color = palette.onSurfaceVariant, fontSize = 12.sp)
        }
        Button(add, Modifier.fillMaxWidth().padding(vertical = 8.dp), shape = round) {
            Icon(Icons.Default.Add, null, Modifier.size(20.dp))
            Text("Добавить книгу")
        }
        TextButton(newAudio, Modifier.fillMaxWidth()) {
            Icon(Icons.Default.Headphones, null, Modifier.size(18.dp))
            Text("Добавить аудио", Modifier.padding(start = 6.dp))
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            val active = s.books.filterNot { it.deleted }
            @Composable fun link(id: String, title: String, icon: ImageVector) {
                val selected = s.shelf == id
                Row(Modifier.fillMaxWidth().clip(round)
                    .background(if (selected) palette.surface else Color.Transparent)
                    .clickable {
                        s.shelf = id
                        s.filter = ""
                        if (id != "catalog" && id.isNotEmpty() && s.selected?.status != id)
                            s.select(active.firstOrNull { it.status == id })
                        else if (id.isEmpty() && s.selected == null) s.select(active.firstOrNull())
                    }.padding(10.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, tint = if (selected) palette.primary else palette.onSurfaceVariant, modifier = Modifier.size(18.dp))
                    Text(title, Modifier.padding(start = 9.dp).weight(1f), fontSize = 14.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    if (id != "catalog") Text((if (id == "") active.size else active.count { it.status == id }).toString(),
                        fontSize = 12.sp, color = palette.onSurfaceVariant)
                }
            }
            link("", "Все книги", Icons.Default.LibraryBooks)
            link("catalog", "flibusta.is", Icons.Default.Language)
            Text("ПОЛКИ", Modifier.padding(12.dp, 16.dp), letterSpacing = 1.4.sp, fontSize = 11.sp, color = palette.onSurfaceVariant)
            val icons = listOf(Icons.Default.MenuBook, Icons.Default.BookmarkBorder, Icons.Default.CheckCircleOutline, Icons.Default.PauseCircleOutline)
            shelves.entries.forEachIndexed { i, e -> link(e.key, e.value, icons[i]) }
        }
        TextButton(s::checkUpdates, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Icon(Icons.Default.SystemUpdateAlt, null, Modifier.size(18.dp))
            Text(s.available?.let { "Обновить до ${it.version}" } ?: "Проверить обновления",
                Modifier.padding(start = 6.dp), fontSize = 13.sp)
        }
        TextButton({ s.syncDialog = true }) {
            Icon(Icons.Default.Sync, null, Modifier.size(19.dp))
            Text("Синхронизация", Modifier.padding(start = 6.dp))
        }
        if (s.lastSync.isNotEmpty()) Text(s.lastSync, Modifier.padding(start = 12.dp), color = palette.onSurfaceVariant, fontSize = 12.sp)
        TextButton({ s.dark = !s.dark; s.prefs.putBoolean("dark", s.dark) }) {
            Icon(if (s.dark) Icons.Default.LightMode else Icons.Default.DarkMode, null, Modifier.size(18.dp))
            Text(if (s.dark) "Светлая тема" else "Тёмная тема", Modifier.padding(start = 6.dp))
        }
    }
}

@Composable
fun Dialogs(s: State, close: () -> Unit) {
    val update = s.available
    if (s.updateDialog && update != null) {
        AlertDialog(onDismissRequest = { s.updateDialog = false },
            title = { Text("Доступен Чтец ${update.version}") },
            text = { Text("Установлена версия ${MacUpdate.version}. Чтец скачает обновление (${update.size / 1_000_000} МБ), сохранит место чтения и перезапустится.") },
            confirmButton = { Button({ s.installUpdate(close) }) { Text("Обновить и перезапустить") } },
            dismissButton = { TextButton({ s.updateDialog = false }) { Text("Позже") } })
    }
    if (s.syncDialog) {
        var repo by remember { mutableStateOf(s.prefs.get("repo", "shoosman/chtets-library")) }
        AlertDialog(onDismissRequest = { s.syncDialog = false }, title = { Text("Синхронизация с Android") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Книги, тексты, обложки, закладки и прогресс будут объединены с закрытым репозиторием GitHub. Аудиофайлы останутся на устройстве.")
                OutlinedTextField(repo, { repo = it }, label = { Text("Владелец/репозиторий") }, singleLine = true)
                Text("Вход действует до закрытия приложения. Для обмена изменениями снова нажмите «Синхронизировать».", fontSize = 13.sp)
            } },
            confirmButton = { Button({ s.sync(repo.trim()) }) { Text("Синхронизировать") } },
            dismissButton = { TextButton({ s.syncDialog = false }) { Text("Отмена") } })
    }
    if (s.busy.isNotEmpty()) AlertDialog(onDismissRequest = {}, title = { Text(if (s.code.isEmpty()) s.busy else "Вход в GitHub") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (s.code.isNotEmpty()) {
                Text("Введите этот код на github.com/login/device")
                Text(s.code, fontFamily = FontFamily.Monospace, fontSize = 27.sp)
            }
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } },
        confirmButton = { if (s.code.isNotEmpty()) Button({
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(s.code), null)
            Desktop.getDesktop().browse(URI("https://github.com/login/device"))
        }) { Text("Скопировать код и открыть GitHub") } },
        dismissButton = { if (s.code.isNotEmpty()) TextButton(s::cancelLogin) { Text("Отмена") } })
    if (s.error.isNotEmpty()) AlertDialog(onDismissRequest = { s.error = "" }, text = { Text(s.error) },
        confirmButton = { TextButton({ s.error = "" }) { Text("Закрыть") } })
    if (s.notice.isNotEmpty()) {
        LaunchedEffect(s.notice) { delay(1900); s.notice = "" }
        Box(Modifier.fillMaxSize().padding(bottom = 26.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = round, color = palette.inverseSurface) {
                Text(s.notice, Modifier.padding(18.dp, 10.dp), color = palette.inverseOnSurface)
            }
        }
    }
}
