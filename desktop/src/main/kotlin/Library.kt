import com.shoosman.bookapp.sync.*
import com.shoosman.bookapp.text.*
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.*
import java.util.UUID

fun uid() = UUID.randomUUID().toString()
fun now() = System.currentTimeMillis()
val shelves = linkedMapOf("reading" to "Читаю", "want" to "Хочу прочитать",
    "finished" to "Прочитано", "dropped" to "Брошено")

fun BookDoc.onShelf(value: String, time: Long = now()): BookDoc {
    require(value in shelves)
    return copy(status = value, shelfTs = time,
        startedAt = if (startedAt == 0L && value == "reading") time else startedAt,
        finishedAt = if (value == "finished") time else 0L)
}

fun BookDoc.atPosition(pos: Int, total: Int, audio: Long = audioMs): BookDoc {
    val p = pos.coerceIn(0, total)
    return copy(textChar = p, textPercent = if (total > 0) p.toDouble() / total else textPercent,
        audioMs = audio, audioPercent = if (audioTotalMs > 0) audio.toDouble() / audioTotalMs else audioPercent,
        progressTs = now())
}

fun File.atomicWrite(bytes: ByteArray) {
    parentFile.mkdirs()
    val tmp = File.createTempFile("writing-", ".tmp", parentFile)
    try {
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally { tmp.delete() }
}

private val validId = Regex("[A-Za-z0-9_-]{1,128}")
private val validSha = Regex("[0-9a-f]{40}")
fun checkedBook(json: String, id: String): BookDoc {
    require(validId.matches(id) && JSONObject(json).optInt("version", 1) == 1) { "Неизвестный формат записи книги" }
    return BookDoc.parse(json).also { book ->
        require(book.id == id)
        book.text?.let {
            require(it.sha.matches(validSha) && it.path.startsWith("texts/$id.") &&
                '/' !in it.path.removePrefix("texts/")) { "Некорректный путь к тексту" }
        }
        require(book.cover == null || book.cover == "covers/$id.jpg")
    }
}

class Library(val root: File) {
    private val docs = root.resolve("books")
    fun source(sha: String) = root.resolve("texts/" + sha.also { require(it.matches(validSha)) })
    fun cover(id: String) = root.resolve("covers/" + id.also { require(it.matches(validId)) } + ".jpg")
    fun tracks(id: String) = root.resolve("audio/" + id.also { require(it.matches(validId)) } + ".json")
    fun load(): List<BookDoc> = docs.listFiles().orEmpty().filter { it.extension == "json" }
        .map { checkedBook(it.readText(), it.nameWithoutExtension) }
    fun save(b: BookDoc) {
        require(b.id.matches(validId))
        docs.resolve(b.id + ".json").atomicWrite(b.toJson().toByteArray())
    }

    fun read(b: BookDoc): BookContent {
        val t = requireNotNull(b.text) { "У книги нет текста" }
        val file = source(t.sha)
        require(file.isFile) { "Синхронизируйте библиотеку, чтобы получить текст" }
        return BookParser.parse(file, t.name).content.also {
            require(it.totalChars > 0) { "Текст книги пуст" }
        }
    }

    fun import(file: File, current: List<BookDoc>): BookDoc {
        require(file.length() in 1..64L * 1024 * 1024) { "Выберите непустой файл до 64 МБ" }
        val bytes = file.readBytes()
        val sha = GitHubApi.gitSha(bytes)
        val local = source(sha)
        if (!local.exists()) local.atomicWrite(bytes)
        current.firstOrNull { !it.deleted && it.text?.sha == sha }?.let { return it }
        val parsed = BookParser.parse(local, file.name)
        require(parsed.content.totalChars > 0) { "Текст книги пуст" }
        val id = uid()
        val stamp = now()
        val ext = if (file.name.endsWith(".fb2.zip", true)) "fb2.zip"
            else file.extension.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { "bin" }
        val image = parsed.cover?.let {
            cover(id).atomicWrite(it)
            "covers/$id.jpg"
        }
        return BookDoc(id = id, title = parsed.title, author = parsed.author, annotation = parsed.annotation,
            sourceUrl = "", addedAt = stamp, cover = image, series = parsed.series,
            seriesIndex = parsed.seriesIndex.toDouble(), genres = emptyList(), metaTs = stamp,
            status = "want", rating = 0, notes = "", startedAt = 0, finishedAt = 0, shelfTs = stamp,
            text = BookDoc.TextDoc("texts/$id.$ext", file.name, parsed.format, sha), textTs = stamp,
            textChar = 0, textPercent = 0.0, audioMs = 0, audioPercent = 0.0, progressTs = 0,
            audioTotalMs = 0, bookmarks = emptyList(), anchors = emptyList(), deleted = false).also(::save)
    }

    // Only the explicit sync action can write to the user's existing private repository.
    fun sync(api: GitHubApi, local: List<BookDoc>, report: (String) -> Unit): List<BookDoc> {
        val info = api.repoInfo()
        check(info.getBoolean("private")) { "Для книг нужен закрытый репозиторий" }
        val branch = info.getString("default_branch")
        val head = api.branchHead(branch)
        val tree = api.commitTree(head)
        val files = api.tree(tree)
        val staged = linkedMapOf<String, String?>()
        val localById = local.associateBy { it.id }
        val remoteIds = files.keys.filter { it.startsWith("books/") && it.endsWith(".json") }
            .map { it.removePrefix("books/").removeSuffix(".json") }
        val ids = localById.keys + remoteIds
        val cache = root.resolve("remote")
        fun download(sha: String, target: File) {
            require(sha.matches(validSha))
            if (target.exists() && GitHubApi.gitSha(target.readBytes()) == sha) return
            val bytes = api.blob(sha)
            check(GitHubApi.gitSha(bytes) == sha) { "Неполный файл из GitHub" }
            target.atomicWrite(bytes)
        }
        val result = ids.mapIndexed { i, id ->
            report("Синхронизация · ${i+1} из ${ids.size}")
            val path = "books/$id.json"
            val remote = files[path]?.let { sha ->
                require(sha.matches(validSha))
                val f = cache.resolve(sha)
                download(sha, f)
                checkedBook(f.readText(), id)
            }
            val ours = localById[id]
            val b = when {
                remote == null -> requireNotNull(ours)
                ours == null -> remote
                else -> BookDoc.merge(ours, remote)
            }
            if (!b.deleted) {
                b.text?.let { t ->
                    val f = source(t.sha)
                    if (files[t.path] == t.sha) download(t.sha, f)
                    else {
                        check(ours?.text == t && f.exists() && GitHubApi.gitSha(f.readBytes()) == t.sha) {
                            "Не найден исходный текст «${b.title}»"
                        }
                        staged[t.path] = api.createBlob(f.readBytes())
                    }
                }
                b.cover?.let { p ->
                    val f = cover(id)
                    val sha = files[p]
                    if (sha != null) download(sha, f)
                    else if (f.exists()) staged[p] = api.createBlob(f.readBytes())
                }
            }
            if (remote == null || b.toJson() != remote.toJson()) {
                staged[path] = api.createBlob(b.toJson().toByteArray())
            }
            b
        }
        if (staged.isNotEmpty()) {
            val commit = api.commit(head, tree, staged, "Чтец · macOS")
            api.moveBranch(branch, commit)
        }
        result.forEach(::save)
        return result
    }
}
