import androidx.compose.runtime.*
import com.shoosman.bookapp.data.AnchorEntity
import com.shoosman.bookapp.sync.*
import com.shoosman.bookapp.text.BookContent
import kotlinx.coroutines.*
import java.io.File
import java.util.prefs.Preferences

class State(val scope: CoroutineScope, val lib: Library) {
    val prefs = Preferences.userRoot().node("com/shoosman/chtets")
    var dark by mutableStateOf(prefs.getBoolean("dark", false))
    var size by mutableStateOf(prefs.getInt("size", 21))
    var shelf by mutableStateOf("")
    var filter by mutableStateOf("")
    val updating = mutableStateListOf<String>()
    var books by mutableStateOf(listOf<BookDoc>())
    var id by mutableStateOf("")
    val selected get() = books.find { it.id == id && !it.deleted }
    var content by mutableStateOf<BookContent?>(null)
    var panel by mutableStateOf("")
    var busy by mutableStateOf("")
    var error by mutableStateOf("")
    var code by mutableStateOf("")
    var syncDialog by mutableStateOf(false)
    var token by mutableStateOf("")
    var lastSync by mutableStateOf(prefs.get("synced", ""))
    var rate by mutableStateOf(1f)
    var playing by mutableStateOf(false)
    var ms by mutableStateOf(0L)
    var playback by mutableStateOf(Playback(emptyList()))
    var mapper: SyncMapper? = null
    var notice by mutableStateOf("")
    private var task: Job? = null
    private var dirty = false

