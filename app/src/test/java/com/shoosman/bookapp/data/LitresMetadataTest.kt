package com.shoosman.bookapp.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LitresMetadataTest {
    private val art = LitresMeta.parseArt(JSONObject("""{
        "id":123456, "title":"История. Том 2", "html_annotation":null,
        "html_annotation_litres":"<p>Описание</p>", "genres":[{"name":"фэнтези"}],
        "persons":[{"role":"author","full_name":"Иван Петров"}],
        "series":[{"name":"История","art_order":2}], "url":"/book/example-123456/"
    }"""), true)!!

    @Test fun matchesBookAndVolume() {
        assertTrue(LitresMeta.matches("История. Книга 2", "Петров Иван", 2f, art))
        assertTrue(LitresMeta.matches("История 2", "Иван Петров", 0f, art))
        assertFalse(LitresMeta.matches("История. Том 1", "Иван Петров", 1f, art))
        assertFalse(LitresMeta.matches("История. Том 2", "Мария Сидорова", 2f, art))
        assertFalse(LitresMeta.matches("История", "Иван Петров", 0f, art))
        assertNull(LitresMeta.idFromUrl("https://example.org/litres.ru/test-123456/"))
        assertEquals(123456L, LitresMeta.idFromUrl(art.pageUrl))
    }

    @Test fun fillsEvenWithLocalCoverAndPreservesProgress() {
        val b = BookEntity(title = art.title, author = "", dir = "books", coverPath = "cover.img",
            readPos = 42, audioGlobalMs = 800L, rating = 5, notes = "Заметка")
        val n = b.fillMissing(art)
        assertEquals(b.copy(author = "Иван Петров", annotation = "Описание", genres = "Фэнтези",
            series = "История", seriesIndex = 2f, sourceUrl = art.pageUrl), n)
        assertEquals(n, n.fillMissing(art))
    }

    @Test fun preservesEditsAndUnrelatedSeries() {
        val edited = BookEntity(title = art.title, author = "Петров Иван", dir = "books",
            sourceUrl = "https://example.org", series = "Другой цикл", genres = "Приключения",
            annotation = "Моё описание")
        assertEquals(edited, edited.fillMissing(art))
    }

    @Test fun liveWhenEnabled() {
        if (System.getenv("CHTETS_CHECK_LITRES") != "1") return
        val found = LitresMeta.lookup("Капитанская дочка", "Александр Пушкин", "", 0f)
        assertTrue(!found?.annotation.isNullOrBlank())
    }
}
