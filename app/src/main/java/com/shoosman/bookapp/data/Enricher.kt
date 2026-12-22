package com.shoosman.bookapp.data

import android.content.Context
import com.shoosman.bookapp.CrashLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Дополнение книг с сайтов: обложка, жанры, цикл и номер тома, аннотация, ссылка.
 * Сначала Литрес (точно — по ссылке, иначе по названию и автору), обложка — ещё и с Author.Today.
 */
class Enricher(private val ctx: Context, private val repo: BookRepository) {

    class Progress(val done: Int, val total: Int, val updated: Int, val added: Int, val running: Boolean)

    private val _state = MutableStateFlow<Progress?>(null)
    val state: StateFlow<Progress?> = _state

    private val prefs get() = ctx.getSharedPreferences("enrich", Context.MODE_PRIVATE)

    fun needs(b: BookEntity): Boolean =
        !b.deleted && (b.author.isBlank() || b.coverPath == null || b.genres.isBlank() || b.series.isBlank() || b.seriesIndex == 0f || b.annotation.isBlank())

    private val slots = Semaphore(2)
    private val active = MutableStateFlow<Set<Long>>(emptySet())
    val looking: StateFlow<Set<Long>> = active

    /** Запускается после последнего шага импорта. Не зависит от времени жизни экрана. */
    fun schedule(id: Long) {
        repo.appScope.launch {
            try {
                slots.withPermit {
                    val book = repo.dao.get(id) ?: return@withPermit
                    if (needs(book) && !isCyclePlaceholder(book)) enrichOne(id, automatic = true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLog.note("Дополнение книги: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Запись-цикл с «Полки 18+»: в ней описан весь цикл, а не один том. */
    private fun isCyclePlaceholder(b: BookEntity) =
        b.status == BookStatus.WANT && b.textPath == null && b.audioTotalMs == 0L && b.notes.contains("Где: ")

    /** Почему у книги нет обложки — чтобы было видно: её нет нигде или помешала ошибка. */
    class CoverStatus(val notFound: Boolean, val message: String, val at: Long)

    private val statusPrefs get() = ctx.getSharedPreferences("cover_status", Context.MODE_PRIVATE)

    fun coverStatus(uid: String): CoverStatus? {
        val raw = statusPrefs.getString(uid, null) ?: return null
        val parts = raw.split('|', limit = 3)
        if (parts.size < 3) return null
        return CoverStatus(parts[0] == "notfound", parts[2], parts[1].toLongOrNull() ?: 0L)
    }

    private fun setCoverStatus(uid: String, status: CoverStatus?) {
        statusPrefs.edit().apply {
            if (status == null) remove(uid)
            else putString(uid, (if (status.notFound) "notfound" else "error") + "|" + status.at + "|" + status.message)
        }.apply()
    }

    /** true — что-то нашлось и сохранилось. */
    suspend fun enrichOne(bookId: Long, automatic: Boolean = false): Boolean {
        synchronized(active) {
            if (bookId in active.value) return false
            active.update { it + bookId }
        }
        try {
            return fetchMissing(bookId, automatic)
        } finally {
            active.update { it - bookId }
        }
    }

    private suspend fun fetchMissing(bookId: Long, automatic: Boolean) = withContext(Dispatchers.IO) {
        val b = repo.dao.get(bookId)?.takeUnless { it.deleted } ?: return@withContext false
        val errors = ArrayList<String>()
        fun <T> attempt(source: String, block: () -> T?): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors.add("$source: " + com.shoosman.bookapp.ErrorText.ru(e))
            null
        }
        var expected = b
        var changed = false
        suspend fun applySource(art: LitresMeta.Art?) {
            if (art == null) return
            val series = if (art.seriesName.isNotBlank() && expected.series.isBlank())
                canonicalSeries(art.seriesName, expected.author.ifBlank { art.authors }) else ""
            val before = expected
            val saved = repo.updateMetadata(bookId) { now ->
                if (now.uid != before.uid || now.title != before.title || now.author != before.author ||
                    now.sourceUrl != before.sourceUrl || now.series != before.series || now.seriesIndex != before.seriesIndex)
                    return@updateMetadata now
                val filled = now.fillMissing(art, series)
                expected = if (repo.detached(now)) filled.copy(series = "", seriesIndex = 0f) else filled
                expected
            }
            changed = changed || saved
        }
        fun coverOf(source: String, art: LitresMeta.Art?): ByteArray? {
            if (expected.coverPath != null || art == null || art.coverUrl.isBlank()) return null
            return attempt(source) { CoverFinder.download(art.coverUrl) }
                .also { if (it == null) errors.add("$source: не удалось скачать обложку") }
        }
        val direct = AuthorTodayMeta.workUrl(b.sourceUrl) != null
        var cover: ByteArray? = null
        for (useAuthorToday in listOf(direct, !direct)) {
            if (expected.annotation.isNotBlank() && expected.author.isNotBlank() && expected.genres.isNotBlank() &&
                expected.series.isNotBlank() && expected.seriesIndex > 0f && (expected.coverPath != null || cover != null)) break
            val source = if (useAuthorToday) "Author.Today" else "Литрес"
            val art = attempt(source) {
                if (useAuthorToday) AuthorTodayMeta.lookup(expected)
                else LitresMeta.lookup(expected.title, expected.author, expected.sourceUrl, expected.seriesIndex)
            }
            applySource(art)
            if (cover == null) cover = coverOf(source, art)
        }
        if (expected.coverPath != null) {
            if (!automatic && !changed && errors.isNotEmpty()) throw IllegalStateException(errors.joinToString("\n"))
            return@withContext changed
        }
        val image = cover ?: if (automatic) null else
            attempt("Фантлаб") { CoverFinder.fromFantlab(b.title, b.author)?.cover }
        if (image == null) {
            if (!automatic) setCoverStatus(b.uid, if (errors.isNotEmpty())
                CoverStatus(false, errors.joinToString("\n"), System.currentTimeMillis())
            else CoverStatus(true, "Обложка не найдена.", System.currentTimeMillis()))
            return@withContext changed
        }
        val saved = repo.updateMetadata(bookId) { now ->
            if (now.uid != expected.uid || now.coverPath != null || now.title != expected.title ||
                now.author != expected.author || now.sourceUrl != expected.sourceUrl ||
                now.series != expected.series || now.seriesIndex != expected.seriesIndex) return@updateMetadata now
            val file = repo.coverFile(File(now.dir).apply { mkdirs() })
            if (!file.exists()) file.writeBytes(image)
            now.copy(coverPath = file.absolutePath)
        }
        if (saved) setCoverStatus(b.uid, null)
        saved || changed
    }

    /** Если у автора уже есть такой цикл с другим написанием — берём его, чтобы книги собрались в одну группу. */
    private suspend fun canonicalSeries(name: String, author: String): String {
        val key = CoverFinder.norm(name)
        val authorId = authorKey(author)
        return repo.dao.allForSyncBlocking()
            .firstOrNull { !it.deleted && it.series.isNotBlank() && CoverFinder.norm(it.series) == key && authorKey(it.author) == authorId }
            ?.series ?: name
    }

    class Volume(val art: LitresMeta.Art, val ownedId: Long?)

    /** Тома цикла книги с отметкой, какие уже есть в библиотеке. null — цикл на Литресе не найден. */
    suspend fun seriesVolumes(bookId: Long): List<Volume>? = withContext(Dispatchers.IO) {
        val b = repo.dao.get(bookId) ?: return@withContext null
        val artId = LitresMeta.idFromUrl(b.sourceUrl) ?: CoverFinder.litresId(b.title, b.author) ?: return@withContext null
        val art = LitresMeta.art(artId) ?: return@withContext null
        if (art.seriesId == 0L) return@withContext null
        val vols = LitresMeta.seriesArts(art.seriesId)
        val mine = repo.dao.allForSyncBlocking().filterNot { it.deleted }
        val cycle = repo.seriesIndex(mine)[b]
        val local = cycle?.rows?.map { it.book }.orEmpty()
        vols.map { v ->
            val owned = local.firstOrNull { m ->
                v.seriesOrder > 0f && m.seriesIndex == v.seriesOrder &&
                    (sameSeries(m.series, art.seriesName) || sameSeries(m.series, v.seriesName))
            } ?: mine.firstOrNull { m ->
                LitresMeta.idFromUrl(m.sourceUrl) == v.id ||
                    (CoverFinder.norm(m.title) == CoverFinder.norm(v.title) &&
                        authorKey(m.author) == authorKey(v.authors.ifBlank { b.author }) &&
                        (m.seriesIndex <= 0f || v.seriesOrder <= 0f || m.seriesIndex == v.seriesOrder))
            }
            Volume(v, owned?.id ?: if (v.id == artId) b.id else null)
        }
    }

    /** Добавить недостающие тома в «Хочу прочитать». Возвращает, сколько добавлено. */
    suspend fun addMissingVolumes(bookId: Long, vols: List<Volume>): Int = withContext(Dispatchers.IO) {
        val b = repo.dao.get(bookId) ?: return@withContext 0
        val series = repo.seriesIndex(repo.dao.allForSyncBlocking())[b]?.name
            ?: b.series.ifBlank { vols.firstOrNull()?.art?.seriesName.orEmpty() }
        var added = 0
        for (v in vols) {
            if (v.ownedId != null) continue
            val cover = CoverFinder.download(v.art.coverUrl)
            val id = repo.createManual(
                BookInfo(
                    title = v.art.title, author = v.art.authors.ifBlank { b.author },
                    url = v.art.pageUrl, cover = cover, series = series, seriesIndex = v.art.seriesOrder,
                ),
                BookStatus.WANT,
            )
            repo.dao.get(id)?.let { nb -> if (b.genres.isNotBlank()) repo.dao.update(nb.copy(genres = b.genres)) }
            schedule(id)
            added++
            delay(150)
        }
        added
    }

    /**
     * Запись-цикл → тома: сама запись становится томом, на который указывает её ссылка,
     * остальные тома добавляются в «Хочу прочитать».
     */
    private suspend fun expandPlaceholder(bookId: Long): Int {
        val vols = seriesVolumes(bookId) ?: return 0
        if (vols.size < 2) return 0
        val b = repo.dao.get(bookId) ?: return 0
        val artId = LitresMeta.idFromUrl(b.sourceUrl)
        val self = vols.firstOrNull { it.art.id == artId } ?: vols.first()
        // Запись становится конкретным томом
        repo.dao.update(
            b.copy(
                title = self.art.title, seriesIndex = self.art.seriesOrder,
                series = b.series.ifBlank { self.art.seriesName },
                sourceUrl = self.art.pageUrl,
                notes = b.notes, metaUpdatedAt = System.currentTimeMillis(),
            ),
        )
        val rest = vols.map { if (it === self) Volume(it.art, bookId) else it }
        return addMissingVolumes(bookId, rest)
    }

    /** Пройтись по библиотеке. auto — автоматический запуск после обновления (один раз). */
    fun run(auto: Boolean = false) {
        if (_state.value?.running == true) return
        if (auto && prefs.getBoolean(KEY_AUTO_DONE, false)) return
        repo.appScope.launch {
            val all = repo.dao.allForSyncBlocking().filter { !it.deleted }
            val ids = all.filter { needs(it) || isCyclePlaceholder(it) }.map { it.id }
            var updated = 0
            var added = 0
            _state.value = Progress(0, ids.size, 0, 0, true)
            CrashLog.note("Дополнение книг: ${ids.size}")
            ids.forEachIndexed { i, id ->
                runCatching {
                    if (enrichOne(id)) updated++
                    val b = repo.dao.get(id)
                    if (b != null && isCyclePlaceholder(b)) {
                        added += expandPlaceholder(id)
                        // Метка выполнена — запись больше не «весь цикл»
                        repo.dao.get(id)?.let { nb -> repo.dao.update(nb.copy(notes = nb.notes.replace("Где: ", "Где купить: "))) }
                    }
                }.onFailure { CrashLog.note("Дополнение: ${it.javaClass.simpleName} ${it.message}") }
                _state.value = Progress(i + 1, ids.size, updated, added, true)
                delay(250)
            }
            _state.value = Progress(ids.size, ids.size, updated, added, false)
            prefs.edit().putBoolean(KEY_AUTO_DONE, true).apply()
            CrashLog.note("Дополнение книг: обновлено $updated, добавлено томов $added")
        }
    }

    companion object {
        private const val KEY_AUTO_DONE = "auto_v2_done"
    }
}

/** Не заменяем данные из файла, каталога и ручного редактора. */
internal fun BookEntity.fillMissing(art: LitresMeta.Art, canonical: String = ""): BookEntity {
    val name = series.ifBlank { canonical.ifBlank { art.seriesName } }
    val compatible = series.isBlank() || sameSeries(series, art.seriesName)
    return copy(
        author = author.ifBlank { art.authors },
        annotation = annotation.ifBlank { art.annotation.take(4000) },
        genres = genres.ifBlank { art.genres.joinToString("; ") },
        sourceUrl = sourceUrl.ifBlank { art.pageUrl },
        series = name,
        seriesIndex = if (seriesIndex == 0f && name.isNotBlank() && compatible && art.seriesOrder > 0f)
            art.seriesOrder else seriesIndex,
    )
}

private fun sameSeries(ours: String, theirs: String): Boolean {
    val a = CoverFinder.norm(ours)
    val b = CoverFinder.norm(theirs)
    return a.isNotBlank() && b.isNotBlank() && (a == b || a.startsWith("$b ") || b.startsWith("$a "))
}
