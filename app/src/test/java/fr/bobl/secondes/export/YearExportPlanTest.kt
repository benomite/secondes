package fr.bobl.secondes.export

import io.github.benomite.secondes.JournalDay
import io.github.benomite.secondes.SecondWindow
import io.github.benomite.secondes.SharedClip
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YearExportPlanTest {
    private val jan1 = DatedClip(LocalDate.of(2026, 1, 1), "content://jan1", SecondWindow(0))
    private val jan4 = DatedClip(LocalDate.of(2026, 1, 4), "content://jan4", SecondWindow(2_000))
    private val mar9 = DatedClip(LocalDate.of(2026, 3, 9), "content://mar9", SecondWindow(500))
    private val iso = DateTimeFormatter.ISO_LOCAL_DATE

    private fun day(date: LocalDate, uri: String = "content://$date", startMs: Long = 0) =
        JournalDay(date, SharedClip(uri, SecondWindow(startMs)), "Léa")

    @Test
    fun putsTheClipsInDateOrderWhateverTheInputOrder() {
        val plan = planYearFilm(listOf(mar9, jan1, jan4), dateOverlay = false)

        assertEquals(listOf("content://jan1", "content://jan4", "content://mar9"), plan.map { it.videoUri })
    }

    @Test
    fun eachClipKeepsItsChosenSecond() {
        val plan = planYearFilm(listOf(mar9, jan4), dateOverlay = false)

        assertEquals(listOf(SecondWindow(2_000, 3_000), SecondWindow(500, 1_500)), plan.map { it.window })
    }

    @Test
    fun emptyDaysAddNothing() {
        val plan = planYearFilm(listOf(jan4, jan1, mar9), dateOverlay = false)

        assertEquals(3, plan.size)
    }

    @Test
    fun keepsTheInputOrderOfClipsOfTheSameDay() {
        val other = DatedClip(jan1.date, "content://jan1-other", SecondWindow(0))

        val plan = planYearFilm(listOf(jan4, jan1, other), dateOverlay = false)

        assertEquals(listOf("content://jan1", "content://jan1-other", "content://jan4"), plan.map { it.videoUri })
    }

    @Test
    fun labelsEachClipWithItsDateWhenTheOverlayIsOn() {
        val plan = planYearFilm(listOf(mar9, jan1), dateOverlay = true, formatter = iso)

        assertEquals(listOf("2026-01-01", "2026-03-09"), plan.map { it.label })
    }

    @Test
    fun drawsNoTextWhenTheOverlayIsOff() {
        val plan = planYearFilm(listOf(mar9, jan1), dateOverlay = false, formatter = iso)

        assertEquals(listOf(null, null), plan.map { it.label })
    }

    @Test
    fun anEmptyYearPlansNothing() {
        assertEquals(emptyList<PlannedClip>(), planYearFilm(emptyList(), dateOverlay = true))
    }

    private val acrossYears = listOf(
        day(LocalDate.of(2025, 12, 31)),
        day(LocalDate.of(2026, 1, 1)),
        day(LocalDate.of(2026, 12, 31)),
        day(LocalDate.of(2027, 1, 1)),
    )

    @Test
    fun allTheDaysOfTheJournalMakeOneFilmAcrossTheYears() {
        assertEquals(acrossYears.map { it.date }, spanClips(acrossYears.shuffled(), FilmSpan.All).map { it.date })
    }

    @Test
    fun aYearIsOneSpanAndKeepsOnlyItsDays() {
        assertEquals(
            listOf(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)),
            spanClips(acrossYears, FilmSpan.year(2026)).map { it.date },
        )
        assertEquals(listOf(LocalDate.of(2025, 12, 31)), spanClips(acrossYears, FilmSpan.year(2025)).map { it.date })
        assertTrue(FilmSpan.year(2026).isYear)
    }

    @Test
    fun aSpanOfChosenDatesKeepsTheDaysFromItsFirstToItsLastBothIncluded() {
        val span = FilmSpan.Dates(LocalDate.of(2025, 12, 31), LocalDate.of(2026, 1, 1))
        assertEquals(listOf(LocalDate.of(2025, 12, 31), LocalDate.of(2026, 1, 1)), spanClips(acrossYears, span).map { it.date })
        assertFalse(span.isYear)
        // Given the other way round, the dates are put in order.
        assertEquals(spanClips(acrossYears, span), spanClips(acrossYears, FilmSpan.Dates(span.to, span.from)))
    }

    @Test
    fun spanClipsAreInDateOrderWhateverTheJournalOrder() {
        val days = listOf(day(LocalDate.of(2026, 7, 14)), day(LocalDate.of(2026, 2, 1)), day(LocalDate.of(2026, 5, 3)))

        assertEquals(
            listOf(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 5, 3), LocalDate.of(2026, 7, 14)),
            spanClips(days, FilmSpan.year(2026)).map { it.date },
        )
    }

    @Test
    fun daysWithoutAClipLeaveNoGap() {
        // Only the 1st, 2nd and 10th are filled: the film goes straight from the 2nd to the 10th.
        val days = listOf(day(LocalDate.of(2026, 1, 10)), day(LocalDate.of(2026, 1, 1)), day(LocalDate.of(2026, 1, 2)))

        val plan = planYearFilm(spanClips(days, FilmSpan.All), dateOverlay = true, formatter = iso)

        assertEquals(listOf("2026-01-01", "2026-01-02", "2026-01-10"), plan.map { it.label })
    }

    @Test
    fun spanClipsCarryEachDaysVideoAndSecond() {
        val days = listOf(day(LocalDate.of(2026, 4, 2), uri = "content://video/7", startMs = 4_200))

        assertEquals(
            listOf(DatedClip(LocalDate.of(2026, 4, 2), "content://video/7", SecondWindow(4_200, 5_200))),
            spanClips(days, FilmSpan.All),
        )
    }

    @Test
    fun aSpanWithoutDaysHasNoClip() {
        assertEquals(emptyList<DatedClip>(), spanClips(listOf(day(LocalDate.of(2025, 6, 1))), FilmSpan.year(2026)))
    }

    @Test
    fun allTheDaysAreOfferedFirstEvenWithoutDays() {
        assertEquals(listOf<FilmSpan>(FilmSpan.All), filmSpans(emptyList()))
    }

    @Test
    fun thenTheYearsOfTheJournalAreOfferedLatestFirst() {
        val days = listOf(day(LocalDate.of(2024, 3, 1)), day(LocalDate.of(2026, 1, 1)), day(LocalDate.of(2024, 8, 9)))

        assertEquals(listOf(FilmSpan.All, FilmSpan.year(2026), FilmSpan.year(2024)), filmSpans(days))
    }

    @Test
    fun theFilmFileIsNamedAfterTheJournalAndTheSpan() {
        assertEquals("secondes-Our_trip-all.mp4", filmFileName("Our trip", FilmSpan.All))
        assertEquals("secondes-Our_trip-2026.mp4", filmFileName("Our trip", FilmSpan.year(2026)))
        assertEquals(
            "secondes-2026-03-01_2026-04-02.mp4",
            filmFileName(" ", FilmSpan.Dates(LocalDate.of(2026, 4, 2), LocalDate.of(2026, 3, 1))),
        )
    }

    @Test
    fun unreadableVideosAreSetApartInDateOrder() {
        val (readable, unreadable) = splitReadable(listOf(jan1, jan4, mar9)) { it != "content://jan4" }

        assertEquals(listOf(jan1, mar9), readable)
        assertEquals(listOf(jan4), unreadable)
    }

    @Test
    fun theStatsCountEachMembersSecondsInJoinOrderAndTheEmptyDaysSoFar() {
        val days = listOf(
            JournalDay(LocalDate.of(2025, 12, 30), SharedClip("content://a", SecondWindow(0)), "Tom Durand"),
            JournalDay(LocalDate.of(2026, 1, 1), SharedClip("content://b", SecondWindow(0)), "Léa Martin"),
            JournalDay(LocalDate.of(2026, 1, 2), SharedClip("content://c", SecondWindow(0)), "Tom Durand"),
            JournalDay(LocalDate.of(2026, 1, 4), SharedClip("content://d", SecondWindow(0)), "Tom Durand"),
        )

        val stats = filmStats(days, FilmSpan.year(2026), today = LocalDate.of(2026, 1, 10))

        assertEquals(3, stats.seconds)
        assertEquals(listOf(MemberShare("Tom", 1, 2), MemberShare("Léa", 2, 1)), stats.shares)
        assertEquals(7, stats.emptyDays)
        // The journal starts on 30 December 2025: the days of 2025 before it are not empty, they were never asked for.
        assertEquals(1, filmStats(days.take(2), FilmSpan.year(2025), today = LocalDate.of(2026, 3, 1)).emptyDays)
        assertEquals(0, filmStats(days, FilmSpan.year(2027), today = LocalDate.of(2026, 1, 10)).emptyDays)
        // All the days run on from the journal's start across the new year: 12 days, 4 of them filled.
        val all = filmStats(days, FilmSpan.All, today = LocalDate.of(2026, 1, 10))
        assertEquals(4, all.seconds)
        assertEquals(8, all.emptyDays)
        assertEquals(FilmStats(0, emptyList(), 0), filmStats(emptyList(), FilmSpan.All, LocalDate.of(2026, 1, 10)))
    }

    @Test
    fun theLengthIsInMinutesAndSecondsAndTheDayReachedFollowsTheProgress() {
        assertEquals("4 min 49", filmLength(289))
        assertEquals("1 min 05", filmLength(65))
        assertEquals("45 s", filmLength(45))
        assertEquals(0, dayReached(0, 289))
        assertEquals(180, dayReached(62, 289))
        assertEquals(289, dayReached(100, 289))
    }
}
