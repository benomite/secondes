package io.github.benomite.secondes

import java.io.File
import java.io.IOException
import java.time.LocalDate

/** The journal as the family shares it, one day per date. Both calls throw [IOException] when it cannot be reached. */
interface RemoteJournal {
    fun fetchDays(): List<JournalDay>

    /** Writes [day], which then is that date's day for the family; returns the day as it was stored. */
    fun pushDay(day: JournalDay): JournalDay
}

/** Cuts a day's second out of the video it was chosen in, into a standalone video file. */
fun interface SecondCutter {
    /** Writes the second of [clip] to [output], replacing it, as an .mp4 of its own; throws [IOException] when it cannot. */
    fun cut(clip: SharedClip, output: File)
}

/** Where the journal's days are kept on the phone. [save] replaces them all at once, or throws [IOException]. */
interface LocalJournal {
    fun load(): Map<LocalDate, JournalDay>

    fun save(days: Map<LocalDate, JournalDay>)
}

/**
 * A day's clip as this phone plays it: the video holding it and the second in it. While the day is pending, the video
 * picked on this phone and the second chosen in it; once sent, or brought from the family's Drive folder, the second's
 * own file, kept on this phone, and that whole file.
 */
data class SharedClip(val videoUri: String, val window: SecondWindow)

/**
 * A day of the shared journal: its one clip and the name of the member who filled it.
 * [pending] is true while the day was filled on this phone and not yet sent to the family's Drive folder, its clip
 * included. [source] is the video picked on this phone the second was cut from, and the second chosen in it: kept on
 * this phone only, so the member can choose another second of it; null for a day filled on another phone.
 */
data class JournalDay(
    val date: LocalDate,
    val clip: SharedClip,
    val author: String,
    val pending: Boolean = false,
    val source: SharedClip? = null,
)
