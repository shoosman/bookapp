package com.shoosman.bookapp.data

import android.content.Context
import androidx.room.withTransaction
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.shoosman.bookapp.CrashLog
import com.shoosman.bookapp.audio.EmbeddedChapters
import com.shoosman.bookapp.sync.SyncMapper
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.text.BookParser
import com.shoosman.bookapp.text.ParsedBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/** Глава аудиокниги: время от начала всей книги. */
class AudioChapter(val title: String, val startMs: Long, val endMs: Long) {
    val durationMs: Long get() = endMs - startMs
}

class ImportProgress(val text: String, val fraction: Float?)

/** Результат добавления: id книги и предупреждение (например, исходник не удалось удалить). */
class ImportResult(val bookId: Long, val notice: String?)

typealias OnProgress = (ImportProgress) -> Unit

class BookRepository(private val ctx: Context, private val db: AppDatabase) {

    val dao: BookDao = db.bookDao()

    /** Для записи, которая должна завершиться даже после ухода с экрана. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val booksDir = File(ctx.filesDir, "books").apply { mkdirs() }
    private var cached: Pair<String, BookContent>? = null

    /** Читаем актуальную строку и меняем её в одной транзакции после ответа сети. */
    internal suspend fun updateMetadata(id: Long, transform: (BookEntity) -> BookEntity): Boolean =
        db.withTransaction {
            val current = dao.get(id)?.takeUnless { it.deleted } ?: return@withTransaction false
            val updated = transform(current)
            if (updated == current) return@withTransaction false
            dao.update(updated.copy(metaUpdatedAt = System.currentTimeMillis()))
            true
        }

    // Для ручного включения соавтора в чужой цикл сохраняем только локальную привязку.
    // Название цикла и номер синхронизируются как обычные поля книги.
    private val groupOverrides by lazy { ctx.getSharedPreferences("cycle_authors", Context.MODE_PRIVATE) }

    internal fun seriesIndex(books: List<BookEntity>): SeriesIndex =
        SeriesIndex(books, groupOverrides.all.mapValues { it.value.toString() })

    internal fun detached(book: BookEntity) = book.series.isBlank() && groupOverrides.getString(book.uid, null) == "!"

    internal suspend fun detachSeries(id: Long) {
        updateMetadata(id) { book ->
            groupOverrides.edit().putString(book.uid, "!").apply()
            book.copy(series = "", seriesIndex = 0f, metaUpdatedAt = System.currentTimeMillis())
        }
    }

    internal suspend fun assignSeries(id: Long, name: String, number: Float, selected: BookCycle?) {
        require(name.isNotBlank() && number.isFinite() && number >= 0f)
        updateMetadata(id) { book ->
            val key = BookSearch.normalize(name)
            val pin = selected?.key?.takeIf { it.substringBefore('|') == key }
                ?: "$key|${authorKey(book.author)}"
            groupOverrides.edit().putString(book.uid, pin).apply()
            // Обновление записи нужно и при смене привязки между одноимёнными циклами.
            book.copy(series = name.trim(), seriesIndex = number, metaUpdatedAt = System.currentTimeMillis())
        }
    }

    suspend fun book(id: Long): BookEntity? = dao.get(id)
    suspend fun tracks(id: Long): List<TrackEntity> = dao.tracks(id)

    // ---------------- текст ----------------

    suspend fun content(book: BookEntity): BookContent? = withContext(Dispatchers.IO) {
        val path = book.textPath ?: return@withContext null
        cached?.let { (p, c) -> if (p == path) return@withContext c }
        val c = BookContent.read(File(path))
        cached = path to c
        c
    }

