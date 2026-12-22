import com.shoosman.bookapp.data.Opds
import kotlin.test.*

class OpdsTest {
    @Test fun onlyIs() {
        val c = Opds.presets.single()
        assertEquals("https://flibusta.is/opds", c.url)
        val query = Opds.searchUrl(Opds.searchTemplate(c), "Дмитрий Ра", authors = true)
        assertTrue(query.startsWith("https://flibusta.is/opds/search?searchType=authors&searchTerm="))
        assertFalse(Opds.allowed("https://flibusta.is.example.com/book"))
        assertFalse(Opds.allowed("https://flibusta.is@flibusta.su/book"))
        val feed = Opds.parse("""<feed>
            <link rel="next" href="https://flibusta.su/"/>
            <entry><title>Пример</title>
            <link rel="http://opds-spec.org/acquisition" type="application/fb2+zip" href="/b/5/fb2"/>
            <link rel="enclosure" type="audio/mpeg" href="http://flibusta.is/b/5.mp3"/>
            <link rel="enclosure" type="audio/mpeg" href="//flibusta.su/other.mp3"/>
            <link rel="related" type="application/atom+xml" href="https://flibusta.su/book"/>
            </entry></feed>""", c.url)
        assertNull(feed.nextUrl)
        assertEquals(listOf("https://flibusta.is/b/5/fb2", "https://flibusta.is/b/5.mp3"),
            feed.entries.single().downloads.map { it.second })
        assertTrue(feed.entries.single().related.isEmpty())
    }
}
