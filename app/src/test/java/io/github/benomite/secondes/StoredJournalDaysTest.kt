package io.github.benomite.secondes

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

// org.json and the shared preferences need Robolectric.
@RunWith(RobolectricTestRunner::class)
class StoredJournalDaysTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val prefs = JournalPrefs(
        RuntimeEnvironment.getApplication().getSharedPreferences("stored-journal-days-test", Context.MODE_PRIVATE),
    )

    private fun day(date: LocalDate, author: String) =
        JournalDay(date, SharedClip("content://$author/$date", SecondWindow(0)), author)

    private fun fileOf(folderId: String) = journalDaysFile(folder.root, folderId)

    @Test
    fun noJournalOnThePhoneHasNoJournalToRemind() {
        assertEquals(emptyList<FilledDaysSource>(), StoredJournalDays.openJournals(prefs, folder.root))
    }

    @Test
    fun theDaysOfEveryMemberAreRead() {
        val mine = day(LocalDate.of(2026, 11, 20), "Léa")
        val theirs = day(LocalDate.of(2026, 11, 22), "Tom")
        FileLocalJournal(fileOf("folder")).save(mapOf(mine.date to mine, theirs.date to theirs))

        assertEquals(setOf(mine.date, theirs.date), StoredJournalDays(FileLocalJournal(fileOf("folder"))).filledDays())
    }

    @Test
    fun aJournalWithNoDayYetHasNoFilledDay() {
        assertEquals(emptySet<LocalDate>(), StoredJournalDays(FileLocalJournal(fileOf("folder"))).filledDays())
    }

    @Test
    fun anUnreadableJournalReadsAsNoJournalAndIsLeftAsItIs() {
        val file = fileOf("folder")
        file.writeText("not a journal")

        assertNull(StoredJournalDays(FileLocalJournal(file)).filledDays())
        assertEquals("not a journal", file.readText())
        assertTrue(!File(folder.root, "${file.name}.unreadable").exists())
    }

    @Test
    fun eachJournalKeepsItsOwnDays() {
        val trip = day(LocalDate.of(2026, 7, 1), "Léa")
        val family = day(LocalDate.of(2026, 11, 2), "Tom")
        FileLocalJournal(fileOf("trip")).save(mapOf(trip.date to trip))
        FileLocalJournal(fileOf("family")).save(mapOf(family.date to family))

        assertEquals(setOf(trip.date), FileLocalJournal(fileOf("trip")).load().keys)
        assertEquals(setOf(family.date), FileLocalJournal(fileOf("family")).load().keys)
    }

    @Test
    fun theDaysKeptBeforeAPhoneHeldSeveralJournalsStayWithItsOneJournal() {
        // A phone set up before: one journal in the old keys, its days in journal.json.
        val old = day(LocalDate.of(2026, 3, 4), "Léa")
        FileLocalJournal(File(folder.root, LEGACY_JOURNAL_FILE)).save(mapOf(old.date to old))
        prefs.save(legacy = StoredJournal("old-folder", "secondes", JournalOrigin.CREATED))

        val journal = prefs.journals().single()
        assertEquals(StoredJournal("old-folder", "secondes", JournalOrigin.CREATED), journal)
        assertEquals(mapOf(old.date to old), FileLocalJournal(fileOf(journal.folderId)).load())
        assertFalse(File(folder.root, LEGACY_JOURNAL_FILE).exists())
        // A journal added later starts with no day.
        assertEquals(emptyMap<LocalDate, JournalDay>(), FileLocalJournal(fileOf("new-folder")).load())
    }

    @Test
    fun aClosedJournalSendsNoReminderAndAnOpenOneStill() {
        prefs.add(StoredJournal("open", "Open", JournalOrigin.CREATED))
        prefs.add(StoredJournal("closed", "Closed", JournalOrigin.JOINED, closed = true))
        // Both journals are 10 days behind; only the open one counts.
        val start = day(LocalDate.of(2026, 1, 1), "Léa")
        FileLocalJournal(fileOf("open")).save(mapOf(start.date to start))
        FileLocalJournal(fileOf("closed")).save(mapOf(start.date to start, LocalDate.of(2026, 1, 11) to day(LocalDate.of(2026, 1, 11), "Tom")))

        val sources = StoredJournalDays.openJournals(prefs, folder.root)
        assertEquals(1, sources.size)
        val today = LocalDate.of(2026, 1, 12)
        assertEquals(10, runBehindReminderCheck(NoReminderYet, sources, today, Instant.parse("2026-01-12T09:00:00Z")) { true })

        prefs.update(StoredJournal("open", "Open", JournalOrigin.CREATED, closed = true))
        val posted = mutableListOf<Int>()
        val sent = runBehindReminderCheck(
            NoReminderYet,
            StoredJournalDays.openJournals(prefs, folder.root),
            LocalDate.of(2026, 1, 12),
            Instant.parse("2026-01-12T09:00:00Z"),
        ) { posted += it; true }
        assertNull(sent)
        assertEquals(emptyList<Int>(), posted)
    }

    private object NoReminderYet : ReminderStore {
        override fun settings() = ReminderSettings()
        override fun lastSentAt(): Instant? = null
        override fun recordSent(at: Instant) {}
    }

    /** Stores [legacy] as a phone set up before it could hold several journals did. */
    private fun JournalPrefs.save(legacy: StoredJournal) {
        RuntimeEnvironment.getApplication().getSharedPreferences("stored-journal-days-test", Context.MODE_PRIVATE).edit()
            .putString(JournalPrefs.KEY_FOLDER_ID, legacy.folderId)
            .putString(JournalPrefs.KEY_NAME, legacy.name)
            .putString(JournalPrefs.KEY_ORIGIN, legacy.origin.name)
            .commit()
    }
}
