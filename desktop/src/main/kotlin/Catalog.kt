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
import okhttp3.Request
import java.nio.file.Files

private fun format(type: String, url: String): String? {
    val key = type.lowercase() + " " + url.substringBefore('?').lowercase().substringAfterLast('/')
    return when {
        "fb2" in key -> "fb2"
        "epub" in key -> "epub"
        "wordprocessingml" in key || key.endsWith(".docx") -> "docx"
        "text/plain" in key || key.endsWith(".txt") -> "txt"
        else -> null
    }
}

private fun State.download(book: OpdsEntry, url: String, ext: String) = work("Загружаю «${book.title}»…") {
    pause()
    val b = withContext(Dispatchers.IO) {
        val dir = Files.createTempDirectory("chtets").toFile()
        try {
            val file = dir.resolve(book.title.replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(80) + "." + ext)
            val request = Request.Builder().url(url).header("User-Agent","Chtets/1.0 (OPDS)").build()
            Opds.client.newCall(request).execute().use { r ->
                check(r.isSuccessful) { "flibusta.is ответила ${r.code}" }
                val data = requireNotNull(r.body).byteStream().readNBytes(64 * 1024 * 1024 + 1)
                require(data.size <= 64 * 1024 * 1024) { "Книга больше 64 МБ" }
                val start = String(data, 0, minOf(512, data.size)).lowercase()
                check(!r.header("Content-Type").orEmpty().contains("html", true) &&
                    "<html" !in start && "<!doctype html" !in start) { "Сайт вернул веб-страницу вместо файла книги" }
                file.writeBytes(data)
            }
            lib.import(file, books)
        } finally { dir.deleteRecursively() }
    }
    books = listOf(b) + books.filterNot { it.id == b.id }
    filter = ""; shelf = ""
    select(b)
    supplement(b)
}

@Composable
fun Catalog(s: State) {
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<OpdsEntry>()) }
    var status by remember { mutableStateOf("") }
    var retry by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(query, retry) {
        failed = false
        results = emptyList()
        status = ""
        if (query.trim().length < 2) return@LaunchedEffect
        delay(400)
        status = "Ищу…"
        try {
            results = Opds.searchBooks(Opds.presets.single(), query)
            status = if (results.isEmpty()) "Совпадений нет" else "Найдено · ${results.size}"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            failed = true
            status = e.message ?: "Не удалось открыть каталог"
        }
    }
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("flibusta.is", fontWeight = FontWeight.Bold, fontSize = 26.sp)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            shape = round, leadingIcon = { Icon(Icons.Default.Search, null) },
            placeholder = { Text("Название книги или автор") })
        Text(status, color = palette.onSurfaceVariant)
        if (failed) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton({ retry++ }, shape = round) { Text("Повторить поиск") }
                TextButton({
                    runCatching {
                        java.awt.Desktop.getDesktop().browse(java.net.URI(Opds.presets.single().url))
                    }.onFailure { s.error = "Откройте https://flibusta.is/opds в браузере" }
                }) { Text("Проверить каталог в браузере") }
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            items(results) { entry ->
                Column(Modifier.fillMaxWidth().background(palette.surface, round).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(entry.title, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                    Text(entry.authors.joinToString(), color = palette.primary)
                    if (entry.summary.isNotBlank()) Text(entry.summary, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    val downloads = entry.downloads.mapNotNull { (type, url) -> format(type, url)?.let { it to url } }.distinctBy { it.first }
                    if (downloads.isEmpty()) Text("Нет доступного текста для скачивания", fontSize = 13.sp)
                    else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        downloads.forEach { (ext, url) ->
                            OutlinedButton({ s.download(entry, url, ext) }, shape = round) { Text("↓  " + ext.uppercase()) }
                        }
                    }
                }
            }
        }
    }
}
