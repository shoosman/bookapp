import com.shoosman.bookapp.data.CoverFinder
import com.shoosman.bookapp.data.LitresMeta
import com.shoosman.bookapp.sync.BookDoc
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

val BookDoc.incomplete get() = annotation.isBlank() || author.isBlank() || genres.isEmpty() ||
    series.isBlank() || seriesIndex == 0.0 || cover == null

fun BookDoc.fill(art: LitresMeta.Art, hasImage: Boolean): BookDoc {
    val sameSeries = series.isBlank() || CoverFinder.norm(series) == CoverFinder.norm(art.seriesName)
    val updated = copy(
        annotation = annotation.ifBlank { art.annotation.take(4000) },
        author = author.ifBlank { art.authors },
        genres = genres.ifEmpty { art.genres },
        sourceUrl = sourceUrl.ifBlank { art.pageUrl },
        series = series.ifBlank { art.seriesName },
        seriesIndex = if (seriesIndex == 0.0 && sameSeries) art.seriesOrder.toDouble() else seriesIndex,
        cover = if (cover == null && hasImage) "covers/$id.jpg" else cover,
    )
    return if (updated == this) this else updated.copy(metaTs = maxOf(now(), metaTs + 1))
}

private val metadataSlots = Semaphore(2)

fun State.supplement(book: BookDoc, manual: Boolean = false) {
    if (!book.incomplete || book.id in updating) return
    updating.add(book.id)
    scope.launch {
        try {
            val (art, image) = metadataSlots.withPermit {
                withContext(Dispatchers.IO) {
                    val art = LitresMeta.lookup(book.title, book.author, book.sourceUrl, book.seriesIndex.toFloat())
                    val image = if (book.cover == null && art != null) CoverFinder.download(art.coverUrl) else null
                    art to image
                }
            }
            // Merge against the latest state after an import or sync, keeping all user edits.
            while (busy.isNotEmpty()) delay(120)
            val fresh = books.find { it.id == book.id && !it.deleted } ?: return@launch
            if (fresh.metaTs != book.metaTs || fresh.title != book.title || fresh.author != book.author) return@launch
            val enriched = art?.let { fresh.fill(it, image != null) }
            if (enriched == null || enriched == fresh) {
                if (manual) notice = "ЛитРес · нет новых данных"
                return@launch
            }
            if (image != null && fresh.cover == null) lib.cover(book.id).atomicWrite(image)
            lib.save(enriched)
            books = books.map { if (it.id == book.id) enriched else it }
            if (manual) notice = "Данные книги дополнены"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (manual) error = "Не удалось дополнить книгу с ЛитРес. ${e.message.orEmpty()}"
        } finally {
            updating.remove(book.id)
        }
    }
}
