package io.github.benomite.secondes

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** How this phone came to the journal: it created the folder, or picked one shared with it. */
enum class JournalOrigin { CREATED, JOINED }

/**
 * A journal kept on this phone: a Google Drive folder, by id, with its name as Drive gives it. A [closed] journal
 * sends no reminder; it stays readable and its film can still be made.
 */
data class StoredJournal(val folderId: String, val name: String, val origin: JournalOrigin, val closed: Boolean = false)

/**
 * The journals kept on this phone and the one it shows, kept across launches. A phone set up before it could hold
 * several journals stored one, under [KEY_FOLDER_ID], [KEY_NAME] and [KEY_ORIGIN]: it reads as a list of that one.
 */
class JournalPrefs(private val prefs: SharedPreferences) {
    /** The journals of this phone, in the order they came; empty when none is stored or what is stored cannot be read. */
    fun journals(): List<StoredJournal> = try {
        val list = prefs.getString(KEY_JOURNALS, null)
        if (list == null) listOfNotNull(legacy()) else decodeJournals(list)
    } catch (e: ClassCastException) {
        emptyList()
    }

    /** The journal the phone shows: the one last opened, else the first one; null when there is none. */
    fun current(): StoredJournal? {
        val journals = journals()
        val id = try {
            prefs.getString(KEY_CURRENT, null)
        } catch (e: ClassCastException) {
            null
        }
        return journals.find { it.folderId == id } ?: journals.firstOrNull()
    }

    /** Adds [journal], or replaces the one of the same folder, and shows it; false when not written, then nothing changed. */
    fun add(journal: StoredJournal): Boolean {
        val journals = journals()
        val next = if (journals.any { it.folderId == journal.folderId }) {
            journals.map { if (it.folderId == journal.folderId) journal else it }
        } else {
            journals + journal
        }
        return write(next, journal.folderId)
    }

    /** Replaces the journal of [journal]'s folder; false when there is none, or it could not be written. */
    fun update(journal: StoredJournal): Boolean {
        val journals = journals()
        if (journals.none { it.folderId == journal.folderId }) return false
        return write(journals.map { if (it.folderId == journal.folderId) journal else it }, current()?.folderId)
    }

    /** Shows the journal of [folderId]; false when there is none, or it could not be written. */
    fun select(folderId: String): Boolean {
        val journals = journals()
        if (journals.none { it.folderId == folderId }) return false
        return write(journals, folderId)
    }

    /**
     * Forgets the journal of [folderId] on this phone, and nothing else: its Drive folder and every member's days in
     * it stay as they are, and so does its days file here. False when it could not be written.
     */
    fun remove(folderId: String): Boolean {
        val next = journals().filterNot { it.folderId == folderId }
        val current = current()?.folderId?.takeIf { it != folderId } ?: next.firstOrNull()?.folderId
        return write(next, current)
    }

    private fun write(journals: List<StoredJournal>, current: String?): Boolean = prefs.edit()
        .putString(KEY_JOURNALS, encodeJournals(journals))
        .putString(KEY_CURRENT, current)
        // The single journal of before is in the list now.
        .remove(KEY_FOLDER_ID)
        .remove(KEY_NAME)
        .remove(KEY_ORIGIN)
        .commit()

    /** The one journal stored before a phone held several; null when there is none or it cannot be read whole. */
    private fun legacy(): StoredJournal? {
        val id = prefs.getString(KEY_FOLDER_ID, null)?.takeIf { it.isNotBlank() }
        val origin = prefs.getString(KEY_ORIGIN, null)?.let(::originOf)
        return if (id == null || origin == null) null else StoredJournal(id, prefs.getString(KEY_NAME, null).orEmpty(), origin)
    }

    companion object {
        const val FILE = "journal"
        const val KEY_JOURNALS = "journals"
        const val KEY_CURRENT = "current"

        // The single journal of before.
        const val KEY_FOLDER_ID = "folder_id"
        const val KEY_NAME = "name"
        const val KEY_ORIGIN = "origin"

        fun of(context: Context) = JournalPrefs(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))
    }
}

private fun originOf(name: String): JournalOrigin? = JournalOrigin.entries.find { it.name == name }

