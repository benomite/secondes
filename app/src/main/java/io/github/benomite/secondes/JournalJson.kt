package io.github.benomite.secondes

import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeParseException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * A day as JSON: `{"date", "author", "clip": {"videoUri", "startMs", "endMs"}}`, plus, when [withPending], `pending`
 * and the `source` the second was cut from (as a clip): those two are this phone's only.
 */
fun encodeDay(day: JournalDay, withPending: Boolean = false): JSONObject = JSONObject()
    .put("date", day.date.toString())
    .put("author", day.author)
    .put("clip", encodeClip(day.clip))
    .apply {
        if (withPending) {
            put("pending", day.pending)
            day.source?.let { put("source", encodeClip(it)) }
        }
    }

private fun encodeClip(clip: SharedClip): JSONObject = JSONObject()
    .put("videoUri", clip.videoUri)
    .put("startMs", clip.window.startMs)
    .put("endMs", clip.window.endMs)

/** The day held by [json], or null when it lacks its date, its author or its clip: a day is never kept half-written. */
fun decodeDay(json: JSONObject): JournalDay? {
    val date = dateOf(json) ?: return null
    val author = authorOf(json) ?: return null
    val clip = json.optJSONObject("clip")?.let(::decodeClip) ?: return null
    val source = json.optJSONObject("source")?.let(::decodeClip)
    return JournalDay(date, clip, author, json.optBoolean("pending", false), source)
}

private fun dateOf(json: JSONObject): LocalDate? = try {
    LocalDate.parse(json.optString("date"))
} catch (e: DateTimeParseException) {
    null
}

private fun authorOf(json: JSONObject): String? = json.optString("author").takeIf { it.isNotBlank() }

private fun decodeClip(clip: JSONObject): SharedClip? {
    val videoUri = clip.optString("videoUri").takeIf { it.isNotBlank() } ?: return null
    return windowOf(clip)?.let { SharedClip(videoUri, it) }
}

private fun windowOf(clip: JSONObject): SecondWindow? {
    if (!clip.has("startMs") || !clip.has("endMs")) return null
    return try {
        SecondWindow(clip.getLong("startMs"), clip.getLong("endMs"))
    } catch (e: JSONException) {
        null
    }
}

/**
 * A day as a file of the family's Drive folder holds it, pointing to its clip there: the [name] of the second's own
 * .mp4 file, next to the day's file, its Drive [id] when known, and the [window] the day plays of it (the whole file).
 */
data class FolderDay(val date: LocalDate, val author: String, val name: String, val id: String?, val window: SecondWindow)

/** [day] as the folder keeps it: `{"date", "author", "clip": {"file", "fileId", "startMs", "endMs"}}`. */
fun encodeFolderDay(day: FolderDay): JSONObject = JSONObject()
    .put("date", day.date.toString())
    .put("author", day.author)
    .put(
        "clip",
        JSONObject()
            .put("file", day.name)
            .apply { day.id?.let { put("fileId", it) } }
            .put("startMs", day.window.startMs)
            .put("endMs", day.window.endMs),
    )

/**
 * The day held by a file of the folder, pointing to its clip file; null when it is not a whole day, or when it points
 * to no clip file, as a day written before the seconds were sent to the folder (read by [decodeDay]) does.
 */
fun decodeFolderDay(json: JSONObject): FolderDay? {
    val date = dateOf(json) ?: return null
    val author = authorOf(json) ?: return null
    val clip = json.optJSONObject("clip") ?: return null
    val name = clip.optString("file").takeIf { it.isNotBlank() } ?: return null
    val window = windowOf(clip) ?: return null
    return FolderDay(date, author, name, clip.optString("fileId").takeIf { it.isNotBlank() }, window)
}

/**
 * The days kept in [file] as a JSON array, written whole through a temporary file then renamed, so the file
 * never holds half a save. A file that cannot be read is set aside, next to it, before anything is written.
 */
class FileLocalJournal(private val file: File) : LocalJournal {
    /** Set when an unreadable file could not be set aside: saving would overwrite it, so saves fail. */
    private var blocked = false

    override fun load(): Map<LocalDate, JournalDay> = read() ?: setAside()

    /** The days in the file, empty when there is no file, or null when it cannot be read; nothing is moved. */
    fun read(): Map<LocalDate, JournalDay>? {
        if (!file.exists()) return emptyMap()
        return try {
            val array = JSONArray(file.readText())
            (0 until array.length()).associate { i ->
                val day = array.optJSONObject(i)?.let(::decodeDay) ?: throw IOException("day $i is incomplete")
                day.date to day
            }
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        }
    }

    /** Moves the unreadable file to `<name>.unreadable`; the journal starts empty without losing it. */
    private fun setAside(): Map<LocalDate, JournalDay> {
        blocked = !file.renameTo(File(file.parentFile, "${file.name}.unreadable"))
        return emptyMap()
    }

    override fun save(days: Map<LocalDate, JournalDay>) {
        if (blocked) throw IOException("${file.name} could not be read nor set aside")
        val array = JSONArray()
        days.values.sortedBy { it.date }.forEach { array.put(encodeDay(it, withPending = true)) }
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(array.toString())
        if (!temporary.renameTo(file)) throw IOException("${file.name} could not be replaced")
    }
}
