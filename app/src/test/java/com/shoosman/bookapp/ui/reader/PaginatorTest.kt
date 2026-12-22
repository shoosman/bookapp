package com.shoosman.bookapp.ui.reader

import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.shoosman.bookapp.data.AppSettings
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.text.ParaKind
import com.shoosman.bookapp.text.Paragraph
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ru-rRU", manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PaginatorTest {
    private val book = run {
        val paragraphs = mutableListOf<Paragraph>()
        var start = 0
        fun add(t: String, kind: ParaKind = ParaKind.TEXT) {
            paragraphs += Paragraph(kind, t, start)
            start += t.length + 1
        }
        add("Глава вторая", ParaKind.TITLE)
        repeat(13) { add("— Короткая реплика номер $it.") }
        add(("Продолжение длинного абзаца. При перелистывании страницы каждое слово должно быть видно полностью. " +
            "Междугороднее сообщение неожиданно прервалось, и никто ничего не успел сказать. ").repeat(8))
        add("Несколько строк\nв одном абзаце\nс разрывом строки.\n".repeat(4), ParaKind.POEM)
        add("Завершающая фраза.", ParaKind.EPIGRAPH)
        BookContent(paragraphs, emptyList())
    }

    @Test fun pageContentFitsAndCarriesEveryCharacterForward() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        try {
            fun render(width: Int, height: Int, density: Density, s: AppSettings) {
                val measure = TextMeasurer(createFontFamilyResolver(activity), density, LayoutDirection.Ltr, 0)
                val paginator = Paginator(book, s, width, height, density, measure)
                val pages = paginator.pages(0)
                assertTrue(pages.size > 1)
                val offsets = IntArray(book.paragraphs.size)
                pages.forEachIndexed { index, page ->
                    assertTrue(page.slices.isNotEmpty())
                    assertEquals(0 to index, paginator.locate(paginator.startChar(page)))
                    for (piece in page.slices) {
                        assertEquals(offsets[piece.para], piece.from)
                        assertTrue(piece.to > piece.from)
                        offsets[piece.para] = piece.to
                    }
                    val view = ComposeView(activity)
                    val drawn = mutableSetOf<Int>()
                    val first = paginator.startChar(page)
                    view.setContent {
                        CompositionLocalProvider(LocalDensity provides density) {
                            PageContent(book, page, s, -1, ReaderSearchResult(first, 4, "", ""),
                                onBounds = { _, _, _ -> },
                                onLayout = { i, part, layout ->
                                    val message = "page=$index piece=$i width=$width height=$height"
                                    assertFalse(message, layout.didOverflowHeight)
                                    assertTrue(message, layout.getLineBottom(layout.lineCount - 1) <= layout.size.height)
                                    assertEquals(part.displayText(book.paragraphs[part.para].text), layout.layoutInput.text.text)
                                    drawn.add(i)
                                })
                        }
                    }
                    activity.setContentView(view)
                    view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
                    view.layout(0, 0, width, height)
                    assertEquals(page.slices.indices.toSet(), drawn)
                    view.disposeComposition()
                }
                book.paragraphs.forEachIndexed { i, p -> assertEquals(p.text.length, offsets[i]) }
            }
            render(633, 1310, Density(1.75f), AppSettings(fontSize = 16f, lineHeight = 1.43f))
            render(964, 1994, Density(2.625f), AppSettings())
            render(938, 1323, Density(2.625f, 1.18f), AppSettings(fontSize = 23f, lineHeight = 1.65f))
            render(1271, 597, Density(2.125f), AppSettings(serif = false, justify = false))
        } finally { controller.pause().stop().destroy() }
    }
}
