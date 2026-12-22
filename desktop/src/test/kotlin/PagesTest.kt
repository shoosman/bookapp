import com.shoosman.bookapp.text.*
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class PagesTest {
    private val book = BookContent(listOf(
        Paragraph(ParaKind.TEXT, "0123456789abcdefghij", 0),
        Paragraph(ParaKind.TITLE, "Глава", 21),
        Paragraph(ParaKind.TEXT, "Привет, мир!", 27)
    ), emptyList())

    private fun pages(height: Int) = runBlocking {
        paginate(book, height, 2, 1) { p ->
            val starts = p.text.indices.step(5).toList().toIntArray()
            Lines(starts, IntArray(starts.size) { (it + 1) * 10 })
        }
    }

    @Test fun noTextLostOrDuplicated() {
        for (height in listOf(1, 10, 21, 33, 54, 100)) {
            val result = pages(height)
            val parts = result.flatMap { it.parts }
            for ((i, p) in book.paragraphs.withIndex()) {
                assertEquals(p.text, parts.filter { it.paragraph == i }
                    .joinToString("") { p.text.substring(it.from, it.until) })
            }
            result.forEachIndexed { i, page ->
                assertEquals(i, result.pageAt(page.start))
                assertEquals(0, page.parts.first().gap)
                assertTrue(page.parts.isNotEmpty())
            }
            assertEquals(result.lastIndex, result.pageAt(book.totalChars))
        }
    }

    @Test fun keepLocationInsideParagraphAcrossResize() {
        assertEquals(10, pages(20)[pages(20).pageAt(17)].start)
        assertEquals(15, pages(30)[pages(30).pageAt(17)].start)
        assertEquals(0, pages(100).pageAt(17))
        assertEquals(1, pages(54).pageAt(21))
        assertEquals(1, pages(54).pageAt(27))
    }

    @Test fun aTrackpadFlickTurnsJustOnePage() {
        val gesture = PageGesture()
        assertEquals(0, gesture.scroll(0, 0.1f))
        assertEquals(1, gesture.scroll(12, 0.8f))
        for (i in 2L..100) assertEquals(0, gesture.scroll(i * 12, 1f))
        assertEquals(-1, gesture.scroll(1500, -1f))
    }
}
