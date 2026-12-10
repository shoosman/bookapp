package com.shoosman.bookapp.data

import com.shoosman.bookapp.net.Http
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** HTML-поиск по flibusta.su, отличному от OPDS на flibusta.is. */
object FlibustaSu {
    private const val BASE = "https://flibusta.su/"
    private val http by lazy { Http.client.newBuilder().callTimeout(15, TimeUnit.SECONDS).build() }

    private fun fetch(url: String): Document {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 16; Mobile) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            .header("Accept", "text/html,application/xhtml+xml").build()
        return http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) error("Флибуста.su ответила ${r.code}")
            if (r.header("Content-Type").orEmpty().let { it.isNotBlank() && !it.contains("html", true) })
                error("Не HTML-страница")
            Jsoup.parse(r.body?.string().orEmpty(), url)
        }
    }

    private fun siteUrl(base: String, path: String): String? =
        runCatching { URL(URL(base), path).toString() }.getOrNull()?.takeIf {
            runCatching { val u = URL(it); u.protocol == "https" && u.host.removePrefix("www.") == "flibusta.su" }
                .getOrDefault(false)
        }

    private fun searchUrl(home: Document, query: String): String {
        val form = home.selectFirst("form[action*=booksearch]")
            ?: error("На Флибусте.su не найдена поисковая форма")
        val field = form.select("input[name]").firstOrNull {
            it.attr("placeholder").contains("поиск", true)
        } ?: form.select("input[name]").firstOrNull {
            it.attr("type").let { type -> type.isBlank() || type == "text" || type == "search" }
        } ?: error("На Флибусте.su не найдено поле поиска")
        val action = siteUrl(BASE, form.attr("action")) ?: error("Недопустимый адрес формы поиска")
        val params = mutableListOf(field.attr("name") to query)
        form.select("input[type=hidden][name]").forEach {
            params.add(it.attr("name") to it.attr("value"))
        }
        val encoded = params.joinToString("&") { (k, v) ->
            URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8")
        }
        return action + (if ('?' in action) "&" else "?") + encoded
    }

    private fun cardFor(link: Element): Element {
        var node = link
        repeat(5) {
            val parent = node.parent() ?: return node
            node = parent
            if (node.selectFirst("a[href*=/author/]") != null ||
                node.text().contains("Слушать бесплатно", true) ||
                node.text().contains("Читать бесплатно", true)) return node
        }
        return node
    }

    private fun entries(document: Document, query: String): List<OpdsEntry> {
        val out = LinkedHashMap<String, OpdsEntry>()
        for (link in document.select("a[href*=/book/]")) {
            val url = siteUrl(document.baseUri(), link.attr("href")) ?: continue
            if (!URL(url).path.matches(Regex("""/book/\d+[^/]*(?:/)?"""))) continue
            val card = cardFor(link)
            val title = link.text().trim().ifBlank {
                card.selectFirst("h2, h3, h4")?.text()?.trim().orEmpty()
            }
            if (title.length !in 3..180 ||
                title.equals("Слушать бесплатно", true) ||
                title.equals("Читать бесплатно", true) ||
                title.equals("Читать онлайн", true)) continue
            val author = card.selectFirst("a[href*=/author/]")?.text()?.trim().orEmpty()
            if (!BookSearch.matches(query, title, author)) continue
            val isAudio = card.text().contains("Слушать бесплатно", true) ||
                card.text().contains("Аудиокнига", true)
            val image = card.selectFirst("img[data-src], img[src]")
            val cover = image?.let {
                siteUrl(document.baseUri(), it.attr("data-src").ifBlank { it.attr("src") })
            }
            val key = url.substringBefore('?')
            out.putIfAbsent(key, OpdsEntry(
                id = "flibusta-su:$key",
                title = title,
                authors = listOf(author).filter { it.isNotBlank() },
                summary = "Флибуста.su. Скачать файл можно со страницы книги во встроенном браузере.",
                coverUrl = cover,
                navUrl = null,
                genres = if (isAudio) listOf("Аудиокнига", "Флибуста.su") else listOf("Флибуста.su"),
                series = "",
                seriesIndex = 0f,
                isBook = true,
                related = emptyList(),
            ))
            if (out.size >= 80) break
        }
        return out.values.toList()
    }

    suspend fun search(query: String): List<OpdsEntry> = withContext(Dispatchers.IO) {
        try {
            val home = fetch(BASE)
            entries(fetch(searchUrl(home, query)), query)
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
    }

    fun page(entry: OpdsEntry): String? = entry.id
        .takeIf { it.startsWith("flibusta-su:https://flibusta.su/book/") }
        ?.removePrefix("flibusta-su:")
}
