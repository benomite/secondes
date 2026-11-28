package io.github.benomite.secondes

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The shared journal, offline first: a day is saved on the phone as soon as it is filled, marked pending,
 * and sent to the family's journal ([DriveRemoteJournal]) when it can be. The last write of a day is that day; a pull
 * brings the other members' days. Every change is saved whole: a day always has its clip and its author. A day stays
 * pending, 'not sent', until the journal has stored it, its clip first.
 */
class JournalSync(
    private val local: LocalJournal,
    private val remote: RemoteJournal,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val lock = Any()
    private val syncing = Mutex()
    private val state = MutableStateFlow(local.load())

    /** The journal's days as this phone knows them. */
    val days: StateFlow<Map<LocalDate, JournalDay>> = state.asStateFlow()

    /**
     * Fills [date] with [clip] by [author], replacing whoever filled it before; the day is pending until pushed.
     * False when the day could not be saved on the phone: then nothing changed.
     */
    fun fill(date: LocalDate, clip: SharedClip, author: String): Boolean =
        update { it + (date to JournalDay(date, clip, author, pending = true)) }

    /** What the app does when it opens: send the days filled offline, then bring the other members' days. */
    suspend fun syncOnOpen() {
        pushPending()
        pull()
    }

    /** Sends the pending days. True when none is left pending; false when the server or the phone failed. */
    suspend fun pushPending(): Boolean = syncing.withLock {
        for (day in state.value.values.filter { it.pending }) {
            val stored = try {
                withContext(io) { remote.pushDay(day.copy(pending = false)) }
            } catch (e: IOException) {
                return@withLock false
            }
            // A day filled again while it was being sent stays pending: its newer clip is sent next.
            val saved = update { current ->
                if (current[day.date] == day) current + (day.date to stored.copy(date = day.date, pending = false)) else current
            }
            if (!saved) return@withLock false
        }
        state.value.values.none { it.pending }
    }

    /**
     * Brings the server's days. A day pending here keeps its clip: once pushed it is the later write, which the
     * server keeps. False when the server or the phone failed: then the days here are left as they were.
     */
    suspend fun pull(): Boolean = syncing.withLock {
        val remoteDays = try {
            withContext(io) { remote.fetchDays() }
        } catch (e: IOException) {
            return@withLock false
        }
        update { current ->
            val merged = current.toMutableMap()
            remoteDays.forEach { day ->
                val here = current[day.date]
                if (here?.pending != true) {
                    // The same day, sent from here, keeps the video it was cut from, which only this phone knows.
                    val source = here?.source?.takeIf { here.clip == day.clip && here.author == day.author }
                    merged[day.date] = day.copy(pending = false, source = source)
                }
            }
            merged
        }
    }

    /** Saves [change] of the days, whole, then shows it; a save that fails changes nothing. */
    private fun update(change: (Map<LocalDate, JournalDay>) -> Map<LocalDate, JournalDay>): Boolean =
        synchronized(lock) {
            val next = change(state.value)
            if (next == state.value) return true
            try {
                local.save(next)
            } catch (e: IOException) {
                return false
            }
            state.value = next
            true
        }
}

/** The Google access token for the Drive calls; throws [IOException] when there is none (not signed in, offline). */
fun interface DriveToken {
    fun get(): String
}

/** The readable name of [author]'s file for [date] in the journal's folder, e.g. `2026-11-17 Léa.json`. */
fun dayFileName(date: LocalDate, author: String): String = "${dayFileBaseName(date, author)}.json"

/** The name of [author]'s clip for [date], next to the day's file and with the same base name: `2026-11-17 Léa.mp4`. */
fun clipFileName(date: LocalDate, author: String): String = "${dayFileBaseName(date, author)}.mp4"

private fun dayFileBaseName(date: LocalDate, author: String): String =
    "$date ${author.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_")}"

/**
 * The shared journal in the family's Google Drive folder: per member per day, the second itself, a standalone .mp4
 * named by [clipFileName], and next to it a plain JSON file named by [dayFileName] that points to it, author
 * included ([encodeFolderDay]). A day written before the seconds were sent to the folder holds instead its author's
 * video, as [encodeDay] wrote it, and is read with [decodeDay]. A member writes only its own files, so no one
 * overwrites another's day; when several members filled the same date, the file written last is the day.
 *
 * Sending a day cuts its second out of the video on this phone ([cutter]), uploads the clip, and only then the JSON
 * file: a day is never in the folder without its clip, and a clip that fails to go leaves the day pending. Reading
 * the days downloads each day's clip into [secondsDir], once per version of it, so a day plays on any phone, whoever
 * filled it and whether or not its video is still there. The day sent from here plays from its clip in [secondsDir]
 * too, so deleting the video it was cut from changes nothing.
 *
 * Every request names the folder chosen on this phone ([folderId]): listings ask for its children only, and new
 * files are created in it, so another family's folder is never read nor written. With no folder chosen, no access
 * or no network, every call throws [IOException]: the days stay pending.
 */