/** The journals as a JSON array: `[{"folderId", "name", "origin", "closed"}]`. */
fun encodeJournals(journals: List<StoredJournal>): String {
    val array = JSONArray()
    journals.forEach {
        array.put(JSONObject().put("folderId", it.folderId).put("name", it.name).put("origin", it.origin.name).put("closed", it.closed))
    }
    return array.toString()
}

/** The journals held by [text]; one that lacks its folder or its origin is left out, and unreadable text holds none. */
fun decodeJournals(text: String): List<StoredJournal> = try {
    val array = JSONArray(text)
    (0 until array.length()).mapNotNull { i ->
        val json = array.optJSONObject(i) ?: return@mapNotNull null
        val id = json.optString("folderId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val origin = originOf(json.optString("origin")) ?: return@mapNotNull null
        StoredJournal(id, json.optString("name"), origin, json.optBoolean("closed", false))
    }.distinctBy { it.folderId }
} catch (e: JSONException) {
    emptyList()
}

/** The file, in the app's private files, where the days of the journal held before a phone held several were kept. */
const val LEGACY_JOURNAL_FILE = "journal.json"

/**
 * The file, in [filesDir], where the days of the journal of [folderId] are kept. The days kept before a phone held
 * several journals ([LEGACY_JOURNAL_FILE]) are moved, untouched, to the first journal asking for its file: on a phone
 * set up before, that is its one journal, shown at the first launch.
 */
fun journalDaysFile(filesDir: File, folderId: String): File {
    val file = File(filesDir, "journal-${folderId.replace(Regex("[^A-Za-z0-9_-]"), "_")}.json")
    val legacy = File(filesDir, LEGACY_JOURNAL_FILE)
    if (!file.exists() && legacy.exists()) legacy.renameTo(file)
    return file
}

/** Whether a journal's folder can still be opened, as Drive answered. */
enum class FolderAccess {
    OPEN,

    /** The folder is deleted, in the trash, or no longer shared with this account. */
    LOST,

    /** Drive could not be asked, or its answer says neither: nothing is decided. */
    UNKNOWN,
}

/** What Drive said of a journal's folder: whether it opens, and its name there, when it said it. */
data class FolderState(val access: FolderAccess, val name: String? = null)

/** What the app shows before, or instead of, the journal. */
sealed interface JournalScreen {
    /** First launch: the app's name, its promise, and Google sign-in. */
    data object SignIn : JournalScreen

    /** Signed in, no journal on the phone: create one or join one. */
    data object Choose : JournalScreen

    /** The journals of the phone: open, rename, close, reopen or remove one; create or join another. */
    data object Journals : JournalScreen

    /** A new journal: its name, and where its folder goes in the user's Drive. */
    data object Create : JournalScreen

    /** A journal was just created: how to share its folder with the others. */
    data class Share(val journal: StoredJournal) : JournalScreen

    /** A journal itself. */
    data class Open(val journal: StoredJournal) : JournalScreen

    /** The journal's folder can no longer be opened: join or create another one. */
    data class AccessLost(val journal: StoredJournal) : JournalScreen
}

/**
 * The journals of the phone and the screen shown: a phone with a journal opens the one it showed last; otherwise it
 * signs in, then creates or joins one. A journal created or joined is added to the others, which stay.
 */
class JournalSelection(private val prefs: JournalPrefs) {
    var journals by mutableStateOf(prefs.journals())
        private set

    var screen by mutableStateOf(prefs.current()?.let { JournalScreen.Open(it) } ?: JournalScreen.SignIn)
        private set

    /** Google sign-in succeeded: a phone with no journal yet is asked to create or join one. */
    fun signedIn() {
        if (screen == JournalScreen.SignIn) screen = JournalScreen.Choose
    }

    /** Shows the journals of the phone. */
    fun showList() {
        screen = if (journals.isEmpty()) JournalScreen.Choose else JournalScreen.Journals
    }

    /** Asks for the new journal's name and place. */
    fun startCreating() {
        screen = JournalScreen.Create
    }

    /** Leaves the list, or the creation, for the journal shown, or for the list when there is none. */
    fun back() {
        val current = prefs.current()
        screen = when {
            screen == JournalScreen.Create && journals.isNotEmpty() -> JournalScreen.Journals
            current != null -> JournalScreen.Open(current)
            else -> JournalScreen.Choose
        }
    }

    /** Adds the folder created in Drive and explains how to share it; false, nothing changed, when it was not stored. */
    fun created(folderId: String, name: String): Boolean {
        val journal = StoredJournal(folderId, name, JournalOrigin.CREATED)
        if (!store(journal)) return false
        screen = JournalScreen.Share(journal)
        return true
    }

    /** Adds the folder picked in Drive and opens it; false, nothing changed, when it was not stored. */
    fun joined(folderId: String, name: String): Boolean {
        // A journal already on the phone, joined again, keeps how it came and whether it is closed.
        val known = journals.find { it.folderId == folderId }
        val journal = known?.copy(name = name) ?: StoredJournal(folderId, name, JournalOrigin.JOINED)
        if (!store(journal)) return false
        screen = JournalScreen.Open(journal)
        return true
    }

    /** Leaves the sharing explanation for the journal just created. */
    fun openShared() {
        (screen as? JournalScreen.Share)?.let { screen = JournalScreen.Open(it.journal) }
    }

    /** Opens the journal of [folderId]; false when it is not on the phone or could not be stored as the one shown. */
    fun open(folderId: String): Boolean {
        val journal = journals.find { it.folderId == folderId } ?: return false
        if (!prefs.select(folderId)) return false
        screen = JournalScreen.Open(journal)
        return true
    }

    /** The journal of [folderId] is named [name] now; false, nothing changed, when it could not be stored. */
    fun renamed(folderId: String, name: String): Boolean = change(folderId) { it.copy(name = name) }

    /** Closes the journal of [folderId], or reopens it; false, nothing changed, when it could not be stored. */
    fun setClosed(folderId: String, closed: Boolean): Boolean = change(folderId) { it.copy(closed = closed) }

    /**
     * Removes the journal of [folderId] from the phone, only: no Drive call is made, so its folder and the days of
     * every member stay in Drive. The other journals stay. False, nothing changed, when it could not be stored.
     */
    fun removed(folderId: String): Boolean {
        if (!prefs.remove(folderId)) return false
        journals = prefs.journals()
        val shown = screen
        if (shown is JournalScreen.Open && shown.journal.folderId == folderId ||
            shown is JournalScreen.AccessLost && shown.journal.folderId == folderId
        ) {
            screen = if (journals.isEmpty()) JournalScreen.Choose else JournalScreen.Journals
        } else if (journals.isEmpty() && shown == JournalScreen.Journals) {
            screen = JournalScreen.Choose
        }
        return true
    }

    /**
     * Drive answered [state] for [journal]'s folder: a lost folder, still the open journal, says so; a name changed in
     * Drive, by this member or another, becomes the journal's name here.
     */
    fun accessChecked(journal: StoredJournal, state: FolderState) {
        val name = state.name?.takeIf { it.isNotBlank() }
        if (name != null) {
            val known = journals.find { it.folderId == journal.folderId }
            if (known != null && known.name != name) change(journal.folderId) { it.copy(name = name) }
        }
        val shown = screen
        if (state.access == FolderAccess.LOST && shown is JournalScreen.Open && shown.journal.folderId == journal.folderId) {
            screen = JournalScreen.AccessLost(shown.journal)
        }
    }

    private fun store(journal: StoredJournal): Boolean {
        if (!prefs.add(journal)) return false
        journals = prefs.journals()
        return true
    }

    /** Stores [edit] of the journal of [folderId], and shows it on the screen that shows that journal. */
    private fun change(folderId: String, edit: (StoredJournal) -> StoredJournal): Boolean {
        val known = journals.find { it.folderId == folderId } ?: return false
        val changed = edit(known)
        if (!prefs.update(changed)) return false
        journals = prefs.journals()
        screen = when (val shown = screen) {
            is JournalScreen.Open -> if (shown.journal.folderId == folderId) JournalScreen.Open(changed) else shown
            is JournalScreen.Share -> if (shown.journal.folderId == folderId) JournalScreen.Share(changed) else shown
            is JournalScreen.AccessLost -> if (shown.journal.folderId == folderId) JournalScreen.AccessLost(changed) else shown
            else -> shown
        }
        return true
    }
}
