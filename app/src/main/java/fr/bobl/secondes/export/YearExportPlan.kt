package fr.bobl.secondes.export

import io.github.benomite.secondes.JournalDay
import io.github.benomite.secondes.SecondWindow
import io.github.benomite.secondes.firstName
import io.github.benomite.secondes.memberJoinOrder
import io.github.benomite.secondes.missingDays
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** One second of the diary: the day it belongs to, the video holding it and the second chosen in it. */
data class DatedClip(val date: LocalDate, val videoUri: String, val window: SecondWindow)

/** A clip as it goes into the film: its video, its second, and the date text drawn on it, if any. */
data class PlannedClip(val videoUri: String, val window: SecondWindow, val label: String?)

/** Length of each clip in the film, in milliseconds. */
const val CLIP_DURATION_MS = 1_000L

val defaultDateFormatter: DateTimeFormatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/**
 * The days a film is made of. A journal has no calendar of its own: its film can be made at any time, from all its
 * days or from a span of dates; a year is one such span.
 */
sealed interface FilmSpan {
    /** Whether [date] falls in the span. */
    operator fun contains(date: LocalDate): Boolean

    /** All the days of the journal. */
    data object All : FilmSpan {
        override fun contains(date: LocalDate) = true
    }

    /** The dates from [from] to [to], both included; given the other way round, they are put in order. */
    data class Dates(val from: LocalDate, val to: LocalDate) : FilmSpan {
        val first: LocalDate get() = minOf(from, to)
        val last: LocalDate get() = maxOf(from, to)

        /** True when the span is exactly one calendar year, January 1st to December 31st. */
        val isYear: Boolean get() = first.dayOfYear == 1 && last == first.withDayOfYear(first.lengthOfYear())

        override fun contains(date: LocalDate) = !date.isBefore(first) && !date.isAfter(last)
    }

    companion object {
        /** The calendar year [year] as a span. */
        fun year(year: Int): Dates = Dates(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
    }
}

/**
 * The clips of the journal's days that fall in [span], in date order. A day without a clip is not in the
 * journal, so it is simply absent: the film goes from one filled day to the next.
 */
fun spanClips(days: Collection<JournalDay>, span: FilmSpan): List<DatedClip> =
    days.filter { it.date in span }
        .sortedBy { it.date }
        .map { DatedClip(it.date, it.clip.videoUri, it.clip.window) }

/**
 * The spans the export screen offers at once: all the days first, then each year the journal has a day in, latest
 * first. Any other span of dates is chosen on the screen.
 */
fun filmSpans(days: Collection<JournalDay>): List<FilmSpan> =
    listOf(FilmSpan.All) + days.map { it.date.year }.distinct().sortedDescending().map { FilmSpan.year(it) }

/** The clips of [clips] split into those whose video [isReadable] on this phone, and the others. */
fun splitReadable(clips: List<DatedClip>, isReadable: (String) -> Boolean): Pair<List<DatedClip>, List<DatedClip>> =
    clips.partition { isReadable(it.videoUri) }

/**
 * The clips of the film, in date order whatever the order of [clips]; days without a clip are
 * simply absent. Clips of the same day keep their input order. With [dateOverlay] off, no clip
 * carries a label, so no text is drawn.
 */
fun planYearFilm(
    clips: List<DatedClip>,
    dateOverlay: Boolean,
    formatter: DateTimeFormatter = defaultDateFormatter,
): List<PlannedClip> =
    clips.sortedBy { it.date }.map { clip ->
        PlannedClip(clip.videoUri, clip.window, if (dateOverlay) formatter.format(clip.date) else null)
    }

/** A member's share of the film: their first name, their place in the journal's join order (for their color) and their seconds. */
data class MemberShare(val name: String, val joinOrder: Int, val seconds: Int)

/** What the export screen tells about a span before the export: its seconds, each member's share, the empty days skipped. */
data class FilmStats(val seconds: Int, val shares: List<MemberShare>, val emptyDays: Int)

/**
 * The stats of [span] in the journal's [days]. The empty days are those of the span with no clip, from the journal's
 * start (its first filled day: the days before it are not missed) up to [today] (the days to come are not empty
 * yet); the film skips them. Members are in join order.
 */
fun filmStats(days: Collection<JournalDay>, span: FilmSpan, today: LocalDate): FilmStats {
    val inSpan = days.filter { it.date in span }
    val order = memberJoinOrder(days.map { it.author to it.date })
    val shares = inSpan.groupBy { it.author }
        .map { (author, theirs) -> MemberShare(firstName(author), order.getValue(author), theirs.size) }
        .sortedBy { it.joinOrder }
    val start = days.minOfOrNull { it.date } ?: return FilmStats(0, shares, 0)
    val first = if (span is FilmSpan.Dates) maxOf(span.first, start) else start
    val last = if (span is FilmSpan.Dates) minOf(span.last, today) else today
    val filled = inSpan.map { it.date }.toSet()
    val empty = if (last.isBefore(first)) 0 else missingDays(filled, first, last).size
    return FilmStats(inSpan.size, shares, empty)
}

/** The length of a film of [seconds] seconds, as "4 min 49", or "45 s" under a minute. */
fun filmLength(seconds: Int): String =
    if (seconds < 60) "$seconds s" else "${seconds / 60} min ${(seconds % 60).toString().padStart(2, '0')}"

/** The day the export has reached out of [total] clips, given the [percent] of the film built: 0 before the start, [total] at 100. */
fun dayReached(percent: Int, total: Int): Int = ((percent.coerceIn(0, 100) * total + 99) / 100).coerceIn(0, total)
