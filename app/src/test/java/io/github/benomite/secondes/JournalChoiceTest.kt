package io.github.benomite.secondes

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class JournalChoiceTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("journal-test", Context.MODE_PRIVATE)

    private val trip = StoredJournal("folder-1", "Our trip", JournalOrigin.JOINED)
    private val family = StoredJournal("folder-2", "Family", JournalOrigin.CREATED)

    @Test
    fun aFreshInstallHasNoJournalAndAsksToSignIn() {
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())
        assertNull(JournalPrefs(prefs).current())
        val selection = JournalSelection(JournalPrefs(prefs))
        assertEquals(JournalScreen.SignIn, selection.screen)

        selection.signedIn()
        assertEquals(JournalScreen.Choose, selection.screen)
    }

    @Test
    fun aJoinedJournalOpensAndIsOpenedDirectlyOnTheNextLaunch() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.signedIn()

        assertTrue(selection.joined("folder-1", "Our trip"))
        assertEquals(JournalScreen.Open(trip), selection.screen)

        // Killed and relaunched: the same journal, with no sign-in and no choice.
        assertEquals(JournalScreen.Open(trip), JournalSelection(JournalPrefs(prefs)).screen)
    }

    @Test
    fun aCreatedJournalCarriesTheNameTheUserTypedExplainsTheSharingThenOpens() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.signedIn()
        selection.startCreating()
        assertEquals(JournalScreen.Create, selection.screen)

        assertTrue(selection.created("folder-2", "Family"))
        assertEquals(JournalScreen.Share(family), selection.screen)

        selection.openShared()
        assertEquals(JournalScreen.Open(family), selection.screen)
        assertEquals(JournalScreen.Open(family), JournalSelection(JournalPrefs(prefs)).screen)
    }

    @Test
    fun aNewOrJoinedJournalIsAddedAndTheOthersStay() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")
        // From the open journal, at any time: start another one, then join a third.
        selection.showList()
        selection.startCreating()
        selection.created("folder-2", "Family")
        selection.showList()
        selection.joined("folder-3", "Friends")

        val friends = StoredJournal("folder-3", "Friends", JournalOrigin.JOINED)
        assertEquals(listOf(trip, family, friends), selection.journals)
        assertEquals(listOf(trip, family, friends), JournalPrefs(prefs).journals())
        assertEquals(JournalScreen.Open(friends), selection.screen)
    }

    @Test
    fun theListSwitchesFromOneJournalToAnotherAndTheLastOneShownOpensOnTheNextLaunch() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")
        selection.created("folder-2", "Family")

        selection.showList()
        assertEquals(JournalScreen.Journals, selection.screen)
        assertTrue(selection.open("folder-1"))
        assertEquals(JournalScreen.Open(trip), selection.screen)
        assertEquals(JournalScreen.Open(trip), JournalSelection(JournalPrefs(prefs)).screen)

        assertFalse(selection.open("not-on-this-phone"))
        assertEquals(JournalScreen.Open(trip), selection.screen)
    }

    @Test
    fun backFromTheListOrTheCreationGoesToTheJournalShown() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")
        selection.showList()
        selection.startCreating()

        selection.back()
        assertEquals(JournalScreen.Journals, selection.screen)
        selection.back()
        assertEquals(JournalScreen.Open(trip), selection.screen)
    }

    @Test
    fun aRenamedJournalKeepsItsNewNameAcrossLaunches() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")

        assertTrue(selection.renamed("folder-1", "Summer"))
        val renamed = trip.copy(name = "Summer")
        assertEquals(JournalScreen.Open(renamed), selection.screen)
        assertEquals(listOf(renamed), JournalPrefs(prefs).journals())
    }

    @Test
    fun aNameChangedInDriveByAnotherMemberIsTakenAtTheNextCheck() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")

        selection.accessChecked(trip, FolderState(FolderAccess.OPEN, "Renamed by Tom"))

        val renamed = trip.copy(name = "Renamed by Tom")
        assertEquals(JournalScreen.Open(renamed), selection.screen)
        assertEquals(renamed, JournalPrefs(prefs).current())
        // No name in the answer leaves the name as it is.
        selection.accessChecked(renamed, FolderState(FolderAccess.UNKNOWN))
        assertEquals(renamed, JournalPrefs(prefs).current())
    }

    @Test
    fun aJournalIsClosedThenReopenedAndStaysReadable() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")

        assertTrue(selection.setClosed("folder-1", true))
        val closed = trip.copy(closed = true)
        assertEquals(JournalScreen.Open(closed), selection.screen)
        assertEquals(listOf(closed), JournalPrefs(prefs).journals())
        // Relaunched, the closed journal still opens: it stays readable.
        assertEquals(JournalScreen.Open(closed), JournalSelection(JournalPrefs(prefs)).screen)

        assertTrue(selection.setClosed("folder-1", false))
        assertEquals(listOf(trip), JournalPrefs(prefs).journals())
    }

    @Test
    fun removingAJournalForgetsItOnThisPhoneOnlyAndKeepsTheOthers() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")
        selection.created("folder-2", "Family")
        selection.openShared()

        assertTrue(selection.removed("folder-2"))
        assertEquals(listOf(trip), selection.journals)
        assertEquals(JournalScreen.Journals, selection.screen)
        assertEquals(trip, JournalPrefs(prefs).current())

        assertTrue(selection.removed("folder-1"))
        assertEquals(JournalScreen.Choose, selection.screen)
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())
    }

    @Test
    fun aJournalMadeBeforeThisChangeIsTheOneJournalOfTheList() {
        // What a phone set up with one journal stored.
        prefs.edit()
            .putString(JournalPrefs.KEY_FOLDER_ID, "old-folder")
            .putString(JournalPrefs.KEY_NAME, "secondes")
            .putString(JournalPrefs.KEY_ORIGIN, "CREATED")
            .commit()
        val old = StoredJournal("old-folder", "secondes", JournalOrigin.CREATED)

        assertEquals(listOf(old), JournalPrefs(prefs).journals())
        val selection = JournalSelection(JournalPrefs(prefs))
        assertEquals(JournalScreen.Open(old), selection.screen)

        // A journal added next joins it in the list.
        selection.joined("folder-1", "Our trip")
        assertEquals(listOf(old, trip), JournalPrefs(prefs).journals())
    }

    @Test
    fun aLostFolderSaysSoAndAnotherJournalCanBeOpenedCreatedOrJoined() {
        JournalSelection(JournalPrefs(prefs)).joined("gone", "Old journal")
        val selection = JournalSelection(JournalPrefs(prefs))
        val old = StoredJournal("gone", "Old journal", JournalOrigin.JOINED)

        selection.accessChecked(old, FolderState(FolderAccess.LOST))
        assertEquals(JournalScreen.AccessLost(old), selection.screen)

        assertTrue(selection.joined("other", "Other journal"))
        val other = StoredJournal("other", "Other journal", JournalOrigin.JOINED)
        assertEquals(JournalScreen.Open(other), selection.screen)
        assertEquals(other, JournalPrefs(prefs).current())
        assertEquals(listOf(old, other), JournalPrefs(prefs).journals())
    }

    @Test
    fun anOpenOrUndecidedFolderKeepsTheJournalOpen() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("folder-1", "Our trip")

        selection.accessChecked(trip, FolderState(FolderAccess.OPEN))
        assertEquals(JournalScreen.Open(trip), selection.screen)
        selection.accessChecked(trip, FolderState(FolderAccess.UNKNOWN))
        assertEquals(JournalScreen.Open(trip), selection.screen)
    }

    @Test
    fun aLateAnswerAboutAnotherJournalChangesNothing() {
        val selection = JournalSelection(JournalPrefs(prefs))
        selection.joined("old", "Old")
        selection.joined("new", "New")

        selection.accessChecked(StoredJournal("old", "Old", JournalOrigin.JOINED), FolderState(FolderAccess.LOST))
        assertEquals(JournalScreen.Open(StoredJournal("new", "New", JournalOrigin.JOINED)), selection.screen)
    }

    @Test
    fun anUnreadableOrPartialStoredJournalIsNoJournal() {
        prefs.edit().putString(JournalPrefs.KEY_FOLDER_ID, "folder-1").commit()
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())

        prefs.edit().putString(JournalPrefs.KEY_ORIGIN, "SOMETHING_ELSE").commit()
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())

        prefs.edit().putInt(JournalPrefs.KEY_FOLDER_ID, 3).putString(JournalPrefs.KEY_ORIGIN, "JOINED").commit()
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())
        assertEquals(JournalScreen.SignIn, JournalSelection(JournalPrefs(prefs)).screen)

        prefs.edit().putString(JournalPrefs.KEY_JOURNALS, "not a list").commit()
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())
    }

    @Test
    fun theListOfJournalsReadsBackWhole() {
        val journals = listOf(trip, family.copy(closed = true))
        assertEquals(journals, decodeJournals(encodeJournals(journals)))
        // A journal without its folder or its origin is left out, the others are kept.
        assertEquals(
            listOf(trip),
            decodeJournals("""[{"name":"no folder","origin":"JOINED"},{"folderId":"folder-1","name":"Our trip","origin":"JOINED"}]"""),
        )
    }

    @Test
    fun aJournalThatCannotBeSavedChangesNothing() {
        val failing = FailingPrefs(prefs)
        val selection = JournalSelection(JournalPrefs(failing))
        selection.signedIn()

        assertFalse(selection.joined("folder-1", "Our trip"))
        assertFalse(selection.created("folder-2", "Family"))
        assertEquals(JournalScreen.Choose, selection.screen)
        assertEquals(emptyList<StoredJournal>(), JournalPrefs(prefs).journals())
    }

    /** Preferences whose writes never reach the disk. */
    private class FailingPrefs(private val real: SharedPreferences) : SharedPreferences by real {
        override fun edit(): SharedPreferences.Editor = FailingEditor()

        /** Records nothing and fails to commit; returns itself so that a chained commit() still reaches this one. */
        private class FailingEditor : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit() = false
            override fun apply() {}
        }
    }
}
