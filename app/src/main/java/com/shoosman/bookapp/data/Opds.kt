package com.shoosman.bookapp.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.shoosman.bookapp.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.net.URLEncoder
import java.net.UnknownHostException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.io.InterruptedIOException
import java.io.IOException
import javax.net.ssl.SSLException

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
    val presets = listOf(OpdsCatalog("Флибуста", "https://$DEFAULT_HOST/opds"))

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

    /**
     * Ищем по названию и автору. В Flibusta поиск автора выдаёт навигационные
     * записи, поэтому заходим в подходящие записи и забираем реальные книги.
     */
    suspend fun searchBooks(c: OpdsCatalog, query: String): List<OpdsEntry> =
        searchBooks(c, query) { load(it) }

    internal suspend fun searchBooks(
        c: OpdsCatalog, query: String, load: suspend (String) -> OpdsFeed,
    ): List<OpdsEntry> = supervisorScope {
        val t = searchTemplate(c)
        val q = query.trim()
        if (q.isEmpty()) return@supervisorScope emptyList()
        val parts = q.split(Regex("\\s+")).filter { it.isNotBlank() }
        val reverse = parts.reversed().joinToString(" ")
        val urls = when {
            c.isFlibustaLike -> listOf(searchUrl(t, q)) +
                listOf(q, reverse).distinct().map { searchUrl(t, it, authors = true) }
            else -> listOf(searchUrl(t, q))
        }.distinct()

        val attempts = urls.map { url ->
            async(Dispatchers.IO) {
                try {
                    val books = run {
                        val firstPage = load(url)
                        val entries = firstPage.entries.toMutableList()
                        // Флибуста иногда отдаёт результаты поиска частями.
                        firstPage.nextUrl?.takeIf { it != url }?.let { next ->
                            try {
                                entries.addAll(load(next).entries)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // Первая страница полезнее, чем пустая выдача.
                            }
                        }
                        if (!c.isFlibustaLike || !url.contains("searchType=authors")) {
                            entries.filter { it.isBook }
                        } else {
                            val matches = entries.filter { entry ->
                                !entry.isBook && entry.navUrl != null && BookSearch.matches(q, entry.title)
                            }.take(4)
                            val direct = entries.filter { it.isBook }
                            direct + matches.flatMap { entry ->
                                try {
                                    val authorsPage = load(entry.navUrl!!).entries
                                    authorsPage.filter { it.isBook }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        }
                    }
                    Result.success(books)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    Result.failure<List<OpdsEntry>>(e)
                }
            }
        }.awaitAll()
        val results = attempts.mapNotNull { it.getOrNull() }.flatten()
        // The first request is the title search. An empty author response cannot rule out a title.
        if (results.isEmpty()) attempts.first().exceptionOrNull()?.let { e ->
            throw IOException(searchFailure(e), e)
        }
        // Несколько представлений одного произведения могут содержать разные
        // форматы. Не теряем MP3, если у FB2 и аудио одинаковый ID.
        val merged = LinkedHashMap<String, OpdsEntry>()
        for (book in results) {
            val key = book.id.ifBlank { book.title + "|" + book.authors.joinToString() }
            val prev = merged[key]
            merged[key] = if (prev == null) book else prev.copy(
                downloads = (prev.downloads + book.downloads).distinctBy { it.second },
                genres = (prev.genres + book.genres).distinct(),
                related = (prev.related + book.related).distinct(),
                coverUrl = prev.coverUrl ?: book.coverUrl,
            )
        }
        merged.values.toList()
    }

    private fun searchFailure(e: Throwable): String = when (e) {
        is UnknownHostException -> "DNS не нашёл адрес flibusta.is. Проверьте подключение или смените сеть."
        is NoRouteToHostException, is ConnectException -> "Нет соединения с flibusta.is. Проверьте доступ к сайту через эту сеть."
        is InterruptedIOException -> "Сайт flibusta.is не ответил вовремя. Повторите поиск."
        is SSLException -> "Не удалось установить защищённое соединение с flibusta.is. Проверьте дату и время на устройстве."
        is IOException, is IllegalStateException -> e.message ?: "Нет ответа от flibusta.is."
        else -> "Не удалось разобрать ответ flibusta.is (${e.javaClass.simpleName})."
    }

    private fun fetch(url: String): String {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Chtets/1.0 (OPDS)")
            .header("Accept", "application/atom+xml, application/xml;q=0.9, */*;q=0.5")
            .build()
        return client.newCall(req).execute().use { r ->
            when (r.code) {
                403, 451 -> error("Доступ к каталогу flibusta.is ограничен (HTTP ${r.code}).")
                429 -> error("Слишком много запросов к flibusta.is (HTTP 429). Повторите поиск позже.")
                !in 200..299 -> error("Каталог flibusta.is вернул ошибку HTTP ${r.code}.")
            }
            r.body?.string().orEmpty()
        }
    }

    suspend fun load(url: String, forceRefresh: Boolean = false): OpdsFeed = withContext(Dispatchers.IO) {
        val xml = fetch(url)
        if (!xml.trimStart().startsWith("<?xml") && !xml.contains("<feed")) {
            error("Вместо каталога OPDS получен другой ответ. Проверьте сайт в браузере.")
        }
        parse(xml, url)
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