    /** Добавить книгу из текстового файла. Файл переносится в приложение. */
    suspend fun createFromText(uri: Uri, onProgress: OnProgress = {}): ImportResult = withContext(Dispatchers.IO) {
        onProgress(ImportProgress("Читаю книгу…", null))
        val dir = newBookDir()
        val id = try {
            val parsed = importText(uri, dir)
            dao.insert(
                BookEntity(
                    title = parsed.title,
                    author = parsed.author,
                    annotation = parsed.annotation,
                    dir = dir.absolutePath,
                    coverPath = coverFile(dir).takeIf { it.exists() }?.absolutePath,
                    textPath = File(dir, CONTENT).absolutePath,
                    textFormat = parsed.format,
                    totalChars = parsed.content.totalChars,
                    chapterCount = parsed.content.chapters.size,
                    series = seriesOf(parsed).first,
                    seriesIndex = seriesOf(parsed).second,
                ),
            )
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
        ImportResult(id, deleteOriginals(listOf(uri), null, isAudio = false))
    }

    /** Прикрепить или заменить текст у книги. Возвращает предупреждение, если оно есть. */
    suspend fun attachText(bookId: Long, uri: Uri, onProgress: OnProgress = {}): String? = withContext(Dispatchers.IO) {
        val book = dao.get(bookId) ?: return@withContext null
        onProgress(ImportProgress("Читаю книгу…", null))
        val dir = File(book.dir).apply { mkdirs() }
        val parsed = importText(uri, dir, keepCover = book.coverPath != null)
        cached = null
        dao.deleteAnchors(bookId)
        dao.update(
            book.copy(
                title = if (book.textPath == null && parsed.title.isNotBlank()) parsed.title else book.title,
                author = book.author.ifBlank { parsed.author },
                annotation = book.annotation.ifBlank { parsed.annotation },
                coverPath = book.coverPath ?: coverFile(dir).takeIf { it.exists() }?.absolutePath,
                textPath = File(dir, CONTENT).absolutePath,
                textFormat = parsed.format,
                totalChars = parsed.content.totalChars,
                chapterCount = parsed.content.chapters.size,
                readPos = 0,
                series = book.series.ifBlank { seriesOf(parsed).first },
                seriesIndex = if (book.series.isBlank()) seriesOf(parsed).second else book.seriesIndex,
                textUpdatedAt = System.currentTimeMillis(),
            ),
        )
        deleteOriginals(listOf(uri), null, isAudio = false)
    }

    private fun importText(uri: Uri, dir: File, keepCover: Boolean = false): ParsedBook {
        val name = displayName(uri)
        val src = File(dir, "source")
        val input = ctx.contentResolver.openInputStream(uri) ?: error("Не удалось открыть файл")
        input.use { i -> src.outputStream().use { i.copyTo(it) } }
        val parsed = BookParser.parse(src, name)
        if (parsed.content.paragraphs.isEmpty()) error("В файле не найден текст")
        parsed.content.write(File(dir, CONTENT))
        if (!keepCover) parsed.cover?.let { coverFile(dir).writeBytes(it) }
        File(dir, "source.name").writeText(name)
        return parsed
    }

    // ---------------- аудио ----------------

    private class AudioInfo(val uri: Uri, val title: String, val durationMs: Long, val album: String?, val artist: String?, val picture: ByteArray?)

    /** Добавить аудиокнигу из файлов. Файлы переносятся в приложение. */
    suspend fun createFromAudio(uris: List<Uri>, onProgress: OnProgress = {}): ImportResult = withContext(Dispatchers.IO) {
        val sources = sortNatural(uris.map { it to displayName(it) }).map { it.first }
        createAudioBook(sources, null, null, onProgress)
    }

    /** Добавить аудиокнигу из папки. Аудиофайлы переносятся в приложение, пустая папка удаляется. */
    suspend fun createFromAudioTree(tree: Uri, onProgress: OnProgress = {}): ImportResult = withContext(Dispatchers.IO) {
        onProgress(ImportProgress("Ищу аудиофайлы…", null))
        val folder = DocumentFile.fromTreeUri(ctx, tree)
        createAudioBook(audioInTree(tree), folder?.name, tree, onProgress)
    }

    suspend fun attachAudio(bookId: Long, uris: List<Uri>, onProgress: OnProgress = {}): String? = withContext(Dispatchers.IO) {
        val sources = sortNatural(uris.map { it to displayName(it) }).map { it.first }
        replaceTracks(bookId, sources, null, onProgress)
    }

    suspend fun attachAudioTree(bookId: Long, tree: Uri, onProgress: OnProgress = {}): String? = withContext(Dispatchers.IO) {
        onProgress(ImportProgress("Ищу аудиофайлы…", null))
        replaceTracks(bookId, audioInTree(tree), tree, onProgress)
    }

    /** Для книг, добавленных раньше: перенести аудио, которое лежит снаружи, внутрь приложения. */
    suspend fun moveAudioIntoApp(bookId: Long, onProgress: OnProgress = {}): String? = withContext(Dispatchers.IO) {
        val book = dao.get(bookId) ?: return@withContext null
        val tracks = dao.tracks(bookId)
        if (tracks.none { isExternal(it.uri) }) return@withContext null
        val sources = tracks.map { Uri.parse(it.uri) }
        val (folder, files) = copyAudio(sources, File(book.dir), onProgress)
        dao.deleteTracks(bookId)
        dao.insertTracks(tracks.mapIndexed { i, t -> t.copy(id = 0, uri = Uri.fromFile(files[i]).toString()) })
        removeOldAudio(File(book.dir), keep = folder)
        deleteOriginals(sources.filter { isExternal(it.toString()) }, null, isAudio = true)
    }

    fun isExternal(uri: String) = !uri.startsWith("file:")

    private suspend fun createAudioBook(sources: List<Uri>, folderName: String?, tree: Uri?, onProgress: OnProgress): ImportResult {
        if (sources.isEmpty()) error("Не найдено аудиофайлов")
        val names = sources.map { displayName(it) }
        val dir = newBookDir()
        var holes: String? = null
        val id = try {
            val (_, files) = copyAudio(sources, dir, onProgress)
            holes = holeReport(files, names)
            onProgress(ImportProgress("Читаю данные аудио…", null))
            val infos = files.mapIndexed { i, f -> readAudio(Uri.fromFile(f), names[i]) }
            val first = infos.first()
            first.picture?.let { coverFile(dir).writeBytes(it) }
            val title = first.album?.takeIf { it.isNotBlank() } ?: folderName
                ?: if (infos.size == 1) first.title else names.first().substringBeforeLast('.')
            val bookId = dao.insert(
                BookEntity(
                    title = title,
                    author = first.artist.orEmpty(),
                    dir = dir.absolutePath,
                    coverPath = coverFile(dir).takeIf { it.exists() }?.absolutePath,
                    audioTotalMs = infos.sumOf { it.durationMs },
                ),
            )
            dao.insertTracks(infos.mapIndexed { i, a -> TrackEntity(bookId = bookId, idx = i, uri = a.uri.toString(), title = a.title, durationMs = a.durationMs) })
            bookId
        } catch (e: Throwable) {
            dir.deleteRecursively()
            throw e
        }
        // Файл с пустыми участками — оригинал не трогаем: вдруг он докачается или найдётся целый
        return ImportResult(id, holes ?: deleteOriginals(sources, tree, isAudio = true))
    }

    private suspend fun replaceTracks(bookId: Long, sources: List<Uri>, tree: Uri?, onProgress: OnProgress): String? {
        if (sources.isEmpty()) error("Не найдено аудиофайлов")
        val book = dao.get(bookId) ?: return null
        val dir = File(book.dir).apply { mkdirs() }
        val names = sources.map { displayName(it) }
        val (folder, files) = copyAudio(sources, dir, onProgress)
        val holes = holeReport(files, names)
        onProgress(ImportProgress("Читаю данные аудио…", null))
        val infos = files.mapIndexed { i, f -> readAudio(Uri.fromFile(f), names[i]) }
        var cover = book.coverPath
        if (cover == null) {
            infos.first().picture?.let {
                val f = coverFile(dir)
                f.writeBytes(it)
                cover = f.absolutePath
            }
        }
        dao.deleteTracks(bookId)
        dao.deleteAnchors(bookId)
        dao.insertTracks(infos.mapIndexed { i, a -> TrackEntity(bookId = bookId, idx = i, uri = a.uri.toString(), title = a.title, durationMs = a.durationMs) })
        dao.update(
            book.copy(
                author = book.author.ifBlank { infos.first().artist.orEmpty() },
                coverPath = cover,
                audioTotalMs = infos.sumOf { it.durationMs },
                audioTrack = 0, audioPosMs = 0, audioGlobalMs = 0,
            ),
        )
        removeOldAudio(dir, keep = folder)
        return holes ?: deleteOriginals(sources, tree, isAudio = true)
    }

    /**
     * Копирует аудиофайлы в новую папку книги и проверяет размер каждой копии.
     * При любой ошибке копия удаляется, оригиналы остаются нетронутыми.
     */
    private fun copyAudio(sources: List<Uri>, dir: File, onProgress: OnProgress): Pair<File, List<File>> {
        val folder = File(dir, "audio-${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            val sizes = sources.map { querySize(it) }
            val total = sizes.sum()
            val free = StatFs(ctx.filesDir.path).availableBytes
            if (total > 0 && free < total + (64L shl 20)) {
                error("Не хватает места на телефоне: нужно ${fmtSize(total)}, свободно ${fmtSize(free)}")
            }
            var done = 0L
            var lastReport = 0L
            val buffer = ByteArray(1 shl 16)
            val files = sources.mapIndexed { i, uri ->
                val out = File(folder, "%03d_%s".format(i, sanitize(displayName(uri))))
                val input = ctx.contentResolver.openInputStream(uri) ?: error("Не удалось открыть ${displayName(uri)}")
                input.use { inp ->
                    out.outputStream().use { o ->
                        while (true) {
                            val n = inp.read(buffer)
                            if (n < 0) break
                            o.write(buffer, 0, n)
                            done += n
                            if (done - lastReport > (1L shl 20)) {
                                lastReport = done
                                onProgress(
                                    ImportProgress(
                                        "Переношу аудио: файл ${i + 1} из ${sources.size}",
                                        if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null,
                                    ),
                                )
                            }
                        }
                    }
                }
                if (sizes[i] > 0 && out.length() != sizes[i]) error("Файл ${displayName(uri)} скопировался не полностью")
                out
            }
            return folder to files
        } catch (e: Throwable) {
            folder.deleteRecursively()
            throw e
        }
    }

    /**
     * Ищет в аудиофайлах участки, забитые нулями (файл скачан не до конца). Там звука нет, а плеер «зависает».
     * Возвращает предупреждение или null, если всё в порядке.
     */
    private fun holeReport(files: List<File>, names: List<String>): String? {
        val bad = ArrayList<String>()
        val buf = ByteArray(64 * 1024)
        files.forEachIndexed { i, f ->
            var emptyMb = 0L
            runCatching {
                java.io.RandomAccessFile(f, "r").use { raf ->
                    val len = raf.length()
                    var pos = 1L shl 20 // начало файла (заголовки) не проверяем
                    while (pos + buf.size < len) {
                        raf.seek(pos)
                        raf.readFully(buf)
                        if (buf.all { it.toInt() == 0 }) emptyMb++
                        pos += 1L shl 20
                    }
                }
            }
            if (emptyMb >= 2) bad.add("«${names.getOrElse(i) { f.name }}» — около $emptyMb МБ пустоты")
        }
        if (bad.isEmpty()) return null
        CrashLog.note("Импорт аудио: пустые участки — ${bad.joinToString("; ")}")
        return "В аудио есть пустые участки — похоже, файл скачан не до конца, и в этих местах звука не будет:\n" +
            bad.joinToString("\n") { "• $it" } +
            "\n\nОригинал на телефоне не удалён. Скачайте файл заново и замените аудио на странице книги."
    }

    private fun removeOldAudio(dir: File, keep: File) {
        dir.listFiles()?.filter { it.isDirectory && it.name.startsWith("audio-") && it != keep }?.forEach { it.deleteRecursively() }
    }

    /**
     * Удаляет исходные файлы после успешного переноса.
     * Возвращает предупреждение, если удалить получилось не всё.
     */
    private fun deleteOriginals(sources: List<Uri>, tree: Uri?, isAudio: Boolean): String? {
        var failed = 0
        for (uri in sources) {
            val ok = if (uri.scheme == "file") {
                // Наш собственный временный файл (скачанное) — просто удаляем.
                runCatching {
                    val f = File(uri.path!!)
                    f.delete()
                    f.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
                }
                true
            } else {
                runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }.getOrDefault(false)
            }
            if (!ok) failed++
        }
        if (tree != null) runCatching { removeEmptyFolders(DocumentFile.fromTreeUri(ctx, tree)) }
        if (failed == 0) return null
        return when {
            !isAudio -> "Книга добавлена, но исходный файл удалить не удалось. Удалите его вручную, если он больше не нужен."
            failed == sources.size -> "Аудио перенесено в приложение, но исходные файлы удалить не удалось. Удалите их вручную, если они больше не нужны."
            else -> "Аудио перенесено в приложение, но $failed из ${sources.size} исходных файлов удалить не удалось. Удалите их вручную."
        }
    }

