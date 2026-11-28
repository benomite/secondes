package io.github.benomite.secondes

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import org.junit.After
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GoogleDriveTest {
    private var server: ServerSocket? = null
    private val requests = CopyOnWriteArrayList<String>()
    private val bodies = CopyOnWriteArrayList<String>()

    @After
    fun stop() {
        server?.close()
        server = null
    }

    /** A local stand-in for Drive's REST API answering [code] and [body] to every request. */
    private fun drive(code: Int, body: String = ""): DriveFolders {
        val local = ServerSocket(0, 0, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!local.isClosed) {
                val socket = try {
                    local.accept()
                } catch (e: IOException) {
                    break
                }
                socket.use { answer(it, code, body) }
            }
        }
        server = local
        return DriveFolders("http://127.0.0.1:${local.localPort}/drive/v3")
    }

    private fun answer(socket: Socket, code: Int, body: String) {
        val input = BufferedReader(InputStreamReader(socket.getInputStream()))
        val requestLine = input.readLine() ?: return
        var authorization: String? = null
        var override: String? = null
        var length = 0
        while (true) {
            val header = input.readLine() ?: break
            if (header.isEmpty()) break
            val (name, value) = header.split(":", limit = 2).map { it.trim() }
            if (name.equals("Authorization", ignoreCase = true)) authorization = value
            if (name.equals("X-HTTP-Method-Override", ignoreCase = true)) override = value
            if (name.equals("Content-Length", ignoreCase = true)) length = value.toInt()
        }
        val received = CharArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(received, read, length - read)
            if (n < 0) break
            read += n
        }
        requests += "${requestLine.substringBeforeLast(" ")} $authorization"
        bodies += (override?.let { "$it " } ?: "") + String(received, 0, read)
        val bytes = body.toByteArray()
        val head = "HTTP/1.1 $code Status\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(head.toByteArray())
            write(bytes)
            flush()
        }
    }

    @Test
    fun theOnlyDriveScopeIsDriveFile() {
        assertEquals("https://www.googleapis.com/auth/drive.file", DRIVE_FILE_SCOPE)
    }

    @Test
    fun aFolderThatAnswersIsOpen() {
        assertEquals(FolderAccess.OPEN, drive(200, """{"id":"f1","trashed":false}""").access("token", "f1"))
        assertEquals(listOf("GET /drive/v3/files/f1?fields=id,name,trashed&supportsAllDrives=true Bearer token"), requests)
    }

    @Test
    fun anOpenFolderGivesItsNameAsDriveHasIt() {
        assertEquals(
            FolderState(FolderAccess.OPEN, "Our trip"),
            drive(200, """{"id":"f1","name":"Our trip","trashed":false}""").state("token", "f1"),
        )
        assertEquals(FolderState(FolderAccess.LOST), folderStateOf(404, null))
        assertEquals(FolderState(FolderAccess.OPEN, null), folderStateOf(200, """{"id":"f1","name":" "}"""))
    }

    @Test
    fun aFolderDeletedOrUnsharedIsLost() {
        assertEquals(FolderAccess.LOST, drive(404, """{"error":{"code":404}}""").access("token", "f1"))
    }

    @Test
    fun aFolderInTheTrashIsLost() {
        assertEquals(FolderAccess.LOST, drive(200, """{"id":"f1","trashed":true}""").access("token", "f1"))
    }

    @Test
    fun anyOtherFailureDecidesNothing() {
        assertEquals(FolderAccess.UNKNOWN, drive(401).access("token", "f1"))
        stop()
        assertEquals(FolderAccess.UNKNOWN, drive(500).access("token", "f1"))
        stop()
        assertEquals(FolderAccess.UNKNOWN, drive(200, "not json").access("token", "f1"))
        stop()
        assertEquals(FolderAccess.UNKNOWN, drive(200, """{"trashed":false}""").access("token", "f1"))
        stop()
        // Drive cannot be reached at all.
        assertEquals(FolderAccess.UNKNOWN, DriveFolders("http://127.0.0.1:1/drive/v3").access("token", "f1"))
    }

    @Test
    fun creatingAFolderGivesItsIdAndNamesItAsTheUserTypedIt() {
        assertEquals("new-id", drive(200, """{"id":"new-id"}""").create("token", "Summer 2027"))
        assertEquals(listOf("POST /drive/v3/files?fields=id&supportsAllDrives=true Bearer token"), requests)
        val body = JSONObject(bodies.single())
        assertEquals("Summer 2027", body.getString("name"))
        assertEquals("application/vnd.google-apps.folder", body.getString("mimeType"))
        // No place chosen: the root of the user's Drive.
        assertFalse(body.has("parents"))
    }

    @Test
    fun aFolderIsCreatedInThePlaceTheUserChose() {
        drive(200, """{"id":"new-id"}""").create("token", "Family", parentId = "parent-1")
        val body = JSONObject(bodies.single())
        assertEquals("Family", body.getString("name"))
        assertEquals("parent-1", body.getJSONArray("parents").getString(0))
    }

    @Test
    fun aFolderIsRenamedInDrive() {
        drive(200, """{"id":"f1"}""").rename("token", "f1", "New name")
        assertEquals(listOf("POST /drive/v3/files/f1?fields=id&supportsAllDrives=true Bearer token"), requests)
        assertEquals("PATCH", bodies.single().substringBefore(" "))
        assertEquals("New name", JSONObject(bodies.single().substringAfter(" ")).getString("name"))
    }

    @Test
    fun aFailedRenamingIsAnError() {
        assertTrue(runCatching { drive(403).rename("token", "f1", "New") }.exceptionOrNull() is IOException)
    }

    @Test
    fun aFailedCreationIsAnError() {
        assertTrue(runCatching { drive(403).create("token", "Ours") }.exceptionOrNull() is IOException)
        stop()
        assertTrue(runCatching { drive(200, "{}").create("token", "Ours") }.exceptionOrNull() is IOException)
    }

    @Test
    fun anAnswerWithoutIdHasNoFolderId() {
        assertNull(createdFolderIdOf("{}"))
        assertNull(createdFolderIdOf("""{"id":"  "}"""))
        assertNull(createdFolderIdOf("not json"))
    }
}
