package io.github.benomite.secondes

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// org.json is only a stub in a plain JVM test: Robolectric brings the real one.
@RunWith(RobolectricTestRunner::class)
class DriveRemoteJournalTest {
    /** A file of the fake Drive: its folder, its name, its type, its content and when it was last written. */
    private class StoredFile(val parent: String, val name: String, val mimeType: String, var content: String, var modified: Instant)

    /**
     * A local stand-in for the Drive REST calls the journal makes: list a folder's children (`'<id>' in parents`,
     * optionally by `name` or `mimeType`), read a file (`alt=media`), create one in its `parents` (multipart upload),
     * and replace a file's content (media upload with `X-HTTP-Method-Override: PATCH`). Every request is recorded,
     * and every file written, by name, in the order Drive received it. An upload of the type [refused] fails.
     */
    private class FakeDrive {
        val files = linkedMapOf<String, StoredFile>()
        val requests = CopyOnWriteArrayList<String>()
        val uploads = CopyOnWriteArrayList<String>()
        @Volatile var refused: String? = null
        private var clock = Instant.parse("2026-11-17T10:00:00Z")
        private val server = ServerSocket(0, 0, InetAddress.getLoopbackAddress())

        val url get() = "http://127.0.0.1:${server.localPort}"

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = try {
                        server.accept()
                    } catch (e: IOException) {
                        break
                    }
                    socket.use { answer(it) }
                }
            }
        }

        fun stop() = server.close()

        fun put(parent: String, name: String, content: String, mimeType: String = "application/json") {
            files["file-${files.size + 1}"] = StoredFile(parent, name, mimeType, content, tick())
        }

        fun namesIn(parent: String) = files.values.filter { it.parent == parent }.map { it.name }.sorted()

        fun named(name: String) = files.values.single { it.name == name }

        fun idOf(name: String) = files.entries.single { it.value.name == name }.key

        private fun tick(): Instant = clock.also { clock = clock.plusSeconds(1) }

        private fun described(id: String, file: StoredFile) =
            JSONObject().put("id", id).put("name", file.name).put("modifiedTime", file.modified.toString())

        /** One HTTP request read off [socket], answered on it. */
        private fun answer(socket: Socket) {
            val input = socket.getInputStream()
            val (requestMethod, target) = readLine(input).split(" ")
            val headers = mutableMapOf<String, String>()
            while (true) {
                val header = readLine(input)
                if (header.isEmpty()) break
                headers[header.substringBefore(":").trim().lowercase()] = header.substringAfter(":").trim()
            }
            val length = headers["content-length"]?.toInt() ?: 0
            val bytes = ByteArray(length)
            var read = 0
            while (read < length) read += input.read(bytes, read, length - read)
            val body = bytes.toString(Charsets.UTF_8)
            val uri = URI(target)
            val path = uri.rawPath
            val query = uri.rawQuery.orEmpty().split("&").filter { it.isNotEmpty() }
                .associate { it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8") }
            val method = headers["x-http-method-override"] ?: requestMethod
            requests += "$method $path ${query["q"].orEmpty()}"
            when {
                method == "GET" && path == "/drive/v3/files" -> {
                    val q = query.getValue("q")
                    fun quotedAfter(key: String) = Regex("""$key '((?:[^'\\]|\\.)*)'""").find(q)?.groupValues?.get(1)?.let(::unquoted)
                    val parent = Regex("""'((?:[^'\\]|\\.)*)' in parents""").find(q)?.groupValues?.get(1)?.let(::unquoted)
                    val name = quotedAfter("name =")
                    val mimeType = quotedAfter("mimeType =")
                    val listed = JSONArray()
                    files.filter { (_, f) ->
                        f.parent == parent && (name == null || f.name == name) && (mimeType == null || f.mimeType == mimeType)
                    }.forEach { (id, f) -> listed.put(described(id, f)) }
                    send(socket, 200, JSONObject().put("files", listed).toString())
                }
                method == "GET" && path.startsWith("/drive/v3/files/") && query["alt"] == "media" -> {
                    val file = files[path.removePrefix("/drive/v3/files/")]
                    if (file == null) send(socket, 404, "") else send(socket, 200, file.content)
                }
                method == "POST" && path == "/upload/drive/v3/files" && query["uploadType"] == "multipart" -> {
                    val boundary = headers.getValue("content-type").substringAfter("boundary=")
                    val parts = body.split("--$boundary").map { it.substringAfter("\r\n\r\n").removeSuffix("\r\n") }
                    val metadata = JSONObject(parts[1])
                    if (metadata.getString("mimeType") == refused) {
                        send(socket, 503, "")
                        return
                    }
                    val parent = metadata.getJSONArray("parents").getString(0)
                    val id = "file-${files.size + 1}"
                    val file = StoredFile(parent, metadata.getString("name"), metadata.getString("mimeType"), parts[2], tick())
                    files[id] = file
                    uploads += file.name
                    send(socket, 200, described(id, file).toString())
                }
                method == "PATCH" && path.startsWith("/upload/drive/v3/files/") && query["uploadType"] == "media" -> {
                    val id = path.removePrefix("/upload/drive/v3/files/")
                    val file = files[id]
                    if (file == null) {
                        send(socket, 404, "")
                    } else if (headers["content-type"] == refused) {
                        send(socket, 503, "")
                    } else {
                        file.content = body
                        file.modified = tick()
                        uploads += file.name
                        send(socket, 200, described(id, file).toString())
                    }
                }
                else -> send(socket, 400, "")
            }
        }

        private fun unquoted(text: String) = text.replace("\\'", "'").replace("\\\\", "\\")

        private fun readLine(input: InputStream): String {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c == -1 || c == '\n'.code) break
                if (c != '\r'.code) line.append(c.toChar())
            }
            return line.toString()
        }

        private fun send(socket: Socket, code: Int, text: String) {
            val bytes = text.toByteArray()
            val head = "HTTP/1.1 $code X\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray())
                write(bytes)
                flush()
            }
        }
    }

    private class MemoryLocal : LocalJournal {
        var saved: Map<LocalDate, JournalDay> = emptyMap()

        override fun load() = saved

        override fun save(days: Map<LocalDate, JournalDay>) {
            saved = days
        }
    }

    @get:Rule
    val disk = TemporaryFolder()

    private val drive = FakeDrive()
    private val day = LocalDate.of(2026, 3, 4)
    private val clipA = SharedClip("content://alice/1", SecondWindow(2_000))
    private val clipB = SharedClip("content://bob/7", SecondWindow(5_000))

    /** Cuts a second as text, so a test reads which video and which second the clip came from. */
    private val cutter = SecondCutter { clip, output -> output.writeText(secondText(clip)) }

    private fun secondText(clip: SharedClip) = "second of ${clip.videoUri} from ${clip.window.startMs}"

    @After
    fun stop() = drive.stop()

    private fun remote(
        folder: String?,
        token: DriveToken = DriveToken { "token" },
        url: String = drive.url,
        seconds: File = disk.newFolder(),
    ) = DriveRemoteJournal({ folder }, token, seconds, cutter, url)

    /** A phone of the family: its journal, and the folder where it keeps the seconds. */
    private class Phone(val journal: JournalSync, val seconds: File, val local: MemoryLocal)

    private fun phone(folder: String, url: String = drive.url, local: MemoryLocal = MemoryLocal()): Phone {
        val seconds = disk.newFolder()
        return Phone(JournalSync(local, remote(folder, url = url, seconds = seconds), Dispatchers.Unconfined), seconds, local)
    }

    private fun member(folder: String) = phone(folder).journal

    /** The day as [phone] plays it: [author]'s second, a file of its own on that phone, played whole. */
    private fun played(phone: Phone, date: LocalDate, author: String) = JournalDay(
        date,
        SharedClip(File(phone.seconds, clipFileName(date, author)).toURI().toString(), SecondWindow(0, 1_000)),
        author,
    )

    /** The file [day]'s clip plays from. */
    private fun clipFile(day: JournalDay?) = File(URI(day!!.clip.videoUri))

    @Test
    fun aDayFilledByAliceAppearsOnBobsPhoneWithHerNameWhenBobOpensTheApp() = runBlocking {
        val alice = member("family")
        val bob = phone("family")
        alice.fill(day, clipA, "Alice")
        assertTrue(alice.pushPending())

        bob.journal.syncOnOpen()

        assertEquals(played(bob, day, "Alice"), bob.journal.days.value[day])
    }

    @Test
    fun aFilledDayPutsItsSecondInTheFolderNextToItsJsonFileWithTheSameBaseName() = runBlocking {
        val alice = member("family")
        alice.fill(day, clipA, "Alice")
        assertTrue(alice.pushPending())

        assertEquals(listOf("2026-03-04 Alice.json", "2026-03-04 Alice.mp4"), drive.namesIn("family"))
        val clip = drive.named("2026-03-04 Alice.mp4")
        assertEquals("video/mp4", clip.mimeType)
        assertEquals(secondText(clipA), clip.content)
        // The day's file points to the clip in the folder, not to the video on Alice's phone.
        val json = JSONObject(drive.named("2026-03-04 Alice.json").content).getJSONObject("clip")
        assertEquals("2026-03-04 Alice.mp4", json.getString("file"))
        assertEquals(drive.idOf("2026-03-04 Alice.mp4"), json.getString("fileId"))
        assertEquals(0L, json.getLong("startMs"))
        assertEquals(1_000L, json.getLong("endMs"))
        assertFalse(json.has("videoUri"))
    }

    @Test
    fun theClipIsUploadedBeforeTheJsonFile() = runBlocking {
        val alice = member("family")
        alice.fill(day, clipA, "Alice")
        assertTrue(alice.pushPending())
        alice.fill(day, clipB, "Alice")
        assertTrue(alice.pushPending())

        assertEquals(
            listOf("2026-03-04 Alice.mp4", "2026-03-04 Alice.json", "2026-03-04 Alice.mp4", "2026-03-04 Alice.json"),
            drive.uploads,
        )
    }

    @Test
    fun whenTheClipUploadFailsTheJsonFileIsNotUploadedAndTheDayStaysNotSent() = runBlocking {
        val alice = phone("family")
        drive.refused = "video/mp4"
        alice.journal.fill(day, clipA, "Alice")

        assertFalse(alice.journal.pushPending())

        assertTrue(drive.files.isEmpty())
        assertTrue(alice.journal.days.value.getValue(day).pending)
        assertTrue(alice.local.saved.getValue(day).pending)

        // Drive takes the clip again: both files go, the clip first.
        drive.refused = null
        assertTrue(alice.journal.pushPending())
        assertEquals(listOf("2026-03-04 Alice.mp4", "2026-03-04 Alice.json"), drive.uploads)
        assertFalse(alice.journal.days.value.getValue(day).pending)
    }

    @Test
    fun whenTheClipUploadFailsTheJsonFileOfAnEarlierSecondIsLeftAsItWas() {
        val journal = remote("family")
        journal.pushDay(JournalDay(day, clipA, "Alice"))
        val before = drive.named("2026-03-04 Alice.json").content
        drive.refused = "video/mp4"

        assertThrows(IOException::class.java) { journal.pushDay(JournalDay(day, clipB, "Alice")) }

        assertEquals(before, drive.named("2026-03-04 Alice.json").content)
        assertEquals(listOf("2026-03-04 Alice.mp4", "2026-03-04 Alice.json"), drive.uploads)
    }

    @Test
    fun aSecondThatCannotBeCutSendsNothingAndTheDayStaysNotSent() = runBlocking {
        val noVideo = SecondCutter { _, _ -> throw IOException("the video is gone") }
        val local = MemoryLocal()
        val journal = JournalSync(local, DriveRemoteJournal({ "family" }, { "token" }, disk.newFolder(), noVideo, drive.url), Dispatchers.Unconfined)
        journal.fill(day, clipA, "Alice")

        assertFalse(journal.pushPending())

        assertTrue(drive.uploads.isEmpty())
        assertTrue(local.saved.getValue(day).pending)
    }

    @Test
    fun aPhoneThatNeverHadTheVideoPlaysTheDayFromItsClip() = runBlocking {
        val alice = member("family")
        val bob = phone("family")
        alice.fill(day, clipA, "Alice")
        alice.pushPending()

        assertTrue(bob.journal.pull())

        val clip = clipFile(bob.journal.days.value[day])
        assertEquals(bob.seconds, clip.parentFile)
        assertEquals(secondText(clipA), clip.readText())
    }

    @Test
    fun theDaySentFromHerePlaysFromItsClipSoDeletingTheVideoChangesNothing() = runBlocking {
        val alice = phone("family")
        alice.journal.fill(day, clipA, "Alice")
        alice.journal.pushPending()
        alice.journal.pull()

        val sent = alice.journal.days.value[day]
        assertEquals(played(alice, day, "Alice").copy(source = clipA), sent)
        assertEquals(secondText(clipA), clipFile(sent).readText())
        // Its clip is already on the phone: the pull did not download it again.
        val clipId = drive.idOf("2026-03-04 Alice.mp4")
        assertTrue(drive.requests.none { it.startsWith("GET /drive/v3/files/$clipId ") })
    }

    @Test
    fun aClipIsDownloadedOncePerVersion() = runBlocking {
        val alice = member("family")
        val bob = member("family")
        alice.fill(day, clipA, "Alice")
        alice.pushPending()
        val clipId = drive.idOf("2026-03-04 Alice.mp4")
        fun downloads() = drive.requests.count { it.startsWith("GET /drive/v3/files/$clipId ") }

        bob.pull()
        bob.pull()
        assertEquals(1, downloads())

        alice.fill(day, clipB, "Alice")
        alice.pushPending()
        bob.pull()
        assertEquals(2, downloads())
        assertEquals(secondText(clipB), clipFile(bob.days.value[day]).readText())
    }

    @Test
    fun aFreshInstallJoiningTheFolderBringsBackTheWholeJournalWithItsSeconds() = runBlocking {
        val alice = member("family")
        val bob = member("family")
        alice.fill(day, clipA, "Alice")
        alice.pushPending()
        bob.fill(day.plusDays(1), clipB, "Bob")
        bob.pushPending()

        val reinstalled = phone("family")
        reinstalled.journal.syncOnOpen()

        assertEquals(
            mapOf(day to played(reinstalled, day, "Alice"), day.plusDays(1) to played(reinstalled, day.plusDays(1), "Bob")),
            reinstalled.journal.days.value,
        )
        assertEquals(secondText(clipA), clipFile(reinstalled.journal.days.value[day]).readText())
        assertEquals(secondText(clipB), clipFile(reinstalled.journal.days.value[day.plusDays(1)]).readText())
    }

    @Test
    fun eachMemberWritesItsOwnFilesForADaySoNoOneOverwritesTheOther() = runBlocking {
        val alice = phone("family")
        val bob = member("family")
        alice.journal.fill(day, clipA, "Alice")
        alice.journal.pushPending()
        bob.fill(day.plusDays(1), clipB, "Bob")
        bob.fill(day, clipB, "Bob")
        bob.pushPending()

        assertEquals(
            listOf(
                "2026-03-04 Alice.json", "2026-03-04 Alice.mp4",
                "2026-03-04 Bob.json", "2026-03-04 Bob.mp4",
                "2026-03-05 Bob.json", "2026-03-05 Bob.mp4",
            ),
            drive.namesIn("family"),
        )
        alice.journal.syncOnOpen()
        // Bob's file for the 4th, written last, is that day; Alice's own files are still in the folder, untouched.
        assertEquals(played(alice, day, "Bob"), alice.journal.days.value[day])
        assertEquals(played(alice, day.plusDays(1), "Bob"), alice.journal.days.value[day.plusDays(1)])
        assertEquals(secondText(clipA), drive.named("2026-03-04 Alice.mp4").content)
    }

    @Test
    fun aMemberFillingItsDayAgainReplacesItsOwnFilesWithoutAddingOthers() = runBlocking {
        val alice = member("family")
        alice.fill(day, clipA, "Alice")
        alice.pushPending()
        alice.fill(day, clipB, "Alice")
        alice.pushPending()

        assertEquals(listOf("2026-03-04 Alice.json", "2026-03-04 Alice.mp4"), drive.namesIn("family"))
        val other = phone("family").also { it.journal.pull() }
        assertEquals(played(other, day, "Alice"), other.journal.days.value[day])
        assertEquals(secondText(clipB), clipFile(other.journal.days.value[day]).readText())
    }

    @Test
    fun theFileIsPlainReadableJsonWithTheAuthorsName() {
        remote("family").pushDay(JournalDay(day, clipA, "Léa"))

        val file = drive.named("2026-03-04 Léa.json")
        val json = JSONObject(file.content)
        assertEquals("2026-03-04", json.getString("date"))
        assertEquals("Léa", json.getString("author"))
        assertEquals("2026-03-04 Léa.mp4", json.getJSONObject("clip").getString("file"))
        assertFalse(json.has("pending"))
        assertFalse(json.has("source"))
    }

    @Test
    fun anotherFamilysFolderIsNeverReadNorWritten() = runBlocking {
        val alice = member("family")
        alice.fill(day, clipA, "Alice")
        alice.pushPending()
        drive.requests.clear()

        val carol = member("other-family")
        carol.fill(day.plusDays(2), clipB, "Carol")
        carol.syncOnOpen()

        assertEquals(setOf(day.plusDays(2)), carol.days.value.keys)
        assertEquals(listOf("2026-03-06 Carol.json", "2026-03-06 Carol.mp4"), drive.namesIn("other-family"))
        assertEquals(listOf("2026-03-04 Alice.json", "2026-03-04 Alice.mp4"), drive.namesIn("family"))
        // Every listing Carol's phone made asks for the children of her folder only.
        val listings = drive.requests.filter { it.startsWith("GET /drive/v3/files ") }
        assertTrue(listings.isNotEmpty())
        assertTrue(listings.toString(), listings.all { it.contains("'other-family' in parents") })
    }

    @Test
    fun aFileOfTheFolderThatIsNotAWholeDayIsLeftOut() {
        drive.put("family", "notes.json", "{\"hello\": 1}")
        drive.put("family", "broken.json", "not json")
        // A day whose clip is not in the folder.
        drive.put("family", "2026-03-09 Bob.json", "{\"date\":\"2026-03-09\",\"author\":\"Bob\",\"clip\":{\"file\":\"2026-03-09 Bob.mp4\",\"startMs\":0,\"endMs\":1000}}")
        remote("family").pushDay(JournalDay(day, clipA, "Alice"))

        assertEquals(listOf(day), remote("family").fetchDays().map { it.date })
    }

    @Test
    fun aDayWrittenBeforeTheSecondsWereSentIsStillRead() {
        val old = JournalDay(day, clipA, "Alice")
        drive.put("family", "2026-03-04 Alice.json", encodeDay(old).toString())

        assertEquals(listOf(old), remote("family").fetchDays())
    }

    @Test
    fun offlineTheDayStaysOnThePhoneNotSentThenGoesAtTheNextSyncClipFirst() = runBlocking {
        val unreachable = ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { "http://127.0.0.1:${it.localPort}" }
        val local = MemoryLocal()
        val offline = phone("family", url = unreachable, local = local)
        offline.journal.fill(day, clipA, "Alice")

        assertFalse(offline.journal.pushPending())
        offline.journal.syncOnOpen()
        assertTrue(local.saved.getValue(day).pending)
        assertTrue(offline.journal.days.value.getValue(day).pending)
        // Nothing is in the folder, the day's file included.
        assertTrue(drive.files.isEmpty())
        assertNull(offline.seconds.listFiles()?.firstOrNull { it.extension == "mp4" })

        // The network is back: the app's next sync sends the day kept on the phone, its clip first.
        val online = phone("family", local = local)
        online.journal.syncOnOpen()
        assertFalse(local.saved.getValue(day).pending)
        assertEquals(listOf("2026-03-04 Alice.mp4", "2026-03-04 Alice.json"), drive.uploads)
    }

    @Test
    fun withNoFolderChosenOrNoGoogleAccessEveryCallFailsAndNothingIsSent() {
        val noAccess = remote("family", DriveToken { throw IOException("not signed in") })
        listOf(remote(null), remote(""), noAccess).forEach { journal ->
            assertThrows(IOException::class.java) { journal.fetchDays() }
            assertThrows(IOException::class.java) { journal.pushDay(JournalDay(day, clipA, "Alice")) }
        }
        assertTrue(drive.requests.isEmpty())
    }

    @Test
    fun aDriveErrorFailsTheCallInsteadOfReadingAnEmptyFolder() {
        val answers = remote("family", DriveToken { "token" }, "${drive.url}/missing")
        assertThrows(IOException::class.java) { answers.fetchDays() }
    }

    @Test
    fun aFileNameKeepsTheAuthorReadableAndSafeOnAnyDisk() {
        assertEquals("2026-03-04 Léa.json", dayFileName(day, "Léa"))
        assertEquals("2026-03-04 A_B.json", dayFileName(day, "A/B"))
        assertEquals("2026-03-04 Léa.mp4", clipFileName(day, "Léa"))
        assertEquals("2026-03-04 A_B.mp4", clipFileName(day, "A/B"))
    }
}
