package com.shoosman.bookapp.data

/** Сравниваем полное имя. Порядок слов и запятые в разных каталогах отличаются. */
internal fun authorKey(author: String): String =
    BookSearch.normalize(author).split(' ').sorted().joinToString(" ")

internal class VolumeRow(val copies: List<BookEntity>) {
    val book = copies.first()
}

internal class BookCycle(val key: String, val name: String, val author: String, val books: List<BookEntity>) {
    val rows by lazy { volumeRows(books) }
    val searchNames = if (BookSearch.normalize(name) == "это мы не проходили" && authorKey(author) == "дмитрий ра")
        "$name Имбанутый" else name
}

/** У разных частей может быть одинаковый номер. Объединяем только совпадающие названия. */
internal fun volumeRows(books: List<BookEntity>): List<VolumeRow> {
    val preferred = compareByDescending<BookEntity> { (if (it.hasText) 1 else 0) + (if (it.hasAudio) 1 else 0) }
        .thenByDescending { it.progressUpdatedAt }.thenByDescending { it.lastOpenedAt }.thenBy { it.id }
    return books.groupBy { b ->
        if (b.seriesIndex > 0f) "${b.seriesIndex}|${BookSearch.normalize(b.title)}" else "id:${b.id}"
    }.values.map { VolumeRow(it.sortedWith(preferred)) }
        .sortedWith(compareBy({ it.book.seriesIndex.takeIf { n -> n > 0f } ?: Float.MAX_VALUE }, { it.book.title }))
}

/**
 * Каталожные названия для циклов, в которых у томов разные заголовки.
 * ЛитРес, серия 782731. Проверяем автора, название и номер вместе.
 */
private val raVolumeTitles = listOf("орканутый", "эльфанутый", "вампанутый", "имбанутый", "баганутый")
private fun catalogSeries(author: String, title: String, stored: String, index: Float): String? {
    if (author != "дмитрий ра") return null
    val stem = BookSearch.normalize(SeriesGuess.guess(title)?.series ?: title)
    val pos = raVolumeTitles.indexOf(stem)
    if (pos < 0 || (index > 0f && index != (pos + 1).toFloat())) return null
    if (stored.isNotBlank() && stored != stem && stored != "имбанутый" && stored != "это мы не проходили") return null
    return "Это мы не проходили…"
}

/** Единая группировка для библиотеки, карточки и проверки томов на Литресе.
 * Восстановленные поля используются только для показа. Исходные записи остаются в БД.
 */
internal class SeriesIndex(source: List<BookEntity>, pins: Map<String, String> = emptyMap()) {
    private val byId = HashMap<Long, BookCycle>()
    val cycles: List<BookCycle>
    operator fun get(book: BookEntity): BookCycle? = byId[book.id]
    fun display(book: BookEntity): BookEntity = byId[book.id]?.books?.firstOrNull { it.id == book.id } ?: book

    init {
        class Candidate(val book: BookEntity, val name: String, val index: Float, val author: String) {
            val series = BookSearch.normalize(name)
        }
        val candidates = source.filterNot { it.deleted || (it.series.isBlank() && pins[it.uid] == "!") }.map { book ->
            val g = if (book.series.isBlank() || book.seriesIndex <= 0f) SeriesGuess.guess(book.title) else null
            val name = book.series.ifBlank { g?.series.orEmpty() }
            val key = BookSearch.normalize(name)
            val index = when {
                book.seriesIndex > 0f -> book.seriesIndex
                pins[book.uid]?.startsWith("$key|") == true -> 0f
                g != null && BookSearch.normalize(g.series) == key -> g.index
                else -> 0f
            }
            val author = authorKey(book.author)
            val pin = pins[book.uid]?.takeIf { it.startsWith("$key|") }?.substringAfter('|')
            val catalog = if (pin == null) catalogSeries(author, book.title, key, index) else null
            val order = if (catalog != null && index == 0f)
                (raVolumeTitles.indexOf(BookSearch.normalize(book.title)) + 1).toFloat() else index
            Candidate(book, catalog ?: name, order, pin ?: author)
        }
        val authors = HashMap<String, MutableSet<String>>()
        val names = HashMap<String, String>()
        for (c in candidates) {
            if (c.series.isBlank()) continue
            names.putIfAbsent(c.series, c.name)
            if (c.author.isNotBlank()) authors.getOrPut(c.series) { linkedSetOf() }.add(c.author)
        }
        val groups = linkedMapOf<String, MutableList<BookEntity>>()
        for (c in candidates) {
            val book = c.book
            val series = c.series.ifBlank { BookSearch.normalize(book.title) }
            val name = names[series] ?: continue
            val known = authors[series].orEmpty()
            val author = c.author.ifBlank { known.singleOrNull().orEmpty() }
            if (c.series.isBlank() && (author.isBlank() || author !in known)) continue
            val number = if (c.index == 0f && BookSearch.normalize(book.title) == series && pins[book.uid] == null) 1f else c.index
            val displayed = if (book.series == name && book.seriesIndex == number) book
                else book.copy(series = name, seriesIndex = number)
            groups.getOrPut("$series|$author") { ArrayList() }.add(displayed)
        }
        cycles = groups.map { (key, books) ->
            val author = books.firstOrNull { authorKey(it.author) == key.substringAfter('|') }?.author
                ?: books.first().author
            BookCycle(key, books.first().series, author, books).also { cycle ->
                books.forEach { byId[it.id] = cycle }
            }
        }
    }

    /** На главной используется основная карточка каждого тома. */
    fun representatives(books: List<BookEntity>): List<BookEntity> {
        val secondary = cycles.flatMap { it.rows }.flatMap { row ->
            row.copies.drop(1).filter { it.status == row.book.status }
        }.mapTo(hashSetOf()) { it.id }
        return books.filterNot { it.id in secondary }
    }
}
