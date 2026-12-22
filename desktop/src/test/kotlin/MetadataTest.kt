import com.shoosman.bookapp.data.LitresMeta
import org.json.JSONObject
import kotlin.test.*

class MetadataTest {
    @Test fun liveLitresWhenEnabled() {
        if (System.getenv("CHTETS_CHECK_CATALOG") != "1") return
        val art = LitresMeta.lookup("Капитанская дочка", "Александр Пушкин", "", 0f)
        check(art != null && art.annotation.isNotBlank()) { "Нет аннотации ЛитРес" }
        println("Litres annotation received")
    }
    @Test fun onlyMissingFieldsAndCorrectVolume() {
        val art = LitresMeta.parseArt(JSONObject("""{
          "id":123456, "title":"История. Том 2", "html_annotation":null,
          "html_annotation_litres":"<p>Описание</p>", "genres":[{"name":"фэнтези"}],
          "persons":[{"role":"author","full_name":"Иван Петров"}],
          "series":[{"name":"История","art_order":2}], "url":"/book/example-123456/"
        }"""), true)!!
        assertFalse(LitresMeta.matches("История. Том 1", "Иван Петров", 1f, art))
        assertTrue(LitresMeta.matches("История. Книга 2", "Петров Иван", 2f, art))
        assertFalse(LitresMeta.matches("История. Том 2", "Мария Сидорова", 2f, art))
        val b = newAudioBook(art.title).copy(notes = "Заметка", rating = 5, textChar = 42)
        val n = b.fill(art, true)
        assertEquals("Описание", n.annotation)
        assertEquals("История", n.series)
        assertEquals(2.0, n.seriesIndex)
        assertEquals("Иван Петров", n.author)
        assertEquals(listOf("Фэнтези"), n.genres)
        assertEquals(42, n.textChar)
        assertEquals(b.notes, n.notes)
        assertEquals(b.rating, n.rating)
        assertEquals("Своё", b.copy(annotation = "Своё").fill(art, false).annotation)
    }
}
