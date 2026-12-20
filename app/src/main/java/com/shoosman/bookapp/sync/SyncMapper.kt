package com.shoosman.bookapp.sync

import com.shoosman.bookapp.data.AnchorEntity
import com.shoosman.bookapp.data.TrackEntity
import com.shoosman.bookapp.text.BookContent
import com.shoosman.bookapp.text.ParaKind

/**
 * Соответствие «время в аудио ↔ место в тексте».
 *
 * Строится из опорных точек и интерполирует между ними. Опоры:
 *  - начало и конец книги;
 *  - начала глав ↔ начала аудиофайлов или глав, зашитых в аудио (если их число совпадает);
 *  - точки, которые пользователь поставил вручную (они важнее автоматических).
 *
 * Интерполяция идёт не по символам, а по «весу» текста: чтец делает паузы между абзацами,
 * перед заголовками и на знаках препинания. Без этого в тексте с короткими абзацами
 * (диалоги) подсветка убегает вперёд.
 */
class SyncMapper private constructor(
    private val c: BookContent,
    private val weightStart: LongArray,
    private val points: List<Point>,
    private val totalMs: Long,
) {
    private class Point(val ms: Long, val weight: Long)

    fun charAt(ms: Long): Int = weightToChar(interpolate(ms))

    fun msAt(char: Int): Long {
        if (points.size < 2) return 0
        val w = charToWeight(char)
        var i = points.indexOfLast { it.weight <= w }
        i = i.coerceIn(0, points.size - 2)
        val a = points[i]
        val b = points[i + 1]
        if (b.weight == a.weight) return a.ms
        val t = ((w - a.weight).toDouble() / (b.weight - a.weight)).coerceIn(0.0, 1.0)
        return (a.ms + (b.ms - a.ms) * t).toLong().coerceIn(0, totalMs)
    }

    private fun interpolate(ms: Long): Long {
        if (points.size < 2) return 0
        var i = points.indexOfLast { it.ms <= ms }
        i = i.coerceIn(0, points.size - 2)
        val a = points[i]
        val b = points[i + 1]
        if (b.ms == a.ms) return a.weight
        val t = ((ms - a.ms).toDouble() / (b.ms - a.ms)).coerceIn(0.0, 1.0)
        return (a.weight + (b.weight - a.weight) * t).toLong()
    }

    private fun charToWeight(char: Int): Long {
        if (c.paragraphs.isEmpty()) return 0
        val i = c.paragraphAt(char)
        val p = c.paragraphs[i]
        val offset = (char - p.start).coerceIn(0, p.text.length)
        return weightStart[i] + localWeight(p.text, offset)
    }

    private fun weightToChar(w: Long): Int {
        if (c.paragraphs.isEmpty()) return 0
        var lo = 0
        var hi = c.paragraphs.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (weightStart[mid] <= w) lo = mid else hi = mid - 1
        }
        val p = c.paragraphs[lo]
        val rest = w - weightStart[lo]
        if (rest <= 0) return p.start
        // Идём по абзацу, пока не наберём нужный вес.
        var acc = 0L
        for (k in p.text.indices) {
            acc += charWeight(p.text, k)
            if (acc >= rest) return p.start + k
        }
        return p.start + p.text.length
    }

    companion object {
        /** Пауза перед абзацем, в «символах» речи (≈15 символов в секунду). */
        private fun pauseBefore(kind: ParaKind): Long = when (kind) {
            ParaKind.TITLE -> 45
            ParaKind.SUBTITLE -> 30
            ParaKind.POEM -> 6
            else -> 12
        }

        private fun charWeight(s: String, k: Int): Long {
            val ch = s[k]
            val next = if (k + 1 < s.length) s[k + 1] else ' '
            return when {
                (ch == '.' || ch == '!' || ch == '?' || ch == '…') && next == ' ' -> 6
                ch == ',' || ch == ';' || ch == ':' -> 2
                ch == '—' || ch == '–' -> 3
                else -> 1
            }
        }

        private fun localWeight(s: String, upTo: Int): Long {
            var w = 0L
            for (k in 0 until upTo.coerceAtMost(s.length)) w += charWeight(s, k)
            return w
        }

        fun build(
            content: BookContent,
            tracks: List<TrackEntity>,
            anchors: List<AnchorEntity>,
            /** Начала глав, зашитых в аудио (мс от начала книги). */
            audioMarks: List<Long> = emptyList(),
        ): SyncMapper {
            val totalMs = tracks.sumOf { it.durationMs }
            val ps = content.paragraphs
            val weightStart = LongArray(ps.size)
            var w = 0L
            for (i in ps.indices) {
                w += pauseBefore(ps[i].kind)
                weightStart[i] = w
                w += localWeight(ps[i].text, ps[i].text.length)
            }
            val totalWeight = w

            fun weightOf(char: Int): Long {
                if (ps.isEmpty()) return 0
                val i = content.paragraphAt(char)
                return weightStart[i] + localWeight(ps[i].text, (char - ps[i].start).coerceIn(0, ps[i].text.length))
            }

            val result = ArrayList<Point>()
            // Ручные точки приоритетнее автоматических. При повторной
            // корректировке той же миллисекунды используем последнюю запись,
            // а не оставляем старую привязку, которая могла быть ошибочной.
            val manual = anchors.asSequence()
                .filter { !it.deleted && it.audioMs in 0..totalMs }
                .groupBy { it.audioMs }
                .values.map { group -> group.maxBy { it.id } }
                .sortedBy { it.audioMs }
            for (a in manual) insert(result, Point(a.audioMs, weightOf(a.charPos)))
            // Затем автоматические.
            insert(result, Point(0, 0))
            insert(result, Point(totalMs, totalWeight))
            for ((ms, char) in chapterPoints(content, tracks, audioMarks)) insert(result, Point(ms, weightOf(char)))

            return SyncMapper(content, weightStart, result, totalMs)
        }

        private fun insert(list: MutableList<Point>, p: Point) {
            if (list.any { it.ms == p.ms }) return
            val idx = list.indexOfFirst { it.ms > p.ms }.let { if (it < 0) list.size else it }
            val prev = list.getOrNull(idx - 1)
            val next = list.getOrNull(idx)
            if (prev != null && p.weight < prev.weight) return
            if (next != null && p.weight > next.weight) return
            list.add(idx, p)
        }

        /**
         * Автоматические привязки глав используем только при согласованной
         * нумерации. Одно лишь совпадение количества глав ненадёжно:
         * вступление, пролог или реклама в аудио способны сместить весь текст
         * на одну главу.
         */
        private fun chapterNumber(title: String): Int? {
            val m = Regex("""(?iu)(?:глава|chapter|часть|part)\s*[№#:\-]*\s*(\d{1,3})(?!\d)""")
                .find(title)
            if (m != null) return m.groupValues[1].toIntOrNull()
            // Число без названия — только если оно составляет всё имя файла.
            return Regex("""^0*(\d{1,3})(?:\.(?:mp3|m4a|m4b|ogg))?$""", RegexOption.IGNORE_CASE)
                .matchEntire(title.trim())?.groupValues?.get(1)?.toIntOrNull()
        }

        private fun isIntro(title: String): Boolean =
            Regex("""(?iu)вступлени|предислови|издательств|аннотаци|intro|приветстви""")
                .containsMatchIn(title)

        private fun chapterPoints(
            content: BookContent,
            tracks: List<TrackEntity>,
            audioMarks: List<Long>,
        ): List<Pair<Long, Int>> {
            val all = content.chapters
            if (all.isEmpty()) return emptyList()
            val minDepth = all.minOf { it.depth }
            val top = all.filter { it.depth == minDepth }
            val leaves = all.filterIndexed { i, c ->
                i == all.lastIndex || all[i + 1].depth <= c.depth
            }
            val candidates = listOf(all, leaves, top).distinct()

            val trackStarts = LongArray(tracks.size)
            for (i in 1 until tracks.size) {
                trackStarts[i] = trackStarts[i - 1] + tracks[i - 1].durationMs
            }

            // Надёжнее не количество глав, а их явные номера в аудиофайлах
            // и электронной книге: тогда вступление или пропущенная глава
            // не создают сдвиг на одну главу во всём произведении.
            val chapterByNumber = all.mapNotNull { chapter ->
                chapterNumber(chapter.title)?.let { it to chapter }
            }.groupBy { it.first }.mapNotNull { (number, matches) ->
                if (matches.size == 1) number to matches.single().second.start else null
            }.toMap()
            val explicitMatches = tracks.mapIndexedNotNull { index, track ->
                val number = chapterNumber(track.title) ?: return@mapIndexedNotNull null
                val char = chapterByNumber[number] ?: return@mapIndexedNotNull null
                trackStarts[index] to char
            }.distinctBy { it.second }
            val orderedMatches = ArrayList<Pair<Long, Int>>()
            for ((ms, char) in explicitMatches) {
                val last = orderedMatches.lastOrNull()
                if (last == null || (ms > last.first && char > last.second)) {
                    orderedMatches.add(ms to char)
                }
            }
            if (orderedMatches.size >= 3 ||
                (orderedMatches.size >= 2 && tracks.size <= 3)
            ) {
                return orderedMatches
            }

            // Проверяем номера глав, если они присутствуют в именах аудиофайлов.
            fun consistent(candidate: List<com.shoosman.bookapp.text.Chapter>, shift: Int): Boolean {
                val compared = candidate.mapIndexedNotNull { i, chapter ->
                    val textNumber = chapterNumber(chapter.title)
                    val audioNumber = tracks.getOrNull(i + shift)?.title?.let(::chapterNumber)
                    if (textNumber != null && audioNumber != null) textNumber == audioNumber else null
                }
                // Если почти все сравнимые номера противоречат друг другу,
                // не создаём ложные точные привязки.
                return compared.size < 2 || compared.count { it } * 5 >= compared.size * 4
            }

            for (marks in listOf(audioMarks, trackStarts.toList())) {
                if (marks.size < 2) continue
                val isFileBoundary = marks.size == tracks.size && marks == trackStarts.toList()
                for (candidate in candidates) {
                    if (candidate.size == marks.size) {
                        if (!isFileBoundary || consistent(candidate, 0)) {
                            return candidate.mapIndexed { i, ch -> marks[i] to ch.start }
                        }
                    }
                    // Разрешаем смещение на одно вступление только при
                    // явном названии вводного файла, а не по разнице размеров.
                    if (isFileBoundary && candidate.size == marks.size - 1 &&
                        tracks.isNotEmpty() && isIntro(tracks[0].title) &&
                        !isIntro(candidate[0].title) && consistent(candidate, 1)
                    ) {
                        return candidate.mapIndexed { i, ch -> marks[i + 1] to ch.start }
                    }
                }
            }
            return emptyList()
        }
    }
}
