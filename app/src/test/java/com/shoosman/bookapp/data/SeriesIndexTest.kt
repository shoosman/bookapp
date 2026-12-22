package com.shoosman.bookapp.data

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class SeriesIndexTest {
    private fun book(id: Long, title: String, name: String = "", n: Int = 0, author: String = "Иван Орлов") =
        BookEntity(id = id, title = title, author = author, dir = "books", series = name, seriesIndex = n.toFloat())

    @Test fun orderCaseCopiesAndDifferentAuthors() {
        val one = book(1, "Остров. Том 1", "остров", 1, "Орлов Иван")
        val two = book(2, "Остров. Том 2", "Остров", 2)
        val three = book(3, "Остров. Том 3", "Остров", 3)
        val full = three.copy(id = 4, textPath = "text", audioTotalMs = 100L)
        val other = one.copy(id = 5, author = "Пётр Орлов")
        val index = SeriesIndex(listOf(two, one, three, other, full, one.copy(id = 8, deleted = true)))
        val rows = index[one]!!.rows
        assertEquals(listOf(1L, 2L, 4L), rows.map { it.book.id })
        assertEquals(2, rows.last().copies.size)
        assertNotSame(index[one], index[other])
        assertSame(index[full], index[three])
        assertEquals(4, volumeRows(listOf(one, two, three, three.copy(title = "Другой текст"))).size)
    }

    @Test fun inferredFirstAndExplicitAssignment() {
        val one = book(1, "Маяк")
        val two = book(2, "Маяк — ТОМ 2")
        val extra = book(3, "Заря", "Маяк", 3, "Анна Белова")
        val key = SeriesIndex(listOf(one, two))[two]!!.key
        val cycle = SeriesIndex(listOf(one, two, extra), mapOf(extra.uid to key))[two]!!
        assertEquals(listOf(1f, 2f, 3f), cycle.rows.map { it.book.seriesIndex })
        assertEquals("", one.series)
        assertNull(SeriesIndex(listOf(one, two), mapOf(two.uid to "!"))[two])
    }

    @Test fun differentTitlesInOneSeries() {
        val input = listOf("Орканутый", "Эльфанутый", "Вампанутый", "Имбанутый", "Баганутый")
            .mapIndexed { i, t -> book(i.toLong(), "$t. Том ${i+1}", if (i == 4) t else "Имбанутый", i+1, "Дмитрий Ра") }
        val index = SeriesIndex(input)
        assertEquals(5, index[input.last()]!!.rows.size)
        assertEquals("Это мы не проходили…", index[input.first()]!!.name)
        val edited = input.last().copy(series = "Свой цикл")
        assertEquals("Свой цикл", SeriesIndex(listOf(edited))[edited]!!.name)
    }

    @Test fun authorTodayWithoutCover() {
        val doc = Jsoup.parse("""<h1>Парус. Том 2</h1><div class="book-meta-panel">
            <div class="book-authors"><a>Иван Орлов</a></div>
            <div>Цикл <a href="/work/series/42">Море</a> #2</div>
            <div class="book-genres"><a>Фэнтези</a></div></div>
            <div class="annotation"><div class="rich-content">Путешествие.</div></div>""", "https://author.today/work/456")
        val art = AuthorTodayMeta.parse(doc)!!
        val b = book(1, art.title).copy(coverPath = "old", notes = "Моё", readPos = 234)
        assertEquals(b.copy(annotation = "Путешествие.", series = "Море", seriesIndex = 2f,
            sourceUrl = "https://author.today/work/456", genres = "Фэнтези"), b.fillMissing(art))
        assertFalse(LitresMeta.matches("Парус. Том 3", b.author, 3f, art))
        assertNull(AuthorTodayMeta.workUrl("https://example.org/work/456"))
        val page = Jsoup.parse("""<a href="/work/456">Парус. Том 2</a>""", "https://author.today/")
        assertEquals(listOf(art.pageUrl), AuthorTodayMeta.candidates(page, b.title))
    }

    @Test fun mobileCatalogFindsTitleNextToCover() {
        val page = Jsoup.parse("""<div class="work-row"><a href="/work/321"><img></a>
            <h4 class="work-title">Маяк. Том 2</h4></div>
            <a href="/work/777" class="work-row"><h4 class="work-title">Маяк. Том 3</h4><div>Иван Орлов</div></a>""",
            "https://author.today/search")
        assertEquals("https://author.today/work/321", AuthorTodayMeta.candidates(page, "Маяк. Том 2").first())
        val doc = Jsoup.parse("""<div class="work-header-content">
            <h1 class="card-title">Маяк. Том 2</h1>
            <div class="card-author"><span itemprop="author"><meta itemprop="name"><a href="/u/test/works">Иван Орлов</a></span></div>
            <a href="/work/genre/adventure">Приключения</a>
            <div><a href="/work/series/12">Маяк</a><span>#2</span></div></div>
            <div class="card-description"><div class="rich-content rich-text-content">Аннотация</div></div>""",
            "https://author.today/work/321")
        val art = AuthorTodayMeta.parse(doc)!!
        assertEquals("Иван Орлов", art.authors)
        assertEquals("Аннотация", art.annotation)
        assertEquals(listOf("Приключения"), art.genres)
        assertTrue(LitresMeta.matches("Маяк. Том 2", "Орлов Иван", 2f, art))
    }

    @Test fun liveAuthorWhenEnabled() {
        if (System.getenv("CHTETS_CHECK_LITRES") != "1") return
        val b = book(1, "Баганутый. Том 5", author = "Дмитрий Ра")
        fun verify(art: LitresMeta.Art?, method: String) {
            check(art != null) { "$method no match" }
            println("Author.Today $method annotation=${art.annotation.length} genres=${art.genres.size} cover=${art.coverUrl.isNotBlank()} order=${art.seriesOrder}")
            check(art.annotation.isNotBlank() && art.seriesOrder == 5f &&
                BookSearch.normalize(art.seriesName) == "это мы не проходили") {
                "$method annotation=${art.annotation.length} author=${art.authors} series=${art.seriesName} #${art.seriesOrder}"
            }
        }
        verify(AuthorTodayMeta.lookup(b.copy(sourceUrl = "https://author.today/work/142648")), "direct")
        verify(AuthorTodayMeta.lookup(b), "search")
    }
}
