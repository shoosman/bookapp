package com.shoosman.bookapp.ui.reader

import android.view.View.MeasureSpec
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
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
@Config(sdk = [34], qualifiers = "ru-rRU", application = android.app.Application::class)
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
        add("Он решил так. Более того, текст должен остаться целым. ".repeat(9))
        repeat(13) { add("— Короткая реплика номер $it.") }
        add(("Продолжение длинного абзаца. При перелистывании страницы каждое слово должно быть видно полностью. " +
            "Междугороднее сообщение неожиданно прервалось, и никто ничего не успел сказать. ").repeat(8))
        add("Несколько строк\nв одном абзаце\nс разрывом строки.\n".repeat(4), ParaKind.POEM)
        add("Завершающая фраза.", ParaKind.EPIGRAPH)
        BookContent(paragraphs, emptyList())
    }

    @Test fun aBreakAfterTwoLettersMovesTheWholeWord() {
        val text = "Он решил так. Более того, это важно."
        val start = text.indexOf("Более")
        for (split in 1 until "Более".length) {
            val end = pageBoundary(text, 0, start + split)
            assertEquals(start, end)
            assertEquals("Он решил так.", Slice(0, 0, end, false).displayText(text))
            assertEquals("Более того, это важно.", Slice(0, end, text.length, false).displayText(text))
        }
        assertEquals(start, pageBoundary(text, start, start + 2))
        assertEquals(start + 5, pageBoundary(text, 0, start + 5))
        assertEquals(2, pageBoundary("… Бо\u00ADлее", 0, 5))
    }

    @Test fun footerFreesOneLineAndScalesWithSystemText() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            fun bodyHeight(fontScale: Float): Int {
                val view = ComposeView(controller.get())
                var height = 0
                view.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(1.75f, fontScale)) {
                        Column(Modifier.fillMaxSize()) {
                            Spacer(Modifier.weight(1f).fillMaxSize().onSizeChanged { height = it.height })
                            PageFooter("Очень длинное название главы ".repeat(5), 28, 24.dp)
                        }
                    }
                }
                controller.get().setContentView(view)
                view.measure(MeasureSpec.makeMeasureSpec(709, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(1536, MeasureSpec.EXACTLY))
                view.layout(0, 0, 709, 1536)
                view.disposeComposition()
                assertTrue(height > 0)
                return height
            }
            val regular = bodyHeight(1f)
            val previous = 1536 - with(Density(1.75f)) { (24f + 32f + 16f * 1.43f).dp.roundToPx() }
            assertTrue("Extra height: ${regular - previous}", regular - previous in 36..41)
            assertTrue(bodyHeight(1.5f) < regular)
        } finally { controller.pause().stop().destroy() }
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
                val visible = Array(book.paragraphs.size) { StringBuilder() }
                pages.forEachIndexed { index, page ->
                    assertTrue(page.slices.isNotEmpty())
                    assertEquals(0 to index, paginator.locate(paginator.startChar(page)))
                    for (piece in page.slices) {
                        assertEquals(offsets[piece.para], piece.from)
                        assertTrue(piece.to > piece.from)
                        val source = book.paragraphs[piece.para].text
                        if (piece.from > 0) {
                            assertTrue("Unexpected split at ${piece.from}",
                                source[piece.from - 1].isWhitespace() || source[piece.from].isWhitespace())
                        }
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
                                    // Проверяем видимый конец строки, включая буквы
                                    // на стыке двух страниц, а не только входной текст.
                                    if (drawn.add(i)) {
                                        val content = layout.layoutInput.text.text
                                        for (line in 0 until layout.lineCount) {
                                            val start = layout.getLineStart(line)
                                            val end = layout.getLineEnd(line, visibleEnd = true)
                                            if (end > start) visible[part.para].append(content, start, end)
                                        }
                                    }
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
                book.paragraphs.forEachIndexed { i, p ->
                    assertEquals(p.text.length, offsets[i])
                    assertEquals(p.text.filterNot { it.isWhitespace() },
                        visible[i].toString().filterNot { it.isWhitespace() })
                }
            }
            render(633, 1310, Density(1.75f), AppSettings(fontSize = 16f, lineHeight = 1.43f))
            render(633, 1350, Density(1.75f), AppSettings(fontSize = 16f, lineHeight = 1.43f))
            render(964, 1994, Density(2.625f), AppSettings())
            render(938, 1323, Density(2.625f, 1.18f), AppSettings(fontSize = 23f, lineHeight = 1.65f))
            render(1271, 597, Density(2.125f), AppSettings(serif = false, justify = false))
        } finally { controller.pause().stop().destroy() }
    }
}
