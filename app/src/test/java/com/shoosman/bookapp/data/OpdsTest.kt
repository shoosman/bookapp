package com.shoosman.bookapp.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class OpdsTest {
    private val catalog = Opds.presets.single()
    private val book = OpdsEntry("1", "Книга", listOf("Иван Первый"), "", null, null,
        emptyList(), "", 0f, true, emptyList(), listOf("fb2" to "a"))
    private val link = catalog.url + "/author/1"
    private val author = book.copy(title = "Первый Иван", isBook = false, navUrl = link)
    private fun feed(entry: OpdsEntry) = OpdsFeed("", listOf(entry), null)

    @Test fun siteAndCatalogAreSeparate() {
        assertEquals("https://flibusta.is/", Opds.WEBSITE)
        assertEquals("https://flibusta.is/opds", catalog.url)
        assertFalse(Opds.allowed("https://flibusta.is.example.org/opds"))
    }

    @Test fun firstResultDoesNotWaitForAuthors() = runBlocking {
        withTimeout(4000) {
            val first = CompletableDeferred<List<OpdsEntry>>()
            val release = CompletableDeferred<Unit>()
            var authorRequests = 0
            val results = async {
                Opds.search(catalog, "Иван Первый", { url ->
                    when {
                        "searchType=books" in url -> feed(book)
                        "searchType=authors" in url -> feed(author)
                        url == link -> {
                            authorRequests++
                            release.await()
                            feed(book.copy(downloads = listOf("epub" to "b")))
                        }
                        else -> error("Unexpected URL")
                    }
                }) { first.complete(it) }
            }
            assertEquals(listOf(book), first.await())
            assertFalse(results.isCompleted)
            release.complete(Unit)
            assertEquals(setOf("a", "b"), results.await().single().downloads.map { it.second }.toSet())
            assertEquals(1, authorRequests)
        }
    }

    @Test fun cancellingSearchStopsPendingRequests() = runBlocking {
        withTimeout(4000) {
            val started = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Unit>()
            val job = async {
                Opds.search(catalog, "Запрос", {
                    try {
                        started.complete(Unit)
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }) { fail("Unexpected results after cancellation") }
            }
            started.await()
            job.cancelAndJoin()
            assertTrue(stopped.isCompleted)
        }
    }

    @Test fun slowOrUnavailableNextPageKeepsFirstPage() = runBlocking {
        val batch = Opds.search(catalog, "Книга", { url ->
            if ("searchType=books" in url) feed(book).copy(nextUrl = catalog.url + "/next")
            else throw java.io.IOException()
        }) {}
        assertEquals(listOf(book), batch)
    }
}
