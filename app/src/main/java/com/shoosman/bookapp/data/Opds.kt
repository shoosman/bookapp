package com.shoosman.bookapp.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.shoosman.bookapp.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLEncoder

/** Запись каталога: раздел (куда можно зайти) или книга (только описание — без скачивания). */
data class OpdsEntry(
    val id: String,
    val title: String,
    val authors: List<String>,
    val summary: String,
    val coverUrl: String?,
    /** Куда ведёт раздел. У книги — null. */
    val navUrl: String?,
    val genres: List<String>,
    val series: String,
    val seriesIndex: Float,
    val isBook: Boolean,
    /** Ссылки «Все книги автора», «Книги серии» и т. п. */
    val related: List<Pair<String, String>>,
    /** Файлы книги (тип → адрес), доступные в OPDS-каталоге. */
    val downloads: List<Pair<String, String>> = emptyList(),
)

/** Каталог OPDS из списка пользователя. */
data class OpdsCatalog(val name: String, val url: String) {
    val host: String get() = runCatching { java.net.URL(url).host.removePrefix("www.") }.getOrDefault("")
    val isFlibustaLike: Boolean get() = host == Opds.DEFAULT_HOST
}

data class OpdsFeed(val title: String, val entries: List<OpdsEntry>, val nextUrl: String?)

/** Каталог flibusta.is и заявленные в нём файлы. */
object Opds {
    const val DEFAULT_HOST = "flibusta.is"
    const val WEBSITE = "https://$DEFAULT_HOST/"
    val presets = listOf(OpdsCatalog("Флибуста", WEBSITE + "opds"))

    fun allowed(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        return u.isHttps && u.port == 443 && u.username.isEmpty() && u.password.isEmpty() &&
            (u.host == DEFAULT_HOST || u.host.endsWith(".$DEFAULT_HOST"))
    }

    // Check each redirect before making a request, including downloads.
    val client by lazy {
        Http.client.newBuilder().followRedirects(false).addInterceptor { chain ->
            var request = chain.request()
            var hops = 0
            while (true) {
                if (!allowed(request.url.toString()) || hops++ > 5)
                    throw java.io.IOException("Недопустимый переход из каталога flibusta.is")
                val response = chain.proceed(request)
                if (!response.isRedirect) return@addInterceptor response
                val next = response.header("Location")?.let { request.url.resolve(it) }
                response.close()
                if (next == null) throw java.io.IOException("Некорректная ссылка в каталоге")
                request = request.newBuilder().url(next).apply {
                    if (next.host != request.url.host) removeHeader("Cookie")
                }.build()
            }
            @Suppress("UNREACHABLE_CODE")
            error("Не удалось открыть каталог")
        }.build()
    }

    fun searchTemplate(c: OpdsCatalog): String {
        require(c in presets)
        return "${c.url}/search?searchType=books&searchTerm={searchTerms}"
    }

    fun searchUrl(template: String, query: String, authors: Boolean = false): String {
        val t = if (authors) template.replace("searchType=books", "searchType=authors") else template
        return t.replace("{searchTerms}", URLEncoder.encode(query.trim(), "UTF-8"))
            .replace(Regex("""\{[^}]+\?\}"""), "")
    }

    /** Первые найденные книги можно открыть, пока догружаются авторы. */
    suspend fun searchBooks(
        c: OpdsCatalog, query: String,
        onResults: (List<OpdsEntry>) -> Unit = {},
    ): List<OpdsEntry> = search(c, query, { load(it) }, onResults)

