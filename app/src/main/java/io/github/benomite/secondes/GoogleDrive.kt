package io.github.benomite.secondes

import android.app.Activity
import android.content.Intent
import android.content.IntentSender
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The only Google scope the app asks for: the Drive files it created or the user picked, nothing else of the Drive. */
const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"

/** What asking Google for the drive.file access gave. */
sealed interface DriveAuthorization {
    data class Granted(val accessToken: String) : DriveAuthorization

    /** The user has to sign in, or consent, on Google's own screen first. */
    data class NeedsConsent(val intentSender: IntentSender) : DriveAuthorization

    data object Failed : DriveAuthorization
}

/** Google sign-in, through the authorization of the [DRIVE_FILE_SCOPE] scope only. */
class GoogleAuthorization(private val activity: Activity) {
    private val client = Identity.getAuthorizationClient(activity)
    private val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DRIVE_FILE_SCOPE))).build()

    /** Asks for the access: granted without a screen once the user has signed in and consented. */
    suspend fun authorize(): DriveAuthorization = suspendCancellableCoroutine { done ->
        client.authorize(request)
            .addOnSuccessListener { done.resume(authorizationOf(it)) }
            .addOnFailureListener { done.resume(DriveAuthorization.Failed) }
    }

    /** The access token Google's sign-in screen returned in [data]; null when it was cancelled or failed. */
    fun tokenFrom(data: Intent?): String? = if (data == null) null else try {
        client.getAuthorizationResultFromIntent(data).accessToken
    } catch (e: ApiException) {
        null
    }

    private fun authorizationOf(result: AuthorizationResult): DriveAuthorization {
        val token = result.accessToken
        val consent = result.pendingIntent
        return when {
            result.hasResolution() && consent != null -> DriveAuthorization.NeedsConsent(consent.intentSender)
            token != null -> DriveAuthorization.Granted(token)
            else -> DriveAuthorization.Failed
        }
    }
}

/** The journal's folders on Google Drive, through its REST API, with an access token for [DRIVE_FILE_SCOPE]. */
class DriveFolders(private val baseUrl: String = "https://www.googleapis.com/drive/v3") {
    /**
     * Creates a folder named [name] in the folder [parentId] the user chose in their Drive, or at its root when null;
     * its id, or an IOException.
     */
    fun create(accessToken: String, name: String, parentId: String? = null): String {
        val body = JSONObject().put("name", name).put("mimeType", FOLDER_MIME_TYPE)
        parentId?.let { body.put("parents", JSONArray().put(it)) }
        val answer = send("POST", "files?fields=id&supportsAllDrives=true", accessToken, body, "the folder creation")
        return createdFolderIdOf(answer) ?: throw IOException("Drive answered no folder id")
    }

    /** Renames the folder [folderId] to [name], for every member who shares it; an IOException when Drive refused. */
    fun rename(accessToken: String, folderId: String, name: String) {
        // HttpURLConnection cannot send PATCH itself: Drive takes the method from the override header.
        send(
            "POST", "files/${URLEncoder.encode(folderId, "UTF-8")}?fields=id&supportsAllDrives=true", accessToken,
            JSONObject().put("name", name), "the folder renaming", methodOverride = "PATCH",
        )
    }

    /** Whether the folder [folderId] can still be opened; [FolderAccess.UNKNOWN] when Drive cannot be asked. */
    fun access(accessToken: String, folderId: String): FolderAccess = state(accessToken, folderId).access

    /** Whether the folder [folderId] can still be opened, and its name; [FolderAccess.UNKNOWN] when Drive cannot be asked. */
    fun state(accessToken: String, folderId: String): FolderState {
        val connection = try {
            open("files/${URLEncoder.encode(folderId, "UTF-8")}?fields=id,name,trashed&supportsAllDrives=true", accessToken)
        } catch (e: IOException) {
            return FolderState(FolderAccess.UNKNOWN)
        }
        return try {
            val code = connection.responseCode
            val answer = if (code in 200..299) connection.inputStream.bufferedReader().use { it.readText() } else null
            folderStateOf(code, answer)
        } catch (e: IOException) {
            FolderState(FolderAccess.UNKNOWN)
        } finally {
            connection.disconnect()
        }
    }

    private fun send(
        method: String,
        path: String,
        accessToken: String,
        body: JSONObject,
        what: String,
        methodOverride: String? = null,
    ): String {
        val connection = open(path, accessToken)
        try {
            connection.requestMethod = method
            methodOverride?.let { connection.setRequestProperty("X-HTTP-Method-Override", it) }
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("Drive answered HTTP $code to $what")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun open(path: String, accessToken: String): HttpURLConnection {
        val connection = URL("${baseUrl.trimEnd('/')}/$path").openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.setRequestProperty("Authorization", "Bearer $accessToken")
        return connection
    }

    private companion object {
        const val TIMEOUT_MS = 10_000
        const val FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"
    }
}

/** The id in Drive's answer to a folder creation; null when the answer has none. */
fun createdFolderIdOf(answer: String): String? = try {
    JSONObject(answer).optString("id").takeIf { it.isNotBlank() }
} catch (e: JSONException) {
    null
}

/**
 * What Drive's answer to reading the folder says of it. Drive answers 404 for a folder deleted, or no longer shared
 * with the account; a folder in the trash is lost too. Any other failure (expired sign-in, quota, server) and an
 * answer that cannot be read decide nothing.
 */
fun folderAccessOf(httpCode: Int, answer: String?): FolderAccess = when {
    httpCode == HttpURLConnection.HTTP_NOT_FOUND -> FolderAccess.LOST
    httpCode !in 200..299 || answer == null -> FolderAccess.UNKNOWN
    else -> try {
        val folder = JSONObject(answer)
        when {
            !folder.has("id") -> FolderAccess.UNKNOWN
            folder.optBoolean("trashed", false) -> FolderAccess.LOST
            else -> FolderAccess.OPEN
        }
    } catch (e: JSONException) {
        FolderAccess.UNKNOWN
    }
}

/** What Drive's answer to reading the folder says of it: [folderAccessOf], and its name when the folder opens. */
fun folderStateOf(httpCode: Int, answer: String?): FolderState {
    val access = folderAccessOf(httpCode, answer)
    if (access != FolderAccess.OPEN || answer == null) return FolderState(access)
    val name = try {
        JSONObject(answer).optString("name").takeIf { it.isNotBlank() }
    } catch (e: JSONException) {
        null
    }
    return FolderState(access, name)
}
