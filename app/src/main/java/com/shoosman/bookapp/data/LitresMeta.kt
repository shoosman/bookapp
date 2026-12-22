package com.shoosman.bookapp.data

import com.shoosman.bookapp.net.Http
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

/** Описание книги с Литреса: жанры, цикл и номер тома, аннотация, обложка, тома цикла. */
object LitresMeta {

    class Art(
        val id: Long,
        val title: String,
        val authors: String,
        val pageUrl: String,
        val coverUrl: String,
        val genres: List<String>,
        val seriesId: Long,
        val seriesName: String,
        val seriesOrder: Float,
        val annotation: String,
        val isAudio: Boolean,
    )

    private const val API = "https://api.litres.ru/foundation/api"

    /** Служебные теги Литреса, которые жанрами не являются. */
    private val serviceTags = setOf("литрес авторы", "литрес: черновик", "черновик", "самиздат", "бестселлер", "новинка", "литрес")

    /** id книги из ссылки вида …/trinadcatyy-68829765/ */
    fun idFromUrl(url: String): Long? {
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return null
        if (host != "litres.ru" && !host.endsWith(".litres.ru") && host != "litres.com" && !host.endsWith(".litres.com")) return null
        return Regex("""-(\d{5,})/?(?:[?#].*)?$""").find(url)?.groupValues?.get(1)?.toLongOrNull()
    }

    fun art(id: Long): Art? {
        val json = get("$API/arts/$id") ?: return null
        val data = JSONObject(json).optJSONObject("payload")?.optJSONObject("data") ?: return null
        return parseArt(data, full = true)
    }

    /** Автозаполнение допускает только уверенное совпадение книги и тома. */
    fun lookup(title: String, author: String, url: String, index: Float): Art? {
        idFromUrl(url)?.let { return art(it) }
        if (title.isBlank() || title == "Без названия") return null
        val queries = linkedSetOf(title)
        val guessed = SeriesGuess.guess(title)
        if (guessed != null) queries.add(guessed.series + " " + SeriesGuess.format(guessed.index))
        else if (index > 0) queries.add(title + " " + SeriesGuess.format(index))
        val checked = hashSetOf<Long>()
        for (query in queries) {
            val id = CoverFinder.litresId(query, author) ?: continue
            if (!checked.add(id)) continue
            val candidate = art(id) ?: continue
            if (matches(title, author, index, candidate)) return candidate
        }
        return null
    }

    private val volume = Regex("""(?:^| )(?:том|книга|часть|т|кн) (\d+)(?: |$)""")
    internal fun matches(title: String, author: String, index: Float, art: Art): Boolean {
        val wanted = CoverFinder.norm(title)
        val found = CoverFinder.norm(art.title)
        if (wanted.isBlank() || found.isBlank()) return false
        val authorWords = CoverFinder.norm(author.substringBefore(',')).split(' ').filter { it.length > 1 }
        val candidates = CoverFinder.norm(art.authors).split(' ')
        if (authorWords.isNotEmpty() && authorWords.any { it !in candidates }) return false
        fun number(s: String) = volume.find(s)?.groupValues?.get(1)?.toFloatOrNull()
            ?: s.substringAfterLast(' ').toFloatOrNull()
        val wantNumber = SeriesGuess.guess(title)?.index ?: number(wanted) ?: index.takeIf { it > 0 }
        val foundNumber = SeriesGuess.guess(art.title)?.index ?: number(found) ?: art.seriesOrder.takeIf { it > 0 }
        if (index > 0 && art.seriesOrder > 0 && index != art.seriesOrder) return false
        if (wantNumber != null && foundNumber != null && wantNumber != foundNumber) return false
        if (wanted == found) return true
        if (authorWords.isEmpty()) return false
        fun stem(s: String) = volume.replace(s, " ").trim().replace(Regex(""" \d+$"""), "").trim()
        return stem(wanted) == stem(found) && (wantNumber ?: 1f) == (foundNumber ?: 1f)
    }

    /** Все тома цикла: один на номер, текст предпочтительнее аудио. */
    fun seriesArts(seriesId: Long): List<Art> {
        val out = ArrayList<Art>()
        var url: String? = "$API/series/$seriesId/arts?limit=100"
        var pages = 0
        while (url != null && pages < 5) {
            val json = JSONObject(get(url) ?: break)
            val payload = json.optJSONObject("payload") ?: break
            val data = payload.optJSONArray("data") ?: JSONArray()
            for (i in 0 until data.length()) data.optJSONObject(i)?.let { o -> parseArt(o, full = false)?.let { out.add(it) } }
            val next = payload.optJSONObject("pagination")?.optString("next_page")?.takeIf { it.isNotBlank() && it != "null" }
            url = next?.let { if (it.startsWith("http")) it else "https://api.litres.ru$it" }
            pages++
        }
        return out
            .groupBy { if (it.seriesOrder > 0f) it.seriesOrder.toString() else "t:" + CoverFinder.norm(it.title) }
            .map { (_, v) -> v.firstOrNull { !it.isAudio } ?: v.first() }
            .sortedWith(compareBy({ if (it.seriesOrder > 0f) it.seriesOrder else Float.MAX_VALUE }, { it.title }))
    }

    internal fun parseArt(o: JSONObject, full: Boolean): Art? {
        val id = o.optLong("id").takeIf { it > 0 } ?: return null
        val persons = o.optJSONArray("persons") ?: JSONArray()
        val authors = (0 until persons.length()).mapNotNull { persons.optJSONObject(it) }
            .filter { it.optString("role") == "author" }.map { it.optString("full_name") }.distinct().joinToString(", ")
        val genres = ArrayList<String>()
        o.optJSONArray("genres")?.let { a ->
            val list = (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            list.sortedByDescending { it.optBoolean("is_main") }.forEach { genres.add(it.optString("name")) }
        }
        o.optJSONArray("tags")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") }
                .filter { it.isNotBlank() && it.lowercase() !in serviceTags }
                .forEach { genres.add(it) }
        }
        val series = o.optJSONArray("series")?.optJSONObject(0)
        val annotation = if (full) {
            listOf("html_annotation", "html_annotation_litres", "annotation")
                .firstNotNullOfOrNull { key -> o.optString(key).takeIf { it.isNotBlank() && it != "null" } }
                ?.let { html -> Jsoup.parse(html.replace("</p>", "</p>\n")).wholeText().lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n\n") }
                .orEmpty()
        } else ""
        val type = o.optInt("art_type", -1)
        val url = o.optString("url").takeUnless { it.isBlank() || it == "null" } ?: "/$id/"
        return Art(
            id = id,
            title = o.optString("title"),
            authors = authors,
            pageUrl = if (url.startsWith("http")) url else "https://www.litres.ru$url",
            coverUrl = "https://cdn.litres.ru/pub/c/cover_415/$id.jpg",
            genres = genres.map { g -> g.replaceFirstChar { it.uppercase() } }.distinct().take(10),
            seriesId = series?.optLong("id") ?: 0L,
            seriesName = series?.optString("name").orEmpty().takeIf { it != "null" }.orEmpty(),
            seriesOrder = series?.optDouble("art_order", 0.0)?.takeIf { !it.isNaN() }?.toFloat() ?: 0f,
            annotation = annotation,
            isAudio = type == 1 || url.contains("/audiobook/"),
        )
    }

    private fun get(url: String): String? {
        val req = Request.Builder().url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) Chrome/126.0 Mobile Safari/537.36")
            .header("Accept", "application/json")
            .build()
        // Ошибки сети пробрасываем — чтобы отличать «не нашлось» от «не получилось»
        return Http.client.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }
}
