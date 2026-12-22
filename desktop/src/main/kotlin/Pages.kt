import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.text.ParaKind
import com.shoosman.bookapp.text.Paragraph
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.ceil

internal val Paragraph.heading get() = kind == ParaKind.TITLE || kind == ParaKind.SUBTITLE

internal fun Paragraph.readerStyle(size: Int) = TextStyle(
    fontFamily = FontFamily.Serif,
    fontWeight = if (heading) FontWeight.Bold else FontWeight.Normal,
    fontSize = (if (heading) size + 5 else size).sp,
    lineHeight = (size * 1.56f).sp
)

internal fun TextMeasurer.wrap(p: Paragraph, size: Int, width: Int) =
    measure(p.text, p.readerStyle(size), constraints = Constraints.fixedWidth(width))

// Offsets are UTF-16 indices, just like bookmarks and search results.
internal data class Fragment(val paragraph: Int, val from: Int, val until: Int, val gap: Int)
internal class BookPage(val start: Int, val parts: List<Fragment>)

internal fun List<BookPage>.pageAt(position: Int): Int {
    val index = binarySearchBy(position) { it.start }
    return if (index >= 0) index else (-index - 2).coerceAtLeast(0)
}

internal class Lines(val starts: IntArray, val bottoms: IntArray)

internal fun TextMeasurer.lines(p: Paragraph, size: Int, width: Int): Lines {
    val layout = wrap(p, size, width)
    return Lines(
        IntArray(layout.lineCount) { layout.getLineStart(it) },
        IntArray(layout.lineCount) { ceil(layout.getLineBottom(it)).toInt() }
            .also { it[it.lastIndex] = layout.size.height }
    )
}

internal suspend fun paginate(
    book: BookContent, height: Int, gap: Int, headingGap: Int,
    measure: (Paragraph) -> Lines
): List<BookPage> {
    val pages = ArrayList<BookPage>()
    var parts = ArrayList<Fragment>()
    var used = 0
    fun finish() {
        val first = parts.firstOrNull() ?: return
        pages.add(BookPage(book.paragraphs[first.paragraph].start + first.from, parts))
        parts = ArrayList()
        used = 0
    }
    for ((i, p) in book.paragraphs.withIndex()) {
        currentCoroutineContext().ensureActive()
        val lines = measure(p)
        var first = 0
        while (first < lines.starts.size) {
            val space = if (parts.isEmpty()) 0 else gap + if (p.heading) headingGap else 0
            val top = lines.bottoms.getOrNull(first - 1) ?: 0
            val room = height - used - space
            // Leave room for the first line of text after a heading.
            if (parts.isNotEmpty() && p.heading && i < book.paragraphs.lastIndex &&
                lines.bottoms.last() + gap + lines.bottoms.first() > room) {
                finish()
                continue
            }
            var end = first
            while (end < lines.starts.size && lines.bottoms[end] - top <= room) end++
            if (end == first) {
                if (parts.isNotEmpty()) {
                    finish()
                    continue
                }
                end++ // Even a viewport shorter than one line must make progress.
            }
            parts.add(Fragment(i, lines.starts[first], lines.starts.getOrNull(end) ?: p.text.length, space))
            used += space + lines.bottoms[end - 1] - top
            first = end
            if (first < lines.starts.size) finish()
        }
    }
    finish()
    return pages
}

// Ignore inertial events until the trackpad gesture ends.
internal class PageGesture {
    private var last: Long? = null
    private var delta = 0f
    private var turned = false

    fun scroll(now: Long, amount: Float): Int {
        if (last == null || now - last!! > 180) {
            turned = false
            delta = 0f
        }
        last = now
        if (turned) return 0
        delta += amount
        if (kotlin.math.abs(delta) < 0.6f) return 0
        turned = true
        return if (delta > 0) 1 else -1
    }
}
