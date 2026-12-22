package com.shoosman.bookapp.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import com.shoosman.bookapp.data.AppSettings
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.text.ParaKind

/** Кусок абзаца на странице: символы [from, to). [hyphen] — слово переносится на следующую страницу. */
class Slice(val para: Int, val from: Int, val to: Int, val hyphen: Boolean) {
    // Граница в книге сохраняется точно. Концевой перевод строки на разрыве
    // не должен добавлять пустую строку в отдельно отрисованный фрагмент.
    fun displayText(source: String): String {
        val raw = source.substring(from, to)
        return when {
            hyphen -> "$raw-"
            to == source.length -> raw
            else -> raw.removeSuffix("\n").removeSuffix("\r").trimEnd(' ', '\t')
        }
    }
}

class Page(val slices: List<Slice>)

/**
 * Разрешаем автоматические переносы внутри страницы, но не между страницами.
 * Если строка закончилась внутри слова, начало слова остаётся за границей
 * фрагмента. Пробел перед ним сохраняется в исходном диапазоне.
 */
internal fun pageBoundary(text: String, from: Int, lineEnd: Int): Int {
    if (lineEnd <= from || lineEnd >= text.length || text[lineEnd].isWhitespace()) return lineEnd
    var end = lineEnd
    while (end > from && !text[end - 1].isWhitespace()) end--
    return end
}

/**
 * Раскладывает текст книги по страницам заданного размера.
 *
 * Книга делится на разделы (главы, длинные главы — на куски по [CHUNK] абзацев),
 * и страницы считаются по одному разделу, когда он понадобится. Так даже огромная
 * книга открывается сразу, а не после разметки всего текста.
 */
class Paginator(
    private val c: BookContent,
    private val s: AppSettings,
    private val widthPx: Int,
    private val heightPx: Int,
    private val density: Density,
    private val measurer: TextMeasurer,
) {
    val sections: List<IntRange> = buildSections()
    private val cache = HashMap<Int, List<Page>>()

    private fun buildSections(): List<IntRange> {
        val n = c.paragraphs.size
        if (n == 0) return listOf(0 until 0)
        val starts = sortedSetOf(0)
        c.chapters.forEach { if (it.paragraph in 0 until n) starts.add(it.paragraph) }
        val list = starts.toList()
        val result = ArrayList<IntRange>()
        for (i in list.indices) {
            val from = list[i]
            val to = if (i + 1 < list.size) list[i + 1] else n
            var a = from
            while (a < to) {
                val b = minOf(a + CHUNK, to)
                result.add(a until b)
                a = b
            }
        }
        return result
    }

    fun sectionOfParagraph(para: Int): Int {
        var lo = 0
        var hi = sections.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (sections[mid].first <= para) lo = mid else hi = mid - 1
        }
        return lo
    }

    @Synchronized
    fun pages(section: Int): List<Page> = cache.getOrPut(section) { layout(sections[section]) }

    /** Раздел и страница, на которой находится символ [char]. */
    fun locate(char: Int): Pair<Int, Int> {
        val para = c.paragraphAt(char)
        val section = sectionOfParagraph(para)
        val offset = char - (c.paragraphs.getOrNull(para)?.start ?: 0)
        val pages = pages(section)
        var index = 0
        for (i in pages.indices) {
            val first = pages[i].slices.firstOrNull() ?: continue
            if (first.para < para || (first.para == para && first.from <= offset)) index = i else break
        }
        return section to index
    }

    fun startChar(page: Page): Int {
        val first = page.slices.firstOrNull() ?: return 0
        return c.paragraphs[first.para].start + first.from
    }

    fun endChar(page: Page): Int {
        val last = page.slices.lastOrNull() ?: return 0
        return c.paragraphs[last.para].start + last.to
    }

    private fun layout(range: IntRange): List<Page> {
        val pages = ArrayList<Page>()
        var current = ArrayList<Slice>()
        var used = 0

        fun flush() {
            if (current.isNotEmpty()) {
                pages.add(Page(current))
                current = ArrayList()
                used = 0
            }
        }

        with(density) {
            for (pi in range) {
                val p = c.paragraphs[pi]
                val text = p.text
                var from = 0
                while (from < text.length) {
                    val look = paraLook(p.kind, s, Color.Unspecified, continuation = from > 0)
                    // Modifier.padding округляет каждый отступ по отдельности.
                    val top = look.top.roundToPx()
                    val bottom = look.bottom.roundToPx()
                    val width = (widthPx - look.start.roundToPx()).coerceAtLeast(1)
                    val constraints = Constraints.fixedWidth(width)
                    val space = heightPx - used - top
                    if (space <= 0 && current.isNotEmpty()) {
                        flush()
                        continue
                    }
                    val full = measurer.measure(text.substring(from), look.style, constraints = constraints)
                    if (full.size.height <= space) {
                        current.add(Slice(pi, from, text.length, false))
                        // Нижний отступ нужен лишь между двумя абзацами.
                        used += top + full.size.height + bottom
                        if (used >= heightPx) flush()
                        break
                    }

                    val heading = p.kind == ParaKind.TITLE || p.kind == ParaKind.SUBTITLE
                    if (heading && current.isNotEmpty()) {
                        flush()
                        continue
                    }

                    // LineBreak.Paragraph может изменить переносы при обрезке
                    // абзаца. Границы исходных строк дают лишь кандидатов.
                    var lines = 0
                    while (lines < full.lineCount && full.getLineBottom(lines) <= space) lines++
                    lines = minOf(lines, full.lineCount - 1)
                    var fitted: Slice? = null
                    while (lines > 0) {
                        val proposed = from + full.getLineStart(lines)
                        val boundary = pageBoundary(text, from, proposed)
                        // Если первое слово не помещается в остаток страницы,
                        // сначала переносим весь абзац. Делить допустимо лишь
                        // непрерывную последовательность длиннее целой страницы.
                        if (boundary == from && current.isNotEmpty()) break
                        val end = if (boundary == from) proposed else boundary
                        if (end > from && end < text.length) {
                            val hyphen = boundary == from && text[end - 1].isLetter() && text[end].isLetter()
                            val candidate = Slice(pi, from, end, hyphen)
                            val result = measurer.measure(
                                candidate.displayText(text), look.style, constraints = constraints,
                            )
                            if (result.size.height <= space) {
                                if (current.isEmpty() || result.lineCount > 1 || full.lineCount <= 2) {
                                    fitted = candidate
                                }
                                break
                            }
                        }
                        lines--
                    }

                    if (fitted == null && current.isNotEmpty()) {
                        flush()
                        continue
                    }
                    // На экстремально низком экране должна остаться хотя бы
                    // одна исходная строка. Не разрезаем её по кодовым единицам.
                    val slice = fitted ?: Slice(pi, from, text.length.coerceAtMost(
                        from + full.getLineEnd(0).coerceAtLeast(Character.charCount(text.codePointAt(from))),
                    ), false)
                    current.add(slice)
                    flush()
                    from = slice.to
                }
            }
        }
        flush()
        if (pages.isEmpty()) pages.add(Page(emptyList()))
        return pages
    }

    companion object {
        private const val CHUNK = 120
    }
}
