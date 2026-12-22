import com.shoosman.bookapp.data.TrackEntity
import com.sun.jna.Native
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

interface Audio : com.sun.jna.Library {
    fun durationMs(file: String): Long
    fun openTrack(file: String, offset: Long, rate: Float): Int
    fun positionMs(): Long
    fun stopTrack()
}

val audio: Audio by lazy { Native.load("ChtetsAudio", Audio::class.java) }
fun duration(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

private val digits = Regex("[0-9]+")
fun Library.attach(id: String, files: List<File>): List<TrackEntity> {
    val items = JSONArray()
    files.sortedBy { f -> f.name.lowercase().replace(digits) { it.value.padStart(16, '0') } }.forEach { file ->
        val length = audio.durationMs(file.absolutePath)
        require(length > 0) { "Не удалось открыть ${file.name}" }
        items.put(JSONObject().put("path", file.absolutePath).put("ms", length))
    }
    tracks(id).atomicWrite(items.toString().toByteArray())
    return playlist(id)
}

fun Library.playlist(id: String): List<TrackEntity> {
    val file = tracks(id)
    if (!file.exists()) return emptyList()
    val items = JSONArray(file.readText())
    return List(items.length()) { i ->
        val obj = items.getJSONObject(i)
        val f = File(obj.getString("path"))
        TrackEntity(bookId = 0, idx = i, uri = f.path, title = f.nameWithoutExtension,
            durationMs = obj.getLong("ms"))
    }
}

class Playback(val tracks: List<TrackEntity>) {
    val total = tracks.sumOf { it.durationMs }
    var index = 0
    var start = 0L
    fun play(position: Long, rate: Float) {
        val p = if (position >= total) 0 else position.coerceAtLeast(0)
        index = 0
        start = 0
        while (index < tracks.lastIndex && start + tracks[index].durationMs <= p) {
            start += tracks[index++].durationMs
        }
        check(audio.openTrack(tracks[index].uri, p - start, rate) == 1) {
            "Не удалось запустить «${tracks[index].title}». Проверьте расположение файла."
        }
    }

    fun tick(rate: Float): Long {
        val pos = audio.positionMs()
        if (pos >= 0) return start + pos
        if (index == tracks.lastIndex) return total
        play(start + tracks[index].durationMs, rate)
        return start
    }
}

fun newAudioBook(title: String): com.shoosman.bookapp.sync.BookDoc {
    val stamp = now()
    return com.shoosman.bookapp.sync.BookDoc(
        id = uid(), title = title, author = "", annotation = "", sourceUrl = "",
        addedAt = stamp, cover = null, series = "", seriesIndex = 0.0, genres = emptyList(),
        metaTs = stamp, status = "want", rating = 0, notes = "", startedAt = 0, finishedAt = 0,
        shelfTs = stamp, text = null, textTs = 0, textChar = 0, textPercent = 0.0,
        audioMs = 0, audioPercent = 0.0, progressTs = 0, audioTotalMs = 0,
        bookmarks = emptyList(), anchors = emptyList(), deleted = false)
}
