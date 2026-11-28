package io.github.benomite.secondes

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** A tap on a day, in an open journal and in a closed one, which stays readable but takes no more days. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class DayTapTest {
    @get:Rule(order = 0)
    val registerHostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    @Test
    fun aFilledDayOfAClosedJournalPlaysItsSecond() {
        // Another member's day, and this member's own day whose video is still here: both only play.
        assertEquals(DayTap.WATCH, dayTap(filled = true, closed = true, importing = false, ownSourceReadable = false, clipReadable = true))
        assertEquals(DayTap.WATCH, dayTap(filled = true, closed = true, importing = false, ownSourceReadable = true, clipReadable = true))
    }

    @Test
    fun aClosedJournalPicksNoVideoAndReopensNoPicker() {
        assertEquals(DayTap.NOTHING, dayTap(filled = false, closed = true, importing = false, ownSourceReadable = false, clipReadable = false))
        assertEquals(DayTap.NOTHING, dayTap(filled = true, closed = true, importing = false, ownSourceReadable = false, clipReadable = false))
        assertEquals(DayTap.NOTHING, dayTap(filled = true, closed = true, importing = false, ownSourceReadable = true, clipReadable = false))
    }

    @Test
    fun anOpenJournalKeepsItsRule() {
        assertEquals(DayTap.FILL, dayTap(filled = false, closed = false, importing = false, ownSourceReadable = false, clipReadable = false))
        assertEquals(DayTap.RESELECT, dayTap(filled = true, closed = false, importing = false, ownSourceReadable = true, clipReadable = true))
        assertEquals(DayTap.WATCH, dayTap(filled = true, closed = false, importing = false, ownSourceReadable = false, clipReadable = true))
        assertEquals(DayTap.FILL, dayTap(filled = true, closed = false, importing = false, ownSourceReadable = false, clipReadable = false))
    }

    @Test
    fun anImportPreviewTakesNoTap() {
        assertEquals(DayTap.NOTHING, dayTap(filled = true, closed = false, importing = true, ownSourceReadable = true, clipReadable = true))
        assertEquals(DayTap.NOTHING, dayTap(filled = false, closed = false, importing = true, ownSourceReadable = false, clipReadable = false))
    }

    @Test
    fun theSecondOfAClosedJournalPlaysWithNoOtherVideoButton() {
        rule.setContent {
            DaySecondScreen(
                date = LocalDate.of(2026, 3, 14),
                author = "Alice",
                video = VideoInfo(10_000, 1080, 1920),
                onOtherVideo = null,
                onBack = {},
                player = { modifier -> Box(modifier) },
            )
        }
        rule.onNodeWithTag(DAY_SECOND_TAG).assertIsDisplayed()
        rule.onNodeWithTag(DAY_SECOND_OTHER_VIDEO_TAG).assertDoesNotExist()
    }

    @Test
    fun theSecondOfAnOpenJournalOffersAnotherVideo() {
        rule.setContent {
            DaySecondScreen(
                date = LocalDate.of(2026, 3, 14),
                author = "Alice",
                video = VideoInfo(10_000, 1080, 1920),
                onOtherVideo = {},
                onBack = {},
                player = { modifier -> Box(modifier) },
            )
        }
        rule.onNodeWithTag(DAY_SECOND_OTHER_VIDEO_TAG).assertIsDisplayed()
    }
}
