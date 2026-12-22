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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.roundToInt

fun percent(value: Double) = "${(100 * value.coerceIn(0.0, 1.0)).roundToInt()}%"

@Composable
fun Cover(s: State, b: BookDoc, width: Int) {
    val bitmap by produceState<ImageBitmap?>(null, b.id, b.metaTs) {
        value = withContext(Dispatchers.IO) {
            runCatching { org.jetbrains.skia.Image.makeFromEncoded(s.lib.cover(b.id).readBytes()).toComposeImageBitmap() }.getOrNull()
        }
    }
    val colors = listOf(0xff773655, 0xff28605d, 0xff485384, 0xff985437, 0xff4b4472)
    val color = Color(colors[b.title.hashCode().mod(colors.size)])
    Box(Modifier.width(width.dp).aspectRatio(.70f).clip(RoundedCornerShape((width / 12).dp))
        .background(Brush.linearGradient(listOf(color, color.copy(alpha = .8f)))),
        contentAlignment = Alignment.Center) {
        val image = bitmap
        if (image != null) Image(image, b.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else {
            Box(Modifier.align(Alignment.CenterStart).padding(start = (width/10).dp)
                .width(1.dp).fillMaxHeight().background(Color.White.copy(alpha=.28f)))
            Text(if (width > 70) b.title else b.title.take(1), Modifier.padding((width/7).dp),
                color = Color.White, fontFamily = FontFamily.Serif, fontSize = 17.sp,
                textAlign = TextAlign.Center, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun Books(s: State, add: () -> Unit, attach: () -> Unit) {
    val books = remember(s.books, s.shelf, s.filter) {
        s.books.filter { !it.deleted && (s.shelf.isEmpty() || it.status == s.shelf) &&
            BookSearch.matches(s.filter, it.title, it.author, it.series) }.sortedByDescending { maxOf(it.progressTs, it.addedAt) }
    }
    val b = books.find { it.id == s.id } ?: books.firstOrNull()
    LaunchedEffect(b?.id) { if (b != null && b.id != s.id && !s.playing) s.select(b) }
    Row(Modifier.fillMaxSize()) {
        Column(Modifier.width(310.dp).fillMaxHeight().background(palette.surface).padding(14.dp)) {
            Text(shelves[s.shelf] ?: "Библиотека", Modifier.padding(6.dp, 12.dp), fontWeight = FontWeight.Bold, fontSize = 23.sp)
            OutlinedTextField(s.filter, { s.filter = it }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text("Книга, автор, цикл") },
                trailingIcon = { if (s.filter.isNotEmpty()) Symbol(Icons.Default.Close, "Очистить") { s.filter = "" } },
                shape = round, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(16.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(books, key = { it.id }) { book ->
                    Row(Modifier.fillMaxWidth().clip(round)
                        .background(if (s.id == book.id) palette.primaryContainer else Color.Transparent)
                        .clickable { s.select(book) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(s, book, 45)
                        Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(book.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 15.sp)
                            if (book.author.isNotBlank()) Text(book.author, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(shelves[book.status], book.text?.format,
                                if (book.progressTs > 0) percent(maxOf(book.textPercent,book.audioPercent)) else null).joinToString(" · "),
                                fontSize = 12.sp, color = palette.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            when {
                b == null -> Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Icon(Icons.Default.AutoStories, null, Modifier.size(56.dp), tint = palette.primary)
                    Text(when {
                        s.filter.isNotEmpty() -> "Ничего не найдено"
                        s.shelf.isNotEmpty() -> "Полка пока пуста"
                        else -> "С чего начнём?"
                    }, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                    Text("FB2, FB2.ZIP, EPUB, TXT, DOCX и HTML", color = palette.onSurfaceVariant)
                    Button(add, shape = round) { Text("Выбрать файлы на Mac") }
                    TextButton({ s.syncDialog = true }) { Text("Загрузить библиотеку с телефона") }
                }
                b.id != s.id -> TextButton({ s.select(b) }) { Text("Открыть книгу «${b.title}»") }
                else -> Details(s, b, attach)
            }
        }
    }
}

@Composable
fun Details(s: State, b: BookDoc, attach: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.widthIn(max = 610.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Cover(s, b, 132)
        if (b.series.isNotEmpty()) Text(b.series + if (b.seriesIndex > 0) " · № ${b.seriesIndex.toString().removeSuffix(".0")}" else "",
            color = palette.primary)
        Text(b.title, fontFamily = FontFamily.Serif, fontSize = 27.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        if (b.author.isNotEmpty()) Text(b.author, color = palette.onSurfaceVariant, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (b.text != null) Button(s::read, shape = round) {
                Text(if (b.textChar > 0) "Читать · ${percent(b.textPercent)}" else "Читать")
            }
            Box {
                OutlinedButton({ menu = true }, shape = round) {
                    Text(shelves[b.status] ?: "На полку")
                    Icon(Icons.Default.ArrowDropDown, null)
                }
                DropdownMenu(menu, { menu = false }) {
                    shelves.forEach { (key, label) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = {
                            menu = false
                            s.change(b.onShelf(key))
                        })
                    }
                }
            }
        }
        TextButton(attach) {
            Icon(Icons.Default.Headphones, null, Modifier.size(19.dp))
            Text(if (s.playback.total > 0) "Заменить аудиофайлы" else "Добавить аудио с Mac", Modifier.padding(start=8.dp))
        }
        if (b.genres.isNotEmpty()) Text(b.genres.joinToString(" · "), fontSize = 13.sp, color = palette.onSurfaceVariant, textAlign = TextAlign.Center)
        if (b.incomplete) {
            val pending = b.id in s.updating
            TextButton({ s.supplement(b, manual = true) }, enabled = !pending) {
                Text(if (pending) "Ищу данные на ЛитРес…" else "Дополнить с ЛитРес")
            }
        }
        if (b.annotation.isNotBlank()) {
            HorizontalDivider()
            Text("О книге", Modifier.fillMaxWidth(), fontWeight = FontWeight.SemiBold)
            Text(b.annotation, lineHeight = 23.sp, fontSize = 15.sp)
        }
    }
}

@Composable
fun PlayerBar(s: State) {
    var drag by remember(s.id) { mutableStateOf<Float?>(null) }
    val total = s.playback.total
    val current = drag?.toLong() ?: s.ms
    Row(Modifier.fillMaxWidth().background(palette.surface).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(s.selected?.title.orEmpty(), Modifier.widthIn(max = 164.dp), fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Symbol(Icons.Default.Replay10, "Назад на 10 секунд") { s.seek(s.ms-10000) }
        FilledIconButton({ if (s.playing) s.pause() else s.play() }) {
            Icon(if (s.playing) Icons.Default.Pause else Icons.Default.PlayArrow, "Воспроизведение")
        }
        Symbol(Icons.Default.Forward10, "Вперёд на 10 секунд") { s.seek(s.ms+10000) }
        Text(duration(current), fontSize = 13.sp)
        Slider(current.toFloat(), { drag = it }, Modifier.weight(1f), valueRange = 0f..total.toFloat(),
            onValueChangeFinished = { s.seek(current); drag = null })
        Text(duration(total), fontSize = 13.sp)
        TextButton({
            s.rate = if (s.rate >= 2) .75f else s.rate + .25f
            if (s.playing) s.seek(s.ms)
        }) { Text("${s.rate}×") }
    }
}
