package com.shoosman.bookapp.ui.reader

import com.shoosman.bookapp.text.BookContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import java.util.Locale

/** Позиция найденной фразы в общей нумерации символов книги. */
data class ReaderSearchResult(
    val charPos: Int,
    val length: Int,
    val excerpt: String,
    val chapter: String,
)

/** Поиск без загрузки всей книги в одну гигантскую строку. */
object ReaderSearch {
    private fun normalized(s: String) = s.lowercase(Locale.ROOT).replace('ё', 'е')

    fun find(content: BookContent, input: String, limit: Int = 500): List<ReaderSearchResult> {
        val query = normalized(input.trim())
        if (query.length < 2) return emptyList()
        val out = ArrayList<ReaderSearchResult>()
        var chapter = ""
        var nextChapter = 0

        for (paragraph in content.paragraphs) {
            while (nextChapter < content.chapters.size &&
                content.chapters[nextChapter].start <= paragraph.start
            ) {
                chapter = content.chapters[nextChapter].title
                nextChapter++
            }
            val text = paragraph.text
            val haystack = normalized(text)
            var cursor = 0
            while (cursor < haystack.length) {
                val at = haystack.indexOf(query, cursor)
                if (at < 0) break
                val from = (at - 45).coerceAtLeast(0)
                val to = (at + query.length + 70).coerceAtMost(text.length)
                val excerpt = buildString {
                    if (from > 0) append('…')
                    append(text.substring(from, to).replace(Regex("""\s+"""), " "))
                    if (to < text.length) append('…')
                }
                out.add(ReaderSearchResult(
                    charPos = paragraph.start + at,
                    length = query.length,
                    excerpt = excerpt,
                    chapter = chapter,
                ))
                if (out.size >= limit) return out
                cursor = at + query.length.coerceAtLeast(1)
            }
        }
        return out
    }
}

/** Подсветка найденного совпадения без изменения исходного текста или разметки. */
fun searchHighlighted(
    text: String,
    globalStart: Int,
    target: ReaderSearchResult?,
    highlightColor: Color,
): AnnotatedString {
    if (target == null) return AnnotatedString(text)
    val from = (target.charPos - globalStart).coerceAtLeast(0)
    val to = (target.charPos + target.length - globalStart).coerceAtMost(text.length)
    if (from >= to) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(background = highlightColor), from, to)
    }
}