    fun work(label: String, action: suspend () -> Unit) {
        if (busy.isNotEmpty()) return
        busy = label
        task = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) {
                if (e is GitHubException && e.code == 401) token = ""
                error = e.message ?: "Не удалось выполнить действие"
            } finally { busy = ""; code = "" }
        }
    }

    fun cancelLogin() { task?.cancel() }

    fun load() = work("Открываю библиотеку…") {
        books = withContext(Dispatchers.IO) { lib.load() }
        select(books.filterNot { it.deleted }.maxByOrNull { maxOf(it.progressTs, it.addedAt) })
    }

    fun select(b: BookDoc?) {
        if (playing) pause()
        flush()
        content = null
        panel = ""
        mapper = null
        audioContent = null
        id = b?.id.orEmpty()
        ms = b?.audioMs ?: 0L
        playback = Playback(if (b == null) emptyList() else lib.playlist(b.id))
    }

    fun change(b: BookDoc, save: Boolean = true) {
        books = books.map { if (it.id == b.id) b else it }
        dirty = true
        if (save) flush()
    }
    fun flush() {
        if (!dirty) return
        try {
            selected?.let { lib.save(it) }
            dirty = false
        } catch (e: Exception) { error = "Не удалось сохранить позицию. ${e.message}" }
    }

    fun openFiles(files: List<File>) = work("Добавляю книги…") {
        pause()
        flush()
        shelf = ""; filter = ""
        for (f in files) {
            val b = withContext(Dispatchers.IO) { lib.import(f, books) }
            books = listOf(b) + books.filterNot { it.id == b.id }
            select(b)
            supplement(b)
        }
    }

    fun attach(files: List<File>, standalone: Boolean = false) = work("Проверяю аудиофайлы…") {
        pause()
        val b = if (standalone) {
            val name = if (files.size == 1) files.single().nameWithoutExtension else files.first().parentFile.name
            newAudioBook(name)
        } else requireNotNull(selected)
        val tracks = withContext(Dispatchers.IO) { lib.attach(b.id, files) }
        if (standalone) {
            books = listOf(b) + books
            filter = ""; shelf = ""
            select(b)
            supplement(b)
        }
        playback = Playback(tracks)
        mapper = null
        ms = b.audioMs.coerceIn(0, playback.total)
        change(b.copy(audioTotalMs = playback.total, audioMs = ms,
            audioPercent = ms.toDouble() / playback.total, progressTs = if (ms != b.audioMs) now() else b.progressTs))
    }

    private suspend fun prepare(b: BookDoc): BookContent {
        val c = content ?: withContext(Dispatchers.IO) { lib.read(b) }
        if (playback.total > 0 && mapper == null) {
            mapper = withContext(Dispatchers.Default) {
                SyncMapper.build(c, playback.tracks, b.anchors.mapIndexed { i, a ->
                    AnchorEntity(i.toLong(), 0, a.audioMs, a.charPos, a.id, a.deleted)
                })
            }
        }
        audioContent = c
        return c
    }
    fun read() = work("Открываю книгу…") {
        pause()
        val b = requireNotNull(selected)
        val c = prepare(b)
        if (b.status == "want") change(b.onShelf("reading"))
        content = c
    }

    fun position(pos: Int) {
        val b = selected ?: return
        val c = content ?: return
        if (pos == b.textChar || playing) return
        mapper?.let { ms = it.msAt(pos) }
        change(b.atPosition(pos, c.totalChars, ms), false)
    }
    fun mark() {
        val b = selected ?: return
        val c = content ?: return
        val paragraph = c.paragraphs[c.paragraphAt(b.textChar)]
        val item = BookDoc.MarkDoc(uid(), b.textChar, if (mapper != null) ms else -1,
            paragraph.text.take(120), "", now(), false)
        change(b.copy(bookmarks = b.bookmarks + item))
        notice = "Закладка добавлена"
    }

    private var audioContent: BookContent? = null
    fun play() = work("Открываю аудио…") {
        val b = requireNotNull(selected)
        audioContent = if (b.text != null) prepare(b) else null
        playback.play(ms, rate)
        if (b.status == "want") change(b.onShelf("reading"))
        playing = true
    }

    fun seek(to: Long) {
        ms = to.coerceIn(0, playback.total)
        if (playing) { pause(); if (ms < playback.total) play() }
        else saveAudio()
    }

    private fun saveAudio() {
        val b = selected ?: return
        val pos = mapper?.charAt(ms)
        val total = audioContent?.totalChars
        val value = if (pos != null && total != null) b.atPosition(pos, total, ms)
            else b.copy(audioMs = ms, audioPercent = ms.toDouble() / playback.total.coerceAtLeast(1), progressTs = now())
        change(value)
    }

    fun pause() {
        if (!playing) return
        playing = false
        audio.stopTrack()
        saveAudio()
    }

    suspend fun tick() {
        var ticks = 0
        while (currentCoroutineContext().isActive) {
            delay(400)
            if (playing) {
                try {
                    ms = playback.tick(rate)
                    if (ms >= playback.total) pause()
                    else if (ticks % 10 == 0) saveAudio()
                } catch (e: Throwable) { pause(); error = e.message ?: "Ошибка воспроизведения" }
            } else if (ticks % 4 == 0) flush()
            ticks++
        }
    }

    internal var available by mutableStateOf<MacRelease?>(null)
    var updateDialog by mutableStateOf(false)
    var installing by mutableStateOf(false)
    private var checking: Deferred<Result<MacRelease?>>? = null

    private suspend fun checkRelease(): MacRelease? {
        val task = checking?.takeIf { it.isActive } ?: scope.async(Dispatchers.IO) {
            runCatching { MacUpdate.checkNow() }
        }.also { checking = it }
        available = task.await().getOrThrow()
        prefs.putLong("macChecked", now())
        prefs.putBoolean("macPending", available != null)
        return available
    }

    fun backgroundCheck() {
        if (MacUpdate.version == "dev" || System.getenv("CHTETS_UPDATE_TOKEN") != null) return
        if (!prefs.getBoolean("macPending", false) && now() - prefs.getLong("macChecked", 0) in 0 until 43_200_000L) return
        scope.launch { runCatching { checkRelease() } }
    }

    fun checkUpdates() {
        if (available != null) { updateDialog = true; return }
        work("Проверяю обновления…") {
            try {
                if (checkRelease() == null) notice = "Установлена последняя версия · ${MacUpdate.version}"
                else updateDialog = true
            } catch (e: java.io.IOException) {
                error = "Не удалось связаться с GitHub. Проверьте подключение и повторите попытку."
            }
        }
    }

    fun installUpdate(close: () -> Unit) = work("Готовлю обновление…") {
        val release = requireNotNull(available)
        updateDialog = false
        installing = true
        try {
            val app = withContext(Dispatchers.IO) { MacUpdate.installed() }
            val folder = withContext(Dispatchers.IO) {
                java.nio.file.Files.createTempDirectory(app.parentFile.toPath(), ".chtets-").toFile()
            }
            var preserve = false
            try {
                val staged = File(folder, "Chtets.app")
                withContext(Dispatchers.IO) {
                    val dmg = File(folder, "update.dmg")
                    busy = "Скачиваю Чтец ${release.version}…"
                    MacUpdate.download(release, dmg) { busy = "Скачиваю обновление · $it%" }
                    busy = "Проверяю приложение…"
                    MacUpdate.stage(dmg, staged, release.version)
                }
                pause()
                flush()
                check(!dirty) { "Не удалось сохранить позицию чтения. Установка отменена." }
                busy = "Запускаю Чтец ${release.version}…"
                withContext(Dispatchers.IO + NonCancellable) {
                    MacUpdate.installed()
                    MacUpdate.replace(app, staged)
                }
            } catch (e: MacUpdate.RestoreFailure) {
                preserve = true
                throw e
            } finally {
                if (!preserve) withContext(Dispatchers.IO + NonCancellable) { MacUpdate.clean(folder) }
            }
            prefs.putBoolean("macPending", false)
            close()
        } finally {
            installing = false
        }
    }

    private suspend fun login(): String = withContext(Dispatchers.IO) {
        val info = GitHubAuth.start()
        code = info.userCode
        var interval = info.interval
        val end = now() + info.expiresIn * 1000L
        while (now() < end) {
            delay(interval * 1000L)
            when (val result = GitHubAuth.poll(info)) {
                is GitHubAuth.Poll.Token -> return@withContext result.token
                is GitHubAuth.Poll.Failed -> error(result.message)
                GitHubAuth.Poll.SlowDown -> interval += 5
                GitHubAuth.Poll.Pending -> Unit
            }
        }
        error("Истёк срок действия кода")
    }
    fun sync(repo: String) = work("Подключаюсь к GitHub…") {
        syncDialog = false
        pause()
        flush()
        check(!dirty)
        require(Regex("[a-zA-Z0-9_-]+/[a-zA-Z0-9_.-]+").matches(repo) && !repo.endsWith("/..") && !repo.endsWith("/."))
        if (token.isEmpty()) token = login()
        code = ""
        busy = "Проверяю библиотеку…"
        val result = withContext(Dispatchers.IO) { lib.sync(GitHubApi(token, repo), books) { busy = it } }
        books = result
        select(selected ?: books.filterNot { it.deleted }.maxByOrNull { it.progressTs })
        lastSync = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd.MM · HH:mm"))
        prefs.put("synced", lastSync)
        prefs.put("repo", repo)
        notice = "Синхронизация завершена"
    }
}