class DriveRemoteJournal(
    private val folderId: () -> String?,
    private val token: DriveToken,
    private val secondsDir: File,
    private val cutter: SecondCutter,
    private val baseUrl: String = "https://www.googleapis.com",
) : RemoteJournal {
    override fun fetchDays(): List<JournalDay> {
        val folder = chosenFolder()
        val accessToken = token.get()
        val clips = list(accessToken, "'${quoted(folder)}' in parents and mimeType = '$MP4' and trashed = false")
        val latest = mutableMapOf<LocalDate, Pair<Instant, () -> JournalDay>>()
        for (file in list(accessToken, "'${quoted(folder)}' in parents and mimeType = '$JSON' and trashed = false")) {
            // A file of the folder that is not a whole day (a note, a half-written copy) is left out.
            val json = jsonOf(request(accessToken, "GET", "drive/v3/files/${encoded(file.id)}?alt=media&supportsAllDrives=true"))
                ?: continue
            val date: LocalDate
            val read: () -> JournalDay
            val shared = decodeFolderDay(json)
            if (shared != null) {
                // A day whose clip is not in the folder is not whole: left out.
                val clip = clips.firstOrNull { it.id == shared.id }
                    ?: clips.filter { it.name == shared.name }.maxByOrNull { it.modifiedTime }
                    ?: continue
                date = shared.date
                read = { JournalDay(shared.date, SharedClip(localClip(accessToken, clip, shared), shared.window), shared.author) }
            } else {
                // A day written before the seconds were sent to the folder: its clip is a video on its author's phone.
                val day = decodeDay(json)?.copy(pending = false, source = null) ?: continue
                date = day.date
                read = { day }
            }
            val known = latest[date]
            if (known == null || file.modifiedTime > known.first) latest[date] = file.modifiedTime to read
        }
        // Only the clips of the days kept are downloaded.
        return latest.values.map { it.second() }
    }

    override fun pushDay(day: JournalDay): JournalDay {
        val folder = chosenFolder()
        val accessToken = token.get()
        val name = dayFileName(day.date, day.author)
        val clipName = clipFileName(day.date, day.author)
        val local = File(secondsDir, clipName)
        val cut = temporaryFor(local)
        try {
            // The second is cut out of the video picked here: the folder holds the second itself.
            cutter.cut(day.clip, cut)
            val clip = upload(accessToken, folder, clipName, MP4, cut.readBytes())
            // Only once the clip is in the folder, the day's file that points to it.
            val window = SecondWindow(0, (day.clip.window.endMs - day.clip.window.startMs).coerceAtLeast(0))
            val shared = FolderDay(day.date, day.author, clipName, clip.id, window)
            upload(accessToken, folder, name, JSON, encodeFolderDay(shared).toString(2).toByteArray())
            keep(cut, local, clip.modifiedTime)
            return JournalDay(day.date, SharedClip(local.toURI().toString(), window), day.author, source = day.clip)
        } finally {
            cut.delete()
        }
    }

    private fun chosenFolder(): String =
        folderId()?.takeIf { it.isNotBlank() } ?: throw IOException("no journal folder is chosen on this phone")

    private class DriveFile(val id: String, val name: String, val modifiedTime: Instant)

    /** A file as Drive describes it; null without its id. */
    private fun driveFileOf(file: JSONObject): DriveFile? {
        val id = file.optString("id").takeIf { it.isNotBlank() } ?: return null
        return DriveFile(id, file.optString("name"), modifiedTimeOf(file.optString("modifiedTime")))
    }

    /**
     * The [clip] of [shared] as a file on this phone, its URI: downloaded when this phone has no copy of that version
     * of it yet. The copy is dated as Drive dates the version.
     */
    private fun localClip(accessToken: String, clip: DriveFile, shared: FolderDay): String {
        val local = File(secondsDir, clipFileName(shared.date, shared.author))
        if (!local.isFile || local.lastModified() / 1_000 != clip.modifiedTime.epochSecond) {
            val bytes = fetch(accessToken, "GET", "drive/v3/files/${encoded(clip.id)}?alt=media&supportsAllDrives=true")
            val downloaded = temporaryFor(local)
            try {
                downloaded.writeBytes(bytes)
                keep(downloaded, local, clip.modifiedTime)
            } finally {
                downloaded.delete()
            }
        }
        return local.toURI().toString()
    }

    /** A temporary file next to [local], in [secondsDir]: a clip is written there whole, then moved by [keep]. */
    private fun temporaryFor(local: File): File {
        if (!secondsDir.isDirectory && !secondsDir.mkdirs()) throw IOException("${secondsDir.name} could not be created")
        return File(secondsDir, "${local.name}.tmp")
    }

    /** Moves the whole clip [written] to [local], replacing it, dated [modified]: [local] never holds half a clip. */
    private fun keep(written: File, local: File, modified: Instant) {
        if (!written.renameTo(local)) throw IOException("${local.name} could not be kept on this phone")
        local.setLastModified(modified.toEpochMilli().coerceAtLeast(0))
    }

    /**
     * Writes [content] to the file named [name] in [folder]: this member's own file of that name gets it, or a new
     * one is created in the folder. The file as Drive answers it, or an [IOException].
     */
    private fun upload(accessToken: String, folder: String, name: String, mimeType: String, content: ByteArray): DriveFile {
        val own = list(accessToken, "'${quoted(folder)}' in parents and name = '${quoted(name)}' and trashed = false").firstOrNull()
        val answer = if (own == null) {
            // A new file, created in the chosen folder: its metadata and its content in one multipart upload.
            val metadata = JSONObject().put("name", name).put("mimeType", mimeType).put("parents", JSONArray().put(folder))
            val head = "--$BOUNDARY\r\nContent-Type: $JSON; charset=UTF-8\r\n\r\n$metadata\r\n" +
                "--$BOUNDARY\r\nContent-Type: $mimeType\r\n\r\n"
            request(
                accessToken, "POST", "upload/drive/v3/files?uploadType=multipart&fields=${encoded(FILE_FIELDS)}&supportsAllDrives=true",
                "multipart/related; boundary=$BOUNDARY",
                head.toByteArray() + content + "\r\n--$BOUNDARY--\r\n".toByteArray(),
            )
        } else {
            // This member's own file gets the new content; HttpURLConnection cannot send PATCH itself.
            request(
                accessToken, "POST",
                "upload/drive/v3/files/${encoded(own.id)}?uploadType=media&fields=${encoded(FILE_FIELDS)}&supportsAllDrives=true",
                mimeType, content, methodOverride = "PATCH",
            )
        }
        return jsonOf(answer)?.let { driveFileOf(it) } ?: throw IOException("Drive answered no file for $name")
    }

    /** The files matching [query], every page of them; throws [IOException] when Drive's answer cannot be read. */
    private fun list(accessToken: String, query: String): List<DriveFile> {
        val files = mutableListOf<DriveFile>()
        var pageToken: String? = null
        do {
            val path = "drive/v3/files?q=${encoded(query)}&fields=${encoded("nextPageToken,files($FILE_FIELDS)")}" +
                "&pageSize=1000&supportsAllDrives=true&includeItemsFromAllDrives=true" +
                (pageToken?.let { "&pageToken=${encoded(it)}" } ?: "")
            val answer = jsonOf(request(accessToken, "GET", path)) ?: throw IOException("Drive answered a file list that cannot be read")
            val page = answer.optJSONArray("files") ?: throw IOException("Drive answered no file list")
            for (i in 0 until page.length()) {
                val file = page.optJSONObject(i)?.let { driveFileOf(it) } ?: continue
                files += file
            }
            pageToken = answer.optString("nextPageToken").takeIf { it.isNotBlank() }
        } while (pageToken != null)
        return files
    }

    private fun request(
        accessToken: String,
        method: String,
        path: String,
        contentType: String? = null,
        body: ByteArray? = null,
        methodOverride: String? = null,
    ): String = fetch(accessToken, method, path, contentType, body, methodOverride).toString(Charsets.UTF_8)

    private fun fetch(
        accessToken: String,
        method: String,
        path: String,
        contentType: String? = null,
        body: ByteArray? = null,
        methodOverride: String? = null,
    ): ByteArray {
        val connection = URL("${baseUrl.trimEnd('/')}/$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Authorization", "Bearer $accessToken")
            methodOverride?.let { connection.setRequestProperty("X-HTTP-Method-Override", it) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("Drive answered HTTP $code to ${methodOverride ?: method} ${path.substringBefore('?')}")
            return connection.inputStream.use { it.readBytes() }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
        const val JSON = "application/json"
        const val MP4 = "video/mp4"
        const val BOUNDARY = "secondes-day"
        const val FILE_FIELDS = "id,name,modifiedTime"

        fun encoded(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

        /** [text] inside a Drive query's single quotes. */
        fun quoted(text: String): String = text.replace("\\", "\\\\").replace("'", "\\'")

        /** The JSON object [text] holds; null when it holds none. */
        fun jsonOf(text: String): JSONObject? = try {
            JSONObject(text)
        } catch (e: JSONException) {
            null
        }

        /** Drive's modification time; a file without a readable one counts as the oldest. */
        fun modifiedTimeOf(text: String): Instant = try {
            Instant.parse(text)
        } catch (e: DateTimeParseException) {
            Instant.EPOCH
        }
    }
}
