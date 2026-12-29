package com.voleybolveveleybol.volleystat.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.MarkTrouble
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.RalliesLoad
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.SetPoint
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.ui.screens.MarkRalliesScreen
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private const val HOME = ReviewCard.HOME
private const val AWAY = ReviewCard.AWAY

/** A person watches a match and taps. The marks live in the test the way they live in the match, and the server is not there. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MarkScreenTest {
    @get:Rule val app = createAndroidComposeRule<ComponentActivity>()

    private val control = FakeControl()
    private val match = MatchRecord("m1", "Kuzey", "Güney", 1L, LocalVideo("/none/m1.mp4", VideoSource.GALLERY, "m1.mp4", 3_110_000_000, "video/mp4", null, null, null, null))
    private var marking by mutableStateOf(Marking(jobId = "j1", durationMs = 600_000))
    private var analysis by mutableStateOf(AnalysisUi("m1"))
    private var lists = 0

    private fun text(id: Int, vararg arguments: Any) = app.activity.getString(id, *arguments)

    private fun show(fromServer: Boolean = false, checking: Boolean = false, saveFailed: Boolean = false) {
        app.setContent {
            VolleyStatTheme {
                MarkRalliesScreen(
                    match, marking, analysis, if (checking) null else control.video, onMark = { tap -> tap(marking)?.also { marking = it } },
                    onOpenList = { lists++ }, onBack = {}, checkingCopy = checking, fromServer = fromServer, saveFailed = saveFailed,
                )
            }
        }
    }

    private fun button(label: String) = app.onNode(hasClickAction() and hasText(label))
    private val serve get() = button(text(R.string.mark_serve))
    private val home get() = button("Kuzey")
    private val away get() = button("Güney")

    /** The picture has come to [ms]. */
    private fun at(ms: Long) {
        app.runOnIdle { control.positionMs = ms }
        app.waitForIdle()
    }

    /** A tap on one of the two rare buttons, and the moment after which the next one counts. */
    private fun rare(id: Int) {
        button(text(id)).performClick()
        app.mainClock.advanceTimeBy(700)
        app.waitForIdle()
    }

    private fun says(line: String) = app.onNodeWithText(line).assertIsDisplayed()
    private fun silent(line: String) = assertTrue("'$line' is on the screen", app.onAllNodesWithText(line).fetchSemanticsNodes().isEmpty())

    private val marks get() = marking.marks.map { Triple(it.startMs, it.endMs, it.winner) }

    @Test fun aCaptainMarksTenRalliesWithTwoTapsEach() {
        show()
        says(text(R.string.mark_first, text(R.string.mark_serve)))
        home.assertIsNotEnabled()
        val expected = List(10) { Triple(20_000L * it + 1_000, 20_000L * it + 11_000, if (it % 3 == 0) AWAY else HOME) }
        expected.forEachIndexed { index, (start, end, winner) ->
            at(start)
            serve.performClick()
            says(text(R.string.mark_open_rally, index + 1))
            serve.assertIsNotEnabled()
            at(end)
            (if (winner == HOME) home else away).performClick()
            says(text(R.string.mark_won, index + 1, if (winner == HOME) "Kuzey" else "Güney"))
        }
        assertEquals(expected, marks)
        assertEquals("the mark made last waits for the person", 9, marking.waiting)
    }

    @Test fun aReplayATurnedWinnerADoubtAndALateEndCostNoRally() {
        show()
        at(1_000); serve.performClick()
        at(9_000); home.performClick()
        // The referee gives the point to the other team.
        rare(R.string.mark_change_winner)
        says(text(R.string.mark_won, 1, "Güney"))
        // The rally went on after the tap.
        app.onNodeWithText(text(R.string.mark_undo)).performClick()
        says(text(R.string.mark_undone, 1))
        assertEquals("the end shows again", 6_000L to true, control.seeks.last())
        assertEquals(1_000L, marking.openServeMs)
        app.mainClock.advanceTimeBy(700)
        at(12_000); away.performClick()
        // A replay: the serve goes, and no rally with it.
        at(20_000); serve.performClick()
        at(25_000)
        rare(R.string.mark_drop_serve)
        says(text(R.string.mark_dropped))
        // The person did not see who won.
        at(30_000); serve.performClick()
        at(35_000)
        rare(R.string.mark_winner_later)
        says(text(R.string.mark_later, 2))
        button(text(R.string.mark_change_winner)).assertIsNotEnabled()
        assertEquals(listOf(Triple(1_000L, 12_000L, AWAY), Triple(30_000L, 35_000L, null)), marks)
    }

    /** The left button is "Geri Al" and becomes "Servisi Sil" under the finger. A double tap must not lose the rally. */
    @Test fun aDoubleTapOnARareButtonIsOneTap() {
        show()
        at(1_000); serve.performClick()
        at(9_000); home.performClick()
        button(text(R.string.mark_undo)).performClick()
        button(text(R.string.mark_drop_serve)).performClick()
        assertEquals("the rally is open again, and it stays", 1_000L, marking.openServeMs)
        app.mainClock.advanceTimeBy(700)
        rare(R.string.mark_drop_serve)
        assertEquals(null, marking.openServeMs)
    }

    @Test fun theMarksChangeTheSpeedAndTheSwitchChangesTheOneOfNow() {
        show()
        val switch = app.onNodeWithText(text(R.string.editor_fast))
        switch.assertIsSelected()
        assertTrue("the pause goes at double speed", control.fast)
        at(1_000); serve.performClick(); app.waitForIdle()
        assertFalse("a rally plays in its own time", control.fast)
        switch.assertIsNotSelected()
        switch.performClick(); app.waitForIdle()
        assertTrue(control.fast)
        at(9_000); home.performClick(); app.waitForIdle()
        switch.performClick(); app.waitForIdle()
        assertFalse("the pause now plays in its own time, and the rally keeps its choice", control.fast || !marking.fastPlay)
    }

    @Test fun aStepKeepsThePictureMovingAndStaysInTheVideo() {
        show()
        app.onNodeWithContentDescription(text(R.string.editor_play)).performClick()
        at(100_000)
        app.onNodeWithContentDescription(text(R.string.mark_back_10_description)).performClick()
        assertEquals(90_000L to true, control.seeks.last())
        assertTrue("the range editor stops at a step, and this screen does not", control.playing)
        assertEquals("the place is kept", 90_000L, marking.atMs)
        app.onNodeWithContentDescription(text(R.string.mark_forward_60_description)).performClick()
        assertEquals(150_000L, control.positionMs)
        at(2_000)
        app.onNodeWithContentDescription(text(R.string.mark_back_3_description)).performClick()
        assertEquals(0L, control.positionMs)
        at(595_000)
        app.onNodeWithContentDescription(text(R.string.mark_forward_10_description)).performClick()
        assertEquals(600_000L, control.positionMs)
    }

    /** Between the last look at the player and the tap the picture has moved on. The tap means the picture the person saw. */
    @Test fun aMarkIsThePictureOfTheTap() {
        show()
        at(1_000)
        control.movedOnMs = 40
        serve.performClick()
        assertEquals(1_040L, marking.openServeMs)
        at(9_000)
        control.movedOnMs = 25
        away.performClick()
        assertEquals(listOf(Triple(1_040L, 9_025L, AWAY)), marks)
    }

    @Test fun nothingIsMarkedWithoutAPicture() {
        show()
        at(1_000); serve.performClick()
        at(9_000)
        app.runOnIdle { control.ready = false }
        app.waitForIdle()
        listOf(serve, home, away, button(text(R.string.mark_drop_serve)), button(text(R.string.mark_winner_later))).forEach { it.assertIsNotEnabled() }
        app.runOnIdle { control.ready = true }
        home.assertIsEnabled()
        app.runOnIdle { control.failed = true; control.ready = false }
        app.waitForIdle()
        home.assertIsNotEnabled()
        says(text(R.string.editor_video_failed))
        app.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1, control.retries)
        assertEquals("the open rally stays", 1_000L, marking.openServeMs)
    }

    @Test fun anOpenRallyStopsAtTheNextOneOfTheListAndTheTapLetsTheMatchGoOn() {
        marking = marking.copy(listed = listOf(Span(30_000, 40_000)))
        show()
        at(5_000)
        app.onNodeWithContentDescription(text(R.string.editor_play)).performClick()
        at(19_000)
        silent(text(R.string.mark_near, 1, "00:30"))
        at(21_000)
        says(text(R.string.mark_near, 1, "00:30"))
        serve.performClick()
        says(text(R.string.mark_open_rally, 1))
        at(30_060)
        assertFalse(control.playing)
        assertEquals("the picture stands where the listed rally starts", 30_000L, control.positionMs)
        says(text(R.string.mark_clash, 2))
        app.onNodeWithContentDescription(text(R.string.editor_play)).assertIsNotEnabled()
        home.performClick(); app.waitForIdle()
        assertEquals(listOf(Triple(21_000L, 30_000L, HOME)), marks)
        assertTrue("the match goes on", control.playing)
        says(text(R.string.mark_inside, 2))
        serve.assertIsNotEnabled()
        rare(R.string.mark_to_end)
        assertEquals(40_000L, control.positionMs)
        serve.assertIsEnabled()
    }

    /** Whoever stopped the picture alone starts it again alone. */
    @Test fun aPictureThePersonStoppedStaysAfterATap() {
        show()
        at(1_000); serve.performClick()
        at(9_000); home.performClick()
        app.waitForIdle()
        assertFalse(control.playing)
    }

    @Test fun beforeTheServeTheSameButtonMovesIt() {
        show()
        at(10_000); serve.performClick()
        at(8_000)
        says(text(R.string.mark_before_serve))
        home.assertIsNotEnabled()
        serve.performClick()
        assertEquals(8_000L, marking.openServeMs)
    }

    @Test fun aRallyWithoutAnEndForAMinuteSaysHowToGoBack() {
        show()
        at(10_000); serve.performClick()
        at(70_000)
        says(text(R.string.mark_pick_winner))
        at(70_001)
        says(text(R.string.mark_long, text(R.string.mark_back_10)))
    }

    @Test fun atTheEndOfTheVideoTheLastRallyGetsItsWinnerAndTheListIsTheWayOn() {
        show()
        at(590_000); serve.performClick()
        app.runOnIdle { control.play(); control.positionMs = 599_700; control.ended = true }
        app.waitForIdle()
        assertFalse(control.playing)
        says(text(R.string.mark_ended_open))
        away.performClick()
        says(text(R.string.mark_ended_next))
        assertEquals(listOf(Triple(590_000L, 599_700L, AWAY)), marks)
        button(text(R.string.mark_undo)).assertIsEnabled()
        button(text(R.string.report_open_rallies)).assertIsDisplayed().performClick()
        assertEquals(1, lists)
    }

    /** The count of the server tells of a missed rally while the person still remembers it. The phone counts nothing. */
    @Test fun theSecondLineShowsTheServersScoreAndWhatWaits() {
        fun rally(index: Int, home: Int, away: Int) = Rally("r$index", index, index * 10_000L, index * 10_000L + 5_000, fromAnalyzer = false, Rally.VERIFIED, HOME, SetPoint(2, home, away))
        analysis = AnalysisUi("m1", rallies = RallyList(listOf(rally(1, 7, 3), rally(2, 7, 4)), 3, false, 600_000, emptyList(), MatchRules.FIVB), ralliesLoad = RalliesLoad.READY)
        marking = marking.copy(marks = listOf(RallyMark(22_000, 24_000, HOME, asked = true), RallyMark(30_000, 35_000, AWAY, held = true)))
        show()
        at(36_000)
        says(text(R.string.mark_server_score, 2, 2, 7, 4))
        // A mark that is through within seconds makes no line flicker.
        app.mainClock.advanceTimeBy(9_000)
        silent(text(R.string.mark_waiting, 1))
        app.mainClock.advanceTimeBy(1_100); app.waitForIdle()
        says(text(R.string.mark_waiting, 1))
        analysis = analysis.copy(markTrouble = MarkTrouble.NOT_TAKEN)
        app.waitForIdle()
        says(text(R.string.mark_not_taken))
    }

    @Test fun theScreenSaysWhereItPlaysTheMatchFrom() {
        show(fromServer = true)
        says(text(R.string.mark_no_copy))
        says(text(R.string.mark_no_copy_size, formatBytesInText(3_110_000_000)))
        serve.assertIsEnabled()
        app.onNodeWithContentDescription(text(R.string.editor_play)).performClick()
        app.waitForIdle()
        silent(text(R.string.mark_no_copy))
        says(text(R.string.mark_first, text(R.string.mark_serve)))
    }

    @Test fun whileThePhoneComparesItsCopyNothingCanBeMarked() {
        show(checking = true)
        says(text(R.string.mark_checking_copy))
        serve.assertIsNotEnabled()
        app.onNodeWithContentDescription(text(R.string.editor_play)).assertIsNotEnabled()
    }

    @Test fun aFullPhoneIsSaidBeforeEverythingElse() {
        show(saveFailed = true)
        says(text(R.string.store_save_failed))
    }

    @Test fun aRefusedMarkNamesTheRallyInItsWayAndThePersonDecides() {
        marking = marking.copy(
            listed = listOf(Span(5_000, 9_000), Span(60_000, 70_000)),
            marks = listOf(RallyMark(65_000, 75_000, HOME, asked = true, refused = "RALLY_OVERLAP"), RallyMark(90_000, 95_000, AWAY, asked = true, refused = "INVALID_INTERVAL")),
        )
        show()
        app.onNodeWithText(text(R.string.mark_refused_overlap, "01:05", "01:15", 2)).performScrollTo().assertIsDisplayed()
        app.onNodeWithText(text(R.string.mark_refused, "01:30", "01:35")).performScrollTo().assertIsDisplayed()
        app.onAllNodesWithText(text(R.string.mark_refused_go))[0].performScrollTo().performClick()
        assertEquals(65_000L, control.positionMs)
        app.onAllNodesWithText(text(R.string.mark_refused_delete))[0].performScrollTo().performClick()
        assertEquals("the dialog asks first", 2, marking.refused.size)
        app.onNodeWithText(text(R.string.mark_delete_body)).assertIsDisplayed()
        app.onNode(hasText(text(R.string.mark_refused_delete)) and hasClickAction() and SemanticsMatcher("in the dialog") { node -> generateSequence(node.parent) { it.parent }.any { SemanticsProperties.IsDialog in it.config } }).performClick()
        assertEquals(listOf(90_000L), marking.refused.map { it.startMs })
    }

    @Test fun theScreenKeepsThePlaceWhenTheAppGoesAway() {
        show()
        app.onNodeWithContentDescription(text(R.string.editor_play)).performClick()
        at(123_000)
        assertEquals("a picture that plays is written down every ten seconds", 0L, marking.atMs)
        app.mainClock.advanceTimeBy(10_100); app.waitForIdle()
        assertEquals(123_000L, marking.atMs)
        at(125_000)
        app.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(125_000L, marking.atMs)
    }

    @Test fun aScreenReaderHearsOneSentenceForEachTap() {
        val announcements = Announcements(app)
        show()
        at(1_000)
        announcements.reset()
        at(1_500)
        assertEquals("the place and the help are read on demand", emptyList<String>(), announcements.heard())
        serve.performClick()
        assertEquals(listOf(text(R.string.mark_open_rally, 1)), announcements.heard())
        at(9_000)
        announcements.reset()
        home.performClick()
        assertEquals(listOf(text(R.string.mark_won, 1, "Kuzey")), announcements.heard())
        // The buttons say what a tap does.
        fun label(node: androidx.compose.ui.test.SemanticsNodeInteraction) = node.fetchSemanticsNode().config[SemanticsActions.OnClick].label
        assertEquals(text(R.string.mark_serve_action), label(serve))
        assertEquals(text(R.string.mark_winner_action), label(home))
        app.onNode(hasContentDescription(text(R.string.mark_undo_description, 1))).assertExists()
        app.onNode(hasContentDescription(text(R.string.mark_position_description, "00:09", "10:00"))).assertExists()
    }
}
