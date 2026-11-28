package io.github.benomite.secondes

import android.content.Context
import java.io.File
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** #76: removing a journal from the phone deletes neither its Drive folder nor the days of the other members. */
@RunWith(RobolectricTestRunner::class)
class JournalRemovalAcceptanceTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun mainSources(): Map<String, String> {
        val root = listOf(File("src/main/java"), File("app/src/main/java")).first { it.isDirectory }
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.name to it.readText() }
    }

    /** The text of [source] from [start] up to the first [end] after it. */
    private fun between(source: String, start: String, end: String): String {
        val from = source.indexOf(start)
        assertTrue("'$start' not found", from >= 0)
        val to = source.indexOf(end, from + start.length)
        assertTrue("'$end' not found after '$start'", to >= 0)
        return source.substring(from, to)
    }

    @Test
    fun theAppNeverDeletesNorTrashesAnythingInDrive() {
        mainSources().forEach { (name, text) ->
            assertFalse("$name sends a DELETE", Regex(""""DELETE"""").containsMatchIn(text))
            assertFalse("$name puts something in the trash", Regex(""""trashed"\s*,\s*true""").containsMatchIn(text))
        }
    }

    @Test
    fun theRemovalPathMakesNoDriveCall() {
        val sources = mainSources()
        val removed = between(sources.getValue("JournalChoice.kt"), "fun removed(", "fun accessChecked(")
        val prefsRemove = between(sources.getValue("JournalChoice.kt"), "fun remove(", "private fun write(")
        val onRemove = between(sources.getValue("MainActivity.kt"), "onRemove = {", "onCreate = {")
        listOf(removed, prefsRemove, onRemove).forEach { path ->
            listOf("drive.", "DriveFolders", "RemoteJournal", "request(", "openConnection").forEach {
                assertFalse("the removal path calls $it:\n$path", path.contains(it))
            }
        }
    }

    @Test
    fun theOtherMembersDaysStayAfterTheJournalIsRemoved() {
        val prefs = JournalPrefs(RuntimeEnvironment.getApplication().getSharedPreferences("removal-test", Context.MODE_PRIVATE))
        val selection = JournalSelection(prefs)
        selection.joined("shared", "Shared")
        val file = journalDaysFile(folder.root, "shared")
        val theirs = JournalDay(LocalDate.of(2026, 11, 2), SharedClip("content://tom", SecondWindow(0)), "Tom")
        FileLocalJournal(file).save(mapOf(theirs.date to theirs))

        assertTrue(selection.removed("shared"))

        assertEquals(emptyList<StoredJournal>(), prefs.journals())
        // Nothing of it is deleted here either: joined again, its days are there.
        assertEquals(mapOf(theirs.date to theirs), FileLocalJournal(journalDaysFile(folder.root, "shared")).load())
    }
}
