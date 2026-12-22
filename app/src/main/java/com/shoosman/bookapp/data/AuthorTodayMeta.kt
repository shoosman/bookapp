package com.shoosman.bookapp.data

import com.shoosman.bookapp.net.Http
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.util.concurrent.TimeUnit

/** Для поиска нужны только открытые страницы и карточки произведений. */
internal object AuthorTodayMeta {
    private const val base = "https://author.today"
    private val workPath = Regex("""/work/(\d+)/?""")
    private val client by lazy { Http.client.newBuilder().callTimeout(12, TimeUnit.SECONDS).build() }

    internal fun workUrl(raw: String): String? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.host !in setOf("www.author.today", "author.today")) return null
        val id = workPath.matchEntire(url.encodedPath)?.groupValues?.get(1) ?: return null
        return "$base/work/$id"
    }

    private fun page(url: String): Document? {
        val request = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
            .header("Accept-Language", "ru-RU,ru;q=0.9").build()
        return client.newCall(request).execute().use { r ->
            if (r.code == 404) return null
            check(r.isSuccessful) { "Author.Today HTTP ${r.code}" }
            val body = r.body ?: return null
            Jsoup.parse(body.byteStream(), "UTF-8", url)
        }
    }

    internal fun candidates(doc: Document, title: String): List<String> {
        val key = BookSearch.normalize(title)
        val stem = SeriesGuess.guess(title)?.series?.let(BookSearch::normalize) ?: key
        return doc.select("a[href*=/work/]").mapNotNull { a ->
            val href = workUrl(a.absUrl("href")) ?: return@mapNotNull null
            val label = BookSearch.normalize(a.text().ifBlank { a.attr("title") })
            when {
                key == label -> 0 to href
                label.isNotEmpty() && label.startsWith("$stem ") -> 1 to href
                label == stem -> 2 to href
                else -> null
            }
        }.sortedBy { it.first }.map { it.second }.distinct().take(3)
    }

    internal fun parse(doc: Document): LitresMeta.Art? {
        val url = workUrl(doc.location()) ?: return null
        val info = LinkImport.information(doc, "author.today")
        val title = doc.selectFirst("h1")?.text()?.trim().orEmpty().ifBlank { info.title }
        if (title.isBlank()) return null
        val panel = doc.selectFirst(".book-meta-panel, .book-meta, [itemtype*=schema.org/Book]") ?: doc
        val authors = panel.select(".book-authors a, [itemprop=author] [itemprop=name], a[itemprop=author]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct().joinToString(", ").ifBlank { info.author }
        val link = doc.selectFirst("a[href^=/work/series/], a[href^=/series/], a[href*=/work/series/]")
        val series = link?.text()?.substringBefore('#')?.trim().orEmpty()
        val order = Regex("""[#№]\s*(\d+(?:[.,]\d+)?)""").find(link?.parent()?.text().orEmpty())
            ?.groupValues?.get(1)?.replace(',', '.')?.toFloatOrNull() ?: SeriesGuess.guess(title)?.index ?: 0f
        val genres = panel.select("[itemprop=genre], .book-genres a, .book-genre a, .book-meta-panel a[href*=/work/genre/]")
            .map { it.text().trim() }.filter { it.isNotBlank() }.distinct().take(8)
        val annotation = doc.selectFirst(".annotation .rich-content, #annotation .rich-content, .book-annotation, [itemprop=description]:not(meta)")
            ?.text()?.trim().orEmpty().ifBlank { info.annotation }.take(4000)
        val cover = (listOf(info.coverUrl) + doc.select("img[src*=cm.author.today]").map { it.absUrl("src") })
            .firstOrNull { it.toHttpUrlOrNull()?.let { u -> u.isHttps && u.host == "cm.author.today" } == true }.orEmpty()
        return LitresMeta.Art(0, title, authors, url, cover, genres, 0, series, order, annotation, false)
    }

    fun lookup(book: BookEntity): LitresMeta.Art? {
        if (book.title.isBlank() || book.title == "Без названия") return null
        val direct = workUrl(book.sourceUrl)
        val urls = if (direct != null) listOf(direct) else {
            val url = "$base/search".toHttpUrl().newBuilder()
                .addQueryParameter("category", "works").addQueryParameter("q", book.title.trim()).build()
            candidates(page(url.toString()) ?: return null, book.title)
        }
        for (url in urls) {
            val art = parse(page(url) ?: continue) ?: continue
            if (LitresMeta.matches(book.title, book.author, book.seriesIndex, art)) return art
        }
        return null
    }
}
