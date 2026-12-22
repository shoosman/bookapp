import com.shoosman.bookapp.sync.*
import com.shoosman.bookapp.ui.reader.ReaderSearch
import kotlin.test.*
import java.nio.file.Files
import java.util.zip.*

class LibraryTest {
    @Test fun importAndSync() {
        val dir = Files.createTempDirectory("reader").toFile()
        try {
            val lib = Library(dir)
            val fb = dir.resolve("История.fb2.zip")
            ZipOutputStream(fb.outputStream()).use {
                it.putNextEntry(ZipEntry("book.fb2"))
                it.write("""<?xml version="1.0" encoding="UTF-8"?>
                    <FictionBook><description><title-info><book-title>История</book-title>
                    </title-info></description><body><section><title><p>Глава 1</p></title>
                    <p>Ночью ёж встретил лису.</p></section></body></FictionBook>""".toByteArray())
                it.closeEntry()
            }
            val b = lib.import(fb, emptyList())
            assertEquals("История", b.title)
            assertEquals(b.id, lib.import(fb, lib.load()).id)
            val content = lib.read(b)
            val hit = ReaderSearch.find(content, "ЕЖ").single()
            val p = content.paragraphs[content.paragraphAt(hit.charPos)]
            assertEquals("ёж", p.text.substring(hit.charPos - p.start, hit.charPos - p.start + hit.length))
            val local = b.atPosition(hit.charPos, content.totalChars)
            val phone = b.onShelf("finished", b.shelfTs + 100).copy(
                bookmarks = listOf(BookDoc.MarkDoc("m", 1, -1, "Тест", "", 12, false)))
            lib.save(BookDoc.merge(local, phone))
            val restored = lib.load().single()
            assertEquals(hit.charPos, restored.textChar)
            assertEquals("finished", restored.status)
            assertEquals("m", restored.bookmarks.single().id)
            assertFails { checkedBook(b.toJson(), "../other") }
            assertFails { checkedBook(b.copy(cover = "../../other").toJson(), b.id) }
            val txt = dir.resolve("Текст.txt").apply { writeText("Привет, мир!") }
            assertTrue(lib.read(lib.import(txt, lib.load())).totalChars > 0)
        } finally { dir.deleteRecursively() }
    }
}
