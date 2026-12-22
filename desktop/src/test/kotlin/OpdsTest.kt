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

class CatalogSearchTest {
    private val catalog = Opds.presets.single()
    private val empty = Opds.parse("<feed></feed>", catalog.url)

    @Test fun distinguishesFailuresAndEmptyResults() = kotlinx.coroutines.runBlocking {
        val cases = listOf(
            java.net.UnknownHostException() to "DNS",
            java.net.SocketTimeoutException() to "вовремя",
            javax.net.ssl.SSLHandshakeException("handshake") to "защищённое",
            IllegalStateException("HTTP 403") to "HTTP 403"
        )
        for ((failure, reason) in cases) {
            val thrown = assertFailsWith<java.io.IOException> {
                Opds.searchBooks(catalog, "Имя книги") { url ->
                    if ("searchType=authors" in url) empty else throw failure
                }
            }
            assertTrue(generateSequence<Throwable>(thrown) { it.cause }.any { it === failure })
            assertContains(thrown.message.orEmpty(), reason)
        }
        assertTrue(Opds.searchBooks(catalog, "Имя книги") { empty }.isEmpty())
    }

    @Test fun retainsResultsWhenAuthorSearchFails() = kotlinx.coroutines.runBlocking {
        val feed = Opds.parse("<feed><entry><title>Тест</title><author><name>Автор</name></author></entry></feed>", catalog.url)
        val results = Opds.searchBooks(catalog, "Тест") { url ->
            if ("searchType=authors" in url) throw java.net.SocketTimeoutException()
            feed
        }
        assertEquals("Тест", results.single().title)
    }

    @Test fun liveSearchWhenEnabled() {
        if (System.getenv("CHTETS_CHECK_CATALOG") != "1") return
        val results = kotlinx.coroutines.runBlocking { Opds.searchBooks(catalog, "Капитанская дочка") }
        check(results.isNotEmpty()) { "Пустая выдача OPDS" }
        println("OPDS search returned ${results.size} books")
    }
}
