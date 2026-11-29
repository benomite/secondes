package io.github.benomite.secondes

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The screens around the journals: a new journal's name and place, and the list of the phone's journals. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp")
class JournalListScreenTest {
    @get:Rule(order = 0)
    val registerHostActivity = ComposeHostActivityRule()

    @get:Rule(order = 1)
    val rule = createComposeRule()

    private val trip = StoredJournal("folder-1", "Our trip", JournalOrigin.JOINED)
    private val family = StoredJournal("folder-2", "Family", JournalOrigin.CREATED, closed = true)

    @Test
    fun aNewJournalTakesTheTypedNameAndThePlaceChosenInDrive() {
        var created = ""
        var choosing = false
        rule.setContent {
            var name by remember { mutableStateOf("") }
            CreateJournalScreen(
                name = name,
                onNameChange = { name = it },
                placeName = if (choosing) "Shared albums" else null,
                busy = false,
                message = null,
                onChoosePlace = { choosing = true },
                onCreate = { created = name },
                onBack = {},
            )
        }
        // No name, no journal; no place chosen, the root of My Drive.
        rule.onNodeWithTag(CREATE_BUTTON_TAG).assertIsNotEnabled()
        rule.onNodeWithTag(CREATE_PLACE_TAG).assertTextContains("My Drive", substring = true)

        rule.onNodeWithTag(CREATE_NAME_TAG).performTextInput("Summer 2027")
        rule.onNodeWithText("Choose a folder in Drive").performClick()
        rule.onNodeWithTag(CREATE_BUTTON_TAG).assertIsEnabled().performClick()

        assertEquals("Summer 2027", created)
        assertEquals(true, choosing)
    }

    @Test
    fun theListShowsEachJournalAndOpensTheOneTapped() {
        var opened: StoredJournal? = null
        rule.setContent { list(onOpen = { opened = it }) }

        rule.onNodeWithText("Our trip").assertIsDisplayed()
        rule.onNodeWithText("Family").assertIsDisplayed()
        rule.onNodeWithText("shown").assertIsDisplayed()
        rule.onNodeWithText("closed").assertIsDisplayed()

        rule.onNodeWithTag(journalRowTag("folder-2")).performClick()
        assertEquals(family, opened)
    }

    /**
     * On a 320 dp wide screen: on a wider one, Robolectric measures a wrapped dialog window at 320 dp, then at the
     * screen's width, on every pass, and a text field in it lays its text out again each time, so it never gets idle.
     */
    @Test
    @Config(qualifiers = "w320dp-h891dp")
    fun aJournalIsRenamedClosedReopenedOrRemovedFromTheList() {
        val done = mutableListOf<String>()
        rule.setContent {
            list(
                onRename = { journal, name -> done += "rename ${journal.folderId} $name" },
                onSetClosed = { journal, closed -> done += "closed ${journal.folderId} $closed" },
                onRemove = { done += "remove ${it.folderId}" },
            )
        }

        rule.onNodeWithTag(journalRenameTag("folder-1")).performClick()
        rule.onNodeWithTag(RENAME_FIELD_TAG).performTextClearance()
        rule.onNodeWithTag(RENAME_FIELD_TAG).performTextInput("Summer")
        rule.onNodeWithTag(CONFIRM_TAG).performClick()

        rule.onNodeWithTag(journalCloseTag("folder-1")).performClick()
        rule.onNodeWithTag(journalCloseTag("folder-2")).assertTextContains("Reopen").performClick()

        rule.onNodeWithTag(journalRemoveTag("folder-2")).performClick()
        // The removal says the Drive folder and everyone's days stay, before it is confirmed.
        rule.onNodeWithText("Its Drive folder and the days of every member stay in Drive. You can join it again later.")
            .assertIsDisplayed()
        rule.onNodeWithTag(CONFIRM_TAG).performClick()

        assertEquals(listOf("rename folder-1 Summer", "closed folder-1 true", "closed folder-2 false", "remove folder-2"), done)
    }

    @Test
    fun aNewJournalOrAJoinedOneCanBeStartedFromTheList() {
        val done = mutableListOf<String>()
        rule.setContent { list(onCreate = { done += "create" }, onJoin = { done += "join" }) }

        rule.onNodeWithText("Start a new journal").performClick()
        rule.onNodeWithText("Join a journal").performClick()
        assertEquals(listOf("create", "join"), done)
    }

    @androidx.compose.runtime.Composable
    private fun list(
        onOpen: (StoredJournal) -> Unit = {},
        onRename: (StoredJournal, String) -> Unit = { _, _ -> },
        onSetClosed: (StoredJournal, Boolean) -> Unit = { _, _ -> },
        onRemove: (StoredJournal) -> Unit = {},
        onCreate: () -> Unit = {},
        onJoin: () -> Unit = {},
    ) = JournalListScreen(
        journals = listOf(trip, family),
        shown = "folder-1",
        busy = false,
        message = null,
        onOpen = onOpen,
        onRename = onRename,
        onSetClosed = onSetClosed,
        onRemove = onRemove,
        onCreate = onCreate,
        onJoin = onJoin,
        onBack = {},
    )
}
