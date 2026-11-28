package io.github.benomite.secondes

import android.content.Context
import java.io.File
import java.time.LocalDate

/** What the reminder needs from a journal: the days that have a clip, by any member. */
fun interface FilledDaysSource {
    /** The filled days, or null when the journal cannot be read (then no reminder is sent for it). */
    fun filledDays(): Set<LocalDate>?
}

/**
 * A journal kept on this phone: the days in [journal], this member's and those of the others brought from its Drive
 * folder. A journal file that cannot be read is left as it is and reads as null.
 */
class StoredJournalDays(private val journal: FileLocalJournal) : FilledDaysSource {
    override fun filledDays(): Set<LocalDate>? = journal.read()?.keys

    companion object {
        /** The journals of [prefs] that are open, each with its days in [filesDir]; a closed journal sends no reminder. */
        fun openJournals(prefs: JournalPrefs, filesDir: File): List<FilledDaysSource> =
            prefs.journals().filterNot { it.closed }.map { StoredJournalDays(FileLocalJournal(journalDaysFile(filesDir, it.folderId))) }

        fun openJournals(context: Context): List<FilledDaysSource> = openJournals(JournalPrefs.of(context), context.filesDir)
    }
}