    private fun removeEmptyFolders(dir: DocumentFile?) {
        if (dir == null || !dir.isDirectory) return
        dir.listFiles().filter { it.isDirectory }.forEach { removeEmptyFolders(it) }
        if (dir.listFiles().isEmpty()) dir.delete()
    }

    private fun querySize(uri: Uri): Long = runCatching {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        } ?: 0L
    }.getOrDefault(0L)

    private fun audioInTree(tree: Uri): List<Uri> {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: return emptyList()
        val found = ArrayList<Pair<Uri, String>>()
        fun scan(dir: DocumentFile, prefix: String) {
            for (f in dir.listFiles()) {
                val name = f.name ?: continue
                if (f.isDirectory) scan(f, "$prefix$name/")
                else if (isAudio(name, f.type)) found.add(f.uri to "$prefix$name")
            }
        }
        scan(root, "")
        return sortNatural(found).map { it.first }
    }

    private fun isAudio(name: String, mime: String?): Boolean {
        if (mime?.startsWith("audio/") == true) return true
        return name.substringAfterLast('.', "").lowercase() in AUDIO_EXT
    }

    private fun readAudio(uri: Uri, originalName: String): AudioInfo {
        val fallback = originalName.substringBeforeLast('.')
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(ctx, uri)
            AudioInfo(
                uri = uri,
                title = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: fallback,
                durationMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                artist = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?: r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                picture = r.embeddedPicture,
            )
        } catch (e: Exception) {
            AudioInfo(uri, fallback, 0L, null, null, null)
        } finally {
            runCatching { r.release() }
        }
    }

    private fun sanitize(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

    private fun fmtSize(bytes: Long): String {
        val mb = bytes / (1024.0 * 1024.0)
        return if (mb >= 1024) "%.1f ГБ".format(mb / 1024) else "%.0f МБ".format(mb)
    }

    // ---------------- прочее ----------------

    suspend fun saveReadPos(bookId: Long, pos: Int) = dao.setReadPos(bookId, pos, System.currentTimeMillis())

    suspend fun saveAudioPos(bookId: Long, track: Int, posMs: Long, globalMs: Long) =
        dao.setAudioPos(bookId, track, posMs, globalMs, System.currentTimeMillis())

    /** Полка книги. Дата «начал» ставится при первом переходе в «Читаю», «закончил» — в «Прочитано». */
    suspend fun setStatus(bookId: Long, status: Int) {
        val b = dao.get(bookId) ?: return
        val now = System.currentTimeMillis()
        dao.update(
            b.copy(
                status = status,
                startedAt = if (status == BookStatus.READING && b.startedAt == 0L) now else b.startedAt,
                finishedAt = when (status) {
                    BookStatus.FINISHED -> if (b.finishedAt > 0) b.finishedAt else now
                    BookStatus.DROPPED -> b.finishedAt
                    else -> 0L
                },
                shelfUpdatedAt = now,
            ),
        )
    }

    /** При первом открытии книга с полки «Хочу прочитать» переезжает в «Читаю». */
    suspend fun markOpened(bookId: Long) {
        val b = dao.get(bookId) ?: return
        if (b.status == BookStatus.WANT) setStatus(bookId, BookStatus.READING)
        dao.touch(bookId, System.currentTimeMillis())
    }

    suspend fun setRating(bookId: Long, rating: Int) = dao.setRating(bookId, rating, System.currentTimeMillis())
    suspend fun setNotes(bookId: Long, notes: String) = dao.setNotes(bookId, notes.trim(), System.currentTimeMillis())
    suspend fun setSpeed(bookId: Long, speed: Float) = dao.setSpeed(bookId, speed)

    suspend fun setDates(bookId: Long, startedAt: Long, finishedAt: Long) {
        val b = dao.get(bookId) ?: return
        dao.update(b.copy(startedAt = startedAt, finishedAt = finishedAt, shelfUpdatedAt = System.currentTimeMillis()))
    }

    suspend fun updateInfo(
        bookId: Long, title: String, author: String, sourceUrl: String, annotation: String,
        series: String, seriesIndex: Float,
    ) {
        val b = dao.get(bookId) ?: return
        dao.update(
            b.copy(
                title = title.trim().ifBlank { b.title },
                author = author.trim(),
                sourceUrl = sourceUrl.trim(),
                annotation = annotation.trim(),
                series = series.trim(),
                seriesIndex = if (series.isBlank()) 0f else seriesIndex,
                metaUpdatedAt = System.currentTimeMillis(),
            ),
        )
    }

    /** Книга без файлов — для списка прочитанного или «хочу прочитать». */
    suspend fun createManual(info: BookInfo, status: Int): Long = withContext(Dispatchers.IO) {
        val dir = newBookDir()
        info.cover?.let { coverFile(dir).writeBytes(it) }
        val now = System.currentTimeMillis()
        dao.insert(
            BookEntity(
                title = info.title.trim().ifBlank { "Без названия" },
                author = info.author.trim(),
                annotation = info.annotation.trim(),
                sourceUrl = info.url.trim(),
                dir = dir.absolutePath,
                coverPath = coverFile(dir).takeIf { it.exists() }?.absolutePath,
                status = status,
                series = info.series.trim(),
                seriesIndex = info.seriesIndex,
                startedAt = if (status == BookStatus.READING || status == BookStatus.FINISHED) now else 0L,
                finishedAt = if (status == BookStatus.FINISHED) now else 0L,
            ),
        )
    }

    // Догадки остаются в SeriesIndex. Иначе имя тома мешает получить настоящий цикл с сайта.
    private fun seriesOf(parsed: ParsedBook) = parsed.series to parsed.seriesIndex

    /** Новая книга по ссылке/вручную сразу с файлами. */
    suspend fun createWithFiles(
        info: BookInfo,
        status: Int,
        files: List<Uri>,
        audioTree: Uri?,
        onProgress: OnProgress,
    ): ImportResult {
        val fallbackName = withContext(Dispatchers.IO) {
            audioTree?.let { DocumentFile.fromTreeUri(ctx, it)?.name }
                ?: files.firstOrNull()?.let { displayName(it).substringBeforeLast('.') }
        }
        val id = createManual(info, status)
        val notices = ArrayList<String>()
        if (files.isNotEmpty()) importFiles(files, id, onProgress).notice?.let { notices.add(it) }
        if (audioTree != null) attachAudioTree(id, audioTree, onProgress)?.let { notices.add(it) }
        // Название, введённое вручную или со страницы, важнее названия из файла.
        withContext(Dispatchers.IO) {
            val b = dao.get(id) ?: return@withContext
            val title = info.title.trim().ifBlank {
                b.title.takeIf { it != "Без названия" } ?: fallbackName ?: b.title
            }
            if (title != b.title) dao.update(b.copy(title = title, metaUpdatedAt = System.currentTimeMillis()))
        }
        return ImportResult(id, notices.joinToString("\n\n").ifBlank { null })
    }

    enum class FileKind { TEXT, AUDIO, AUDIO_ZIP, UNKNOWN }

    /** Что за файл выбрал пользователь — по имени и типу (ZIP разбирается отдельно). */
    private fun classify(uri: Uri): String {
        val name = displayName(uri).lowercase()
        val mime = runCatching { ctx.contentResolver.getType(uri) }.getOrNull().orEmpty()
        val ext = name.substringAfterLast('.', "")
        return when {
            name.endsWith(".fb2.zip") -> "text"
            ext == "zip" || mime == "application/zip" -> "zip"
            ext in AUDIO_EXT || mime.startsWith("audio/") -> "audio"
            else -> "text"
        }
    }

    /**
     * Любые выбранные файлы: Чтец сам разбирается, где текст, где аудио, где архив.
     * [attachTo] — добавить к этой книге; null — новая книга (текст и аудио объединяются в одну).
     */
    suspend fun importFiles(uris: List<Uri>, attachTo: Long?, onProgress: OnProgress): ImportResult = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) error("Файлы не выбраны")
        val groups = uris.groupBy { classify(it) }
        val texts = groups["text"].orEmpty()
        val audio = groups["audio"].orEmpty()
        val zips = groups["zip"].orEmpty()
        val notices = ArrayList<String>()
        var bookId = attachTo
        var extraBooks = 0

        // Текст: первый — в эту книгу, остальные — отдельными книгами
        texts.forEachIndexed { i, uri ->
            if (i == 0) {
                if (bookId == null) {
                    val r = createFromText(uri, onProgress)
                    bookId = r.bookId
                    r.notice?.let { notices.add(it) }
                } else {
                    attachText(bookId!!, uri, onProgress)?.let { notices.add(it) }
                }
            } else {
                createFromText(uri, onProgress).notice?.let { notices.add(it) }
                extraBooks++
            }
        }
        // Аудио — одной аудиокнигой (или к той же книге, что и текст)
        if (audio.isNotEmpty()) {
            if (bookId == null) {
                val r = createFromAudio(audio, onProgress)
                bookId = r.bookId
                r.notice?.let { notices.add(it) }
            } else {
                attachAudio(bookId!!, audio, onProgress)?.let { notices.add(it) }
            }
        }
        // Архивы: внутри может быть и книга, и аудио — разбирает importDownloaded
        for (z in zips) {
            val name = displayName(z)
            val tmpDir = File(ctx.cacheDir, "import-" + System.currentTimeMillis()).apply { mkdirs() }
            val tmp = File(tmpDir, sanitize(name))
            onProgress(ImportProgress("Читаю архив «$name»…", null))
            (ctx.contentResolver.openInputStream(z) ?: error("Не удалось открыть $name")).use { i -> tmp.outputStream().use { i.copyTo(it) } }
            val r = importDownloaded(tmp, name, "application/zip", bookId, onProgress)
            if (bookId == null) bookId = r.bookId
            r.notice?.let { notices.add(it) }
            tmpDir.deleteRecursively()
            deleteOriginals(listOf(z), null, isAudio = false)?.let { notices.add(it) }
        }
        if (extraBooks > 0) notices.add("Добавлено ещё книг: $extraBooks — каждый текстовый файл стал отдельной книгой.")
        ImportResult(bookId ?: error("Не удалось добавить файлы"), notices.distinct().joinToString("\n\n").ifBlank { null })
    }

    /** Что за файл скачали: текст книги, аудио или архив с аудио. */
    fun kindOf(file: File, name: String, mime: String?): FileKind {
        val n = name.lowercase()
        val ext = n.substringAfterLast('.', "")
        if (ext in AUDIO_EXT || mime?.startsWith("audio/") == true) return FileKind.AUDIO
        if (ext == "zip" || mime == "application/zip") {
            val entries = runCatching {
                java.util.zip.ZipFile(file).use { z -> z.entries().asSequence().map { it.name.lowercase() }.toList() }
            }.getOrDefault(emptyList())
            val hasBook = entries.any { e -> listOf(".fb2", ".epub", ".txt", ".docx").any { e.endsWith(it) } } ||
                "meta-inf/container.xml" in entries || "word/document.xml" in entries
            val hasAudio = entries.any { e -> e.substringAfterLast('.', "") in AUDIO_EXT }
            return when {
                hasBook -> FileKind.TEXT
                hasAudio -> FileKind.AUDIO_ZIP
                else -> FileKind.UNKNOWN
            }
        }
        if (ext in setOf("fb2", "epub", "txt", "docx", "html", "htm", "xhtml")) return FileKind.TEXT
        return FileKind.UNKNOWN
    }

    /**
     * Добавить скачанный файл: новой книгой или к существующей ([attachTo]).
     * Временный файл удаляется после переноса.
     */
    suspend fun importDownloaded(file: File, name: String, mime: String?, attachTo: Long?, onProgress: OnProgress): ImportResult =
        withContext(Dispatchers.IO) {
            val uri = Uri.fromFile(file)
            when (kindOf(file, name, mime)) {
                FileKind.TEXT -> if (attachTo == null) {
                    createFromText(uri, onProgress)
                } else {
                    ImportResult(attachTo, attachText(attachTo, uri, onProgress))
                }
                FileKind.AUDIO -> if (attachTo == null) {
                    createFromAudio(listOf(uri), onProgress)
                } else {
                    ImportResult(attachTo, attachAudio(attachTo, listOf(uri), onProgress))
                }
                FileKind.AUDIO_ZIP -> {
                    onProgress(ImportProgress("Распаковываю архив…", null))
                    val dir = File(file.parentFile, "unzip-" + System.currentTimeMillis()).apply { mkdirs() }
                    try {
                        val files = ArrayList<File>()
                        java.util.zip.ZipFile(file).use { z ->
                            for (e in z.entries()) {
                                val en = e.name.substringAfterLast('/')
                                if (e.isDirectory || en.substringAfterLast('.', "").lowercase() !in AUDIO_EXT) continue
                                val out = File(dir, en)
                                z.getInputStream(e).use { inp -> out.outputStream().use { inp.copyTo(it) } }
                                files.add(out)
                            }
                        }
                        file.delete()
                        val uris = sortNatural(files.map { Uri.fromFile(it) to it.name }).map { it.first }
                        if (attachTo == null) {
                            createAudioBookFromFiles(uris, name.substringBeforeLast('.'), onProgress)
                        } else {
                            ImportResult(attachTo, attachAudio(attachTo, uris, onProgress))
                        }
                    } finally {
                        dir.deleteRecursively()
                    }
                }
                FileKind.UNKNOWN -> {
                    file.delete()
                    error("Не знаю, что делать с файлом «$name». " + BookParser.unsupportedHint)
                }
            }
        }

    private suspend fun createAudioBookFromFiles(uris: List<Uri>, title: String, onProgress: OnProgress): ImportResult =
        createAudioBook(uris, title, null, onProgress)

    /** Заменить обложку (например, из ссылки). */
    suspend fun setCover(bookId: Long, bytes: ByteArray) = withContext(Dispatchers.IO) {
        val b = dao.get(bookId) ?: return@withContext
        val f = coverFile(File(b.dir).apply { mkdirs() })
        f.writeBytes(bytes)
        dao.update(b.copy(coverPath = f.absolutePath, metaUpdatedAt = System.currentTimeMillis()))
    }

    suspend fun addBookmark(bookId: Long, charPos: Int, audioMs: Long, snippet: String) =
        dao.insertBookmark(BookmarkEntity(bookId = bookId, charPos = charPos, audioMs = audioMs, snippet = snippet.take(160)))

    suspend fun deleteBookmark(id: Long) = dao.deleteBookmark(id)

    suspend fun addAnchor(bookId: Long, audioMs: Long, charPos: Int) =
        dao.insertAnchor(AnchorEntity(bookId = bookId, audioMs = audioMs, charPos = charPos))

    suspend fun clearAnchors(bookId: Long) = dao.deleteAnchors(bookId)

    suspend fun mapper(bookId: Long): SyncMapper? {
        val book = dao.get(bookId) ?: return null
        val tracks = dao.tracks(bookId)
        if (tracks.isEmpty()) return null
        val content = content(book) ?: return null
        return SyncMapper.build(content, tracks, dao.anchors(bookId), embeddedMarks(book, tracks).map { it.startMs })
    }

    // ---------------- главы аудио ----------------

    /**
     * Главы, зашитые в аудиофайлы, в мс от начала книги. Разбираются один раз и
     * запоминаются в папке книги, пока набор файлов не поменяется.
     */
    suspend fun embeddedMarks(book: BookEntity, tracks: List<TrackEntity>): List<AudioChapter> = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext emptyList()
        // Ключ учитывает не только URL, но и длительность/метаданные файла.
        // Иначе после замены аудиофайлов по тем же путям остаётся устаревшая
        // разметка глав, и названия не соответствуют звучащему фрагменту.
        val key = tracks.joinToString("|") { track ->
            val uri = Uri.parse(track.uri)
            val file = if (uri.scheme == "file") uri.path?.let(::File) else null
            listOf(
                track.uri,
                track.title,
                track.durationMs.toString(),
                file?.length()?.toString().orEmpty(),
                file?.lastModified()?.toString().orEmpty(),
            ).joinToString(":")
        }.hashCode().toString()
        val cache = File(book.dir, "chapters.cache")
        runCatching {
            val lines = cache.readLines()
            if (lines.firstOrNull() == key) {
                return@withContext lines.drop(1).mapNotNull { line ->
                    val parts = line.split('\t', limit = 2)
                    val ms = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
                    AudioChapter(parts.getOrElse(1) { "" }, ms, 0)
                }
            }
        }

        var offset = 0L
        val perTrack = tracks.map { t ->
            val marks = runCatching {
                ctx.contentResolver.openFileDescriptor(Uri.parse(t.uri), "r")?.use { pfd ->
                    FileInputStream(pfd.fileDescriptor).channel.use { EmbeddedChapters.read(it) }
                }
            }.getOrNull().orEmpty()
            val start = offset
            offset += t.durationMs
            Triple(t, start, marks)
        }
        val result = ArrayList<AudioChapter>()
        if (perTrack.any { it.third.isNotEmpty() }) {
            for ((t, start, marks) in perTrack) {
                if (marks.isEmpty()) {
                    result.add(AudioChapter(t.title, start, 0))
                } else {
                    marks.forEach { result.add(AudioChapter(it.title, start + it.startMs, 0)) }
                }
            }
        }
        runCatching {
            cache.writeText(key + "\n" + result.joinToString("\n") { "${it.startMs}\t${it.title.replace('\n', ' ')}" })
        }
        result
    }

    /**
     * Главы для плеера. Порядок выбора:
     * 1. главы, зашитые в аудиофайлы (M4B, MP3 с разметкой);
     * 2. отдельные аудиофайлы, если их не меньше, чем глав в тексте (или текста нет);
     * 3. главы текста, пересчитанные во время через синхронизацию.
     */
    suspend fun audioChapters(bookId: Long): List<AudioChapter> = withContext(Dispatchers.IO) {
        val book = dao.get(bookId) ?: return@withContext emptyList()
        val tracks = dao.tracks(bookId)
        if (tracks.isEmpty()) return@withContext emptyList()
        val total = tracks.sumOf { it.durationMs }

        val starts = ArrayList<Pair<Long, String>>()
        val embedded = embeddedMarks(book, tracks)
        val content = runCatching { content(book) }.getOrNull()
        if (embedded.size >= 2) {
            embedded.forEach { starts.add(it.startMs to it.title) }
        } else if (content == null || content.chapters.size < 2 || tracks.size >= content.chapters.size) {
            var t = 0L
            tracks.forEach {
                starts.add(t to it.title)
                t += it.durationMs
            }
        } else {
            // Разметка аудиоглав является приближённой, если её нет в файле.
            // Не пересчитываем названия/границы аудиоглав по ручным точкам
            // «Аудио остановилось здесь»: иначе после одной правки границы
            // главы внезапно сдвигаются, хотя исходный звук не менялся.
            // Ручные точки влияют только на направление текст ↔ аудио.
            val chapterEstimate = SyncMapper.build(content, tracks, emptyList(), emptyList())
            content.chapters.forEach { starts.add(chapterEstimate.msAt(it.start) to it.title) }
        }

        // Наводим порядок: по возрастанию, без почти совпадающих, первая — с нуля.
        val clean = ArrayList<Pair<Long, String>>()
        for ((ms, title) in starts.sortedBy { it.first }) {
            val last = clean.lastOrNull()
            if (last != null && ms - last.first < 1500) continue
            clean.add(ms.coerceIn(0, total) to title.ifBlank { "Глава ${clean.size + 1}" })
        }
        if (clean.isEmpty()) return@withContext emptyList()
        if (clean[0].first in 1..3000) clean[0] = 0L to clean[0].second
        else if (clean[0].first > 3000) clean.add(0, 0L to "Начало")

        clean.mapIndexed { i, (ms, title) ->
            AudioChapter(title, ms, clean.getOrNull(i + 1)?.first ?: total)
        }.filter { it.endMs > it.startMs }
    }

    /**
     * Удалить книгу совсем. Запись остаётся помеченной как удалённая, чтобы удаление
     * дошло до облака и других устройств; файлы удаляются сразу.
     */
    suspend fun delete(bookId: Long) = withContext(Dispatchers.IO) {
        val book = dao.get(bookId) ?: return@withContext
        dao.deleteTracks(bookId)
        if (cached?.first == book.textPath) cached = null
        File(book.dir).deleteRecursively()
        val now = System.currentTimeMillis()
        dao.update(
            book.copy(
                deleted = true, textPath = null, textFormat = null, coverPath = null,
                audioTotalMs = 0, metaUpdatedAt = now, shelfUpdatedAt = now, textUpdatedAt = now,
            ),
        )
    }

    /** Удалить только файлы (текст и аудио), а книгу с оценкой, заметками и закладками оставить. */
    suspend fun deleteFiles(bookId: Long) = withContext(Dispatchers.IO) {
        val book = dao.get(bookId) ?: return@withContext
        dao.deleteTracks(bookId)
        if (cached?.first == book.textPath) cached = null
        val dir = File(book.dir)
        dir.listFiles()?.filter { it.name != "cover.img" }?.forEach { it.deleteRecursively() }
        dao.update(
            book.copy(
                textPath = null, textFormat = null, totalChars = 0, chapterCount = 0,
                audioTotalMs = 0, audioTrack = 0, audioPosMs = 0, audioGlobalMs = 0,
                textUpdatedAt = System.currentTimeMillis(),
            ),
        )
    }

    fun displayName(uri: Uri): String {
        val fromProvider = runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return fromProvider ?: uri.lastPathSegment?.substringAfterLast('/') ?: "book"
    }

    fun newBookDir(): File = File(booksDir, UUID.randomUUID().toString()).apply { mkdirs() }
    fun coverFile(dir: File) = File(dir, "cover.img")

    /** Текст книги поменялся снаружи (синхронизация) — сбросить кэш. */
    fun invalidateContent() {
        cached = null
    }

    /** Разобрать уже лежащий в папке книги файл source и сохранить content.bin. */
    fun parseSource(dir: File, name: String): ParsedBook {
        val parsed = BookParser.parse(File(dir, "source"), name)
        if (parsed.content.paragraphs.isEmpty()) error("В файле не найден текст")
        parsed.content.write(File(dir, CONTENT))
        File(dir, "source.name").writeText(name)
        cached = null
        return parsed
    }

    fun contentFile(dir: File) = File(dir, CONTENT)

    companion object {
        private const val CONTENT = "content.bin"
        private val AUDIO_EXT = setOf("mp3", "m4a", "m4b", "aac", "ogg", "oga", "opus", "flac", "wav", "wma", "mka", "webm")

        private val chunk = Regex("\\d+|\\D+")

        /** Сортировка «как у людей»: 2.mp3 раньше 10.mp3. */
        fun <T> sortNatural(items: List<Pair<T, String>>): List<Pair<T, String>> =
            items.sortedWith { a, b -> compareNatural(a.second, b.second) }

        fun compareNatural(a: String, b: String): Int {
            val pa = chunk.findAll(a.lowercase()).map { it.value }.toList()
            val pb = chunk.findAll(b.lowercase()).map { it.value }.toList()
            for (i in 0 until minOf(pa.size, pb.size)) {
                val x = pa[i]
                val y = pb[i]
                val cmp = if (x[0].isDigit() && y[0].isDigit()) {
                    val nx = x.trimStart('0')
                    val ny = y.trimStart('0')
                    if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
                } else {
                    x.compareTo(y)
                }
                if (cmp != 0) return cmp
            }
            return pa.size - pb.size
        }
    }
}