    internal suspend fun search(
        c: OpdsCatalog,
        query: String,
        read: suspend (String) -> OpdsFeed,
        onResults: (List<OpdsEntry>) -> Unit,
    ): List<OpdsEntry> {
        val template = searchTemplate(c)
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val reverse = q.split(Regex("\\s+")).reversed().joinToString(" ")
        val merged = LinkedHashMap<String, OpdsEntry>()
        var answered = false
        val pages = channelFlow<List<OpdsEntry>> {
            val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            suspend fun request(url: String): OpdsFeed? {
                if (!allowed(url) || !seen.add(url)) return null
                val page = try {
                    read(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return null
                }
                send(page.entries.filter { it.isBook })
                return page
            }
            suspend fun lookup(url: String, authors: Boolean) {
                val first = request(url) ?: return
                var remaining = 4
                fun loadAuthors(page: OpdsFeed) {
                    if (!authors) return
                    for (entry in page.entries) {
                        if (remaining == 0) break
                        val link = entry.navUrl ?: continue
                        if (!entry.isBook && BookSearch.matches(q, entry.title)) {
                            remaining--
                            launch { request(link) }
                        }
                    }
                }
                loadAuthors(first)
                first.nextUrl?.let { request(it) }?.let { loadAuthors(it) }
            }
            launch { lookup(searchUrl(template, q), false) }
            for (name in listOf(q, reverse).distinct()) {
                launch { lookup(searchUrl(template, name, authors = true), true) }
            }
        }
        // Один общий срок на поиск, включая все дополнительные страницы.
        withTimeoutOrNull(12_000L) {
            pages.collect { books ->
                answered = true
                if (books.isEmpty()) return@collect
                for (book in books) {
                    val key = book.id.ifBlank { book.title + "|" + book.authors.joinToString() }
                    val prev = merged[key]
                    merged[key] = if (prev == null) book else prev.copy(
                        downloads = (prev.downloads + book.downloads).distinctBy { it.second },
                        genres = (prev.genres + book.genres).distinct(),
                        related = (prev.related + book.related).distinct(),
                        coverUrl = prev.coverUrl ?: book.coverUrl,
                        summary = prev.summary.ifBlank { book.summary },
                    )
                }
                onResults(merged.values.toList())
            }
        }
        if (!answered) error("Флибуста не ответила. Проверьте доступ к flibusta.is.")
        return merged.values.toList()
    }

    private suspend fun fetch(url: String): String = suspendCancellableCoroutine { continuation ->
        val req = Request.Builder().url(url)
            .header("User-Agent", "Chtets/1.0 (OPDS)")
            .header("Accept", "application/atom+xml, application/xml;q=0.9, */*;q=0.5")
            .build()
        val call = client.newCall(req)
        // Таймаут только для ленты. Большие файлы книг скачиваются как раньше.
        call.timeout().timeout(12, TimeUnit.SECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use { r ->
                        if (!r.isSuccessful) error("Каталог ответил ${r.code}. Проверьте доступ к flibusta.is.")
                        r.body?.string().orEmpty()
                    }
                })
            }
        })
    }

    private val recent = object : LinkedHashMap<String, Pair<Long, OpdsFeed>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, OpdsFeed>>) = size > 12
    }

    suspend fun load(url: String, forceRefresh: Boolean = false): OpdsFeed = withContext(Dispatchers.IO) {
        require(allowed(url))
        val cached = synchronized(recent) { recent[url] }
        if (!forceRefresh && cached != null && System.nanoTime() - cached.first < 60_000_000_000L)
            return@withContext cached.second
        val xml = fetch(url)
        if (!xml.trimStart().startsWith("<?xml") && !xml.contains("<feed")) {
            error("По этому адресу нет каталога OPDS. Проверьте доступ к flibusta.is.")
        }
        val page = parse(xml, url)
        synchronized(recent) { recent[url] = System.nanoTime() to page }
        page
    }

    fun parse(xml: String, base: String): OpdsFeed {
        val doc = Jsoup.parse(xml, base, Parser.xmlParser())
        val feed = doc.selectFirst("feed") ?: error("Пустой ответ каталога")
        val title = feed.children().firstOrNull { it.tagName() == "title" }?.text().orEmpty()
        val next = feed.children().filter { it.tagName() == "link" && it.attr("rel") == "next" }
            .firstOrNull()?.let { abs(base, it.attr("href")) }?.takeIf { it.isNotBlank() }
        val entries = feed.select("entry").map { entry(it, base) }
        return OpdsFeed(title, entries, next)
    }

    private fun entry(e: Element, base: String): OpdsEntry {
        val links = e.children().filter { it.tagName() == "link" && abs(base, it.attr("href")).isNotEmpty() }
        val downloads = links.mapNotNull { link ->
            val rel = link.attr("rel")
            val mime = link.attr("type")
            val url = abs(base, link.attr("href"))
            // OPDS acquisition и прямые аудиовложения (enclosure).
            // Не принимаем обычные HTML-страницы и ссылки на плееры за аудиофайл.
            val supportedMedia = mime.startsWith("audio/") ||
                url.substringBefore('?').lowercase().let { path ->
                    listOf(".mp3", ".m4a", ".m4b", ".ogg", ".opus", ".flac", ".aac").any { path.endsWith(it) }
                }
            val isDownload = rel.startsWith("http://opds-spec.org/acquisition") ||
                rel.startsWith("https://opds-spec.org/acquisition") ||
                (rel == "enclosure" && supportedMedia)
            if (isDownload && (url.startsWith("https://") || url.startsWith("http://"))) {
                mime to url
            } else null
        }.distinctBy { it.second }
        val isAcq = downloads.isNotEmpty()
        val cover = links.firstOrNull { it.attr("rel") == "http://opds-spec.org/image" }
            ?: links.firstOrNull { it.attr("rel") == "http://opds-spec.org/image/thumbnail" || it.attr("rel") == "x-stanza-cover-image" }
        val nav = links.firstOrNull {
            val rel = it.attr("rel")
            val type = it.attr("type")
            type.contains("atom+xml") && (rel.isEmpty() || rel == "subsection" || rel == "alternate" || rel.startsWith("http://opds-spec.org/sort") || rel == "start")
        }
        val related = links.filter { it.attr("rel") == "related" && it.attr("type").contains("atom+xml") }
            .map { (it.attr("title").ifBlank { "Похожие" }) to abs(base, it.attr("href")) }
        val authors = e.children().filter { it.tagName() == "author" }
            .mapNotNull { a -> a.children().firstOrNull { it.tagName() == "name" }?.text()?.trim()?.takeIf { it.isNotEmpty() } }
        val genres = e.children().filter { it.tagName() == "category" }
            .map { it.attr("label").ifBlank { it.attr("term") } }.filter { it.isNotBlank() }
        val contentHtml = (e.children().firstOrNull { it.tagName() == "content" } ?: e.children().firstOrNull { it.tagName() == "summary" })
            ?.let { if (it.attr("type").contains("html")) it.text() else it.html() }.orEmpty()
        val text = Jsoup.parse(contentHtml.replace("<br>", "\n").replace("<br/>", "\n")).wholeText()
        val (series, idx) = seriesOf(text)
        val isBook = isAcq || (authors.isNotEmpty() && nav == null)
        return OpdsEntry(
            id = e.children().firstOrNull { it.tagName() == "id" }?.text().orEmpty(),
            title = e.children().firstOrNull { it.tagName() == "title" }?.text()?.trim().orEmpty(),
            authors = authors,
            summary = cleanSummary(text),
            coverUrl = cover?.attr("href")?.takeIf { it.isNotBlank() }?.let { abs(base, it) },
            navUrl = if (isBook) null else nav?.let { abs(base, it.attr("href")) },
            genres = genres,
            series = series,
            seriesIndex = idx,
            isBook = isBook,
            related = related,
            downloads = downloads,
        )
    }

    /** «Серия: Искажающие реальность #3» в описании книги. */
    private fun seriesOf(text: String): Pair<String, Float> {
        val m = Regex("""Серия:\s*([^\n#]+?)\s*(?:#\s*(\d+(?:[.,]\d+)?))?\s*(?:\n|$)""").find(text) ?: return "" to 0f
        return m.groupValues[1].trim() to (m.groupValues[2].replace(',', '.').toFloatOrNull() ?: 0f)
    }

    /** Из описания убираем служебные строки про формат, размер файла и т. п. */
    private fun cleanSummary(text: String): String =
        text.lines()
            .map { it.trim() }
            .filterNot { l ->
                l.startsWith("Формат:") || l.startsWith("Размер:") || l.startsWith("Язык:") ||
                    l.startsWith("Год издания:") || l.startsWith("Скачиваний") || l.startsWith("Серия:")
            }
            .joinToString("\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    private fun abs(base: String, href: String): String {
        if (href.isBlank()) return ""
        val url = base.toHttpUrlOrNull()?.resolve(href) ?: return ""
        val secure = if (!url.isHttps && url.port == 80) url.newBuilder().scheme("https").port(443).build() else url
        return secure.toString().takeIf(::allowed).orEmpty()
    }

}
