package com.voleybolveveleybol.volleystat.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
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
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.view.drawToBitmap
import androidx.lifecycle.Lifecycle
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.JobLoad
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
import com.voleybolveveleybol.volleystat.ui.screens.MARK_BAR_TAG
import com.voleybolveveleybol.volleystat.ui.screens.MarkRalliesScreen
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    private var match by mutableStateOf(MatchRecord("m1", "Kuzey", "Güney", 1L, LocalVideo("/none/m1.mp4", VideoSource.GALLERY, "m1.mp4", 3_110_000_000, "video/mp4", null, null, null, null)))
    private val size = formatBytesInText(3_110_000_000)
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
        says(text(R.string.mark_first_play, text(R.string.mark_serve)))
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
        says(text(R.string.mark_clash))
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
        analysis = analysis.copy(markTrouble = MarkTrouble.VIDEO_GONE)
        app.waitForIdle()
        says(text(R.string.mark_video_gone))
        // The queue has only lost a request, and the read of the job says already that no analysis can start here.
        analysis = analysis.copy(jobLoad = JobLoad.NO_ANALYZER, markTrouble = MarkTrouble.RETRYING)
        app.waitForIdle()
        says(text(R.string.mark_not_taken))
    }

    private val play get() = app.onNodeWithContentDescription(text(R.string.editor_play))

    /** The screen opens with a picture that stands. A tap on the largest button would make a rally out of a moment nobody chose. */
    @Test fun thePersonStartsTheVideoBeforeTheFirstServe() {
        show()
        says(text(R.string.mark_first_play, text(R.string.mark_serve)))
        serve.assertIsNotEnabled()
        play.assertIsEnabled().performClick()
        app.waitForIdle()
        says(text(R.string.mark_first, text(R.string.mark_serve)))
        serve.assertIsEnabled()
        // From here on a picture that stands is the one the person stopped.
        app.runOnIdle { control.pause() }
        app.waitForIdle()
        serve.assertIsEnabled()
    }

    @Test fun aStepChoosesAMomentTooAndTheServeCanStandThere() {
        show()
        app.onNodeWithContentDescription(text(R.string.mark_forward_60_description)).performClick()
        app.waitForIdle()
        assertFalse(control.playing)
        serve.assertIsEnabled()
    }

    private fun scored(index: Int, home: Int, away: Int) = Rally("r$index", index, index * 10_000L, index * 10_000L + 5_000, fromAnalyzer = false, Rally.VERIFIED, HOME, SetPoint(1, home, away))

    /** Every mark is on the server, and the person comes back after a break. They need the number of the next rally and the score. */
    @Test fun aPersonWhoComesBackReadsWhichRallyIsNext() {
        analysis = AnalysisUi("m1", rallies = RallyList(listOf(scored(1, 1, 0), scored(2, 1, 1)), 4, false, 600_000, emptyList(), MatchRules.FIVB), ralliesLoad = RalliesLoad.READY)
        marking = marking.copy(listed = listOf(Span(10_000, 15_000), Span(20_000, 25_000)), atMs = 30_000)
        control.positionMs = 30_000
        show()
        says(text(R.string.mark_next, 3))
        says(text(R.string.mark_first_play, text(R.string.mark_serve)))
        serve.assertIsNotEnabled()
        play.performClick()
        app.waitForIdle()
        says(text(R.string.mark_next, 3))
        says(text(R.string.mark_server_score, 2, 1, 1, 1))
        analysis = AnalysisUi("m1")
        app.waitForIdle()
        says(text(R.string.mark_first, text(R.string.mark_serve)))
    }

    @Test fun aPersonWhoComesBackToAnOpenRallyReadsThatItIsOpen() {
        marking = marking.copy(openServeMs = 28_000, atMs = 30_000, listed = listOf(Span(10_000, 15_000)))
        control.positionMs = 30_000
        show()
        says(text(R.string.mark_still_open, 2))
        says(text(R.string.mark_still_open_help, text(R.string.mark_drop_serve)))
        play.performClick()
        app.waitForIdle()
        says(text(R.string.mark_open_rally, 2))
        says(text(R.string.mark_pick_winner))
    }

    /** Oynat is off there, so the reason comes first. The size of the download still stands on the screen before anything plays. */
    @Test fun aRallyInTheWayIsSaidBeforeTheSourceOfTheVideo() {
        marking = marking.copy(openServeMs = 5_000, atMs = 10_000, listed = listOf(Span(10_000, 15_000)))
        control.positionMs = 10_000
        show(fromServer = true)
        says(text(R.string.mark_clash))
        says(text(R.string.mark_clash_help, text(R.string.mark_drop_serve)))
        play.assertIsNotEnabled()
        rare(R.string.mark_drop_serve)
        says(text(R.string.mark_no_copy_size, formatBytesInText(3_110_000_000)))
        play.performClick()
        app.waitForIdle()
        silent(text(R.string.mark_no_copy))
    }

    /** What the line about the source would hide: the end of the video, and a rally without an end. */
    @Test fun atTheEndOfAVideoOfTheServerTheListIsTheWayOn() {
        marking = marking.copy(marks = listOf(RallyMark(1_000, 9_000, HOME)))
        control.positionMs = 600_000
        control.ended = true
        show(fromServer = true)
        says(text(R.string.mark_ended))
        says(text(R.string.mark_ended_next))
        // The list opens without the player.
        control.failed = true
        app.waitForIdle()
        says(text(R.string.mark_ended_next))
        control.failed = false
        app.waitForIdle()
        play.assertIsNotEnabled()
        silent(text(R.string.mark_no_copy))
        silent(text(R.string.mark_no_copy_size, size))
        // The rally that was open when the video ended waits for its winner.
        marking = marking.copy(marks = emptyList(), openServeMs = 590_000)
        app.waitForIdle()
        says(text(R.string.mark_ended_open))
        silent(text(R.string.mark_no_copy_size, size))
    }

    /** The person comes back to an open rally, or taps a pause of the list far behind it. The video costs mobile data all the same. */
    @Test fun anOpenRallyStandsBeforeTheSizeOfTheVideo() {
        marking = marking.copy(openServeMs = 28_000, atMs = 30_000, listed = listOf(Span(10_000, 15_000)))
        control.positionMs = 30_000
        show(fromServer = true)
        says(text(R.string.mark_still_open, 2))
        says(text(R.string.mark_no_copy_size, size))
        silent(text(R.string.mark_no_copy))
        // A step shows no source, so the size stays until the match plays.
        app.onNodeWithContentDescription(text(R.string.mark_back_3_description)).performClick()
        app.waitForIdle()
        says(text(R.string.mark_before_serve))
        says(text(R.string.mark_no_copy_size, size))
        app.onNodeWithContentDescription(text(R.string.mark_forward_10_description)).performClick()
        app.waitForIdle()
        says(text(R.string.mark_open_rally, 2))
        says(text(R.string.mark_no_copy_size, size))
        play.performClick()
        app.waitForIdle()
        says(text(R.string.mark_pick_winner))
        silent(text(R.string.mark_no_copy_size, size))
    }

    /** A server that no longer has the video sends none, and neither does one that does not show the match to this account. */
    @Test fun nobodyIsPromisedAVideoThatTheServerDoesNotSend() {
        marking = marking.copy(listed = listOf(Span(10_000, 15_000)), marks = listOf(RallyMark(20_000, 29_000, HOME)))
        control.positionMs = 40_000
        analysis = AnalysisUi("m1", JobLoad.VIDEO_MISSING)
        show(fromServer = true)
        fun nothingComes() {
            says(text(R.string.mark_next, 3))
            listOf(text(R.string.mark_no_copy), text(R.string.mark_no_copy_size, size), text(R.string.mark_first_play, text(R.string.mark_serve))).forEach(::silent)
        }
        nothingComes()
        says(text(R.string.mark_video_gone))
        // The queue has heard it, and the screen has not read the job yet.
        analysis = AnalysisUi("m1", markTrouble = MarkTrouble.VIDEO_GONE)
        app.waitForIdle()
        nothingComes()
        says(text(R.string.mark_video_gone))
        analysis = AnalysisUi("m1", JobLoad.NO_ACCESS)
        match = match.copy(noAccess = true)
        app.waitForIdle()
        nothingComes()
        silent(text(R.string.mark_video_gone))
        // Before the first rally there is no more to say than its number.
        val some = marking
        marking = Marking(jobId = "j1", durationMs = 600_000)
        app.waitForIdle()
        says(text(R.string.mark_next, 1))
        // No video comes to finish the open rally with either.
        marking = some.copy(openServeMs = 38_000)
        analysis = AnalysisUi("m1", JobLoad.VIDEO_MISSING)
        match = match.copy(noAccess = false)
        app.waitForIdle()
        says(text(R.string.mark_still_open, 3))
        says(text(R.string.mark_video_gone))
        silent(text(R.string.mark_still_open_help, text(R.string.mark_drop_serve)))
        // The way out of a rally in the way needs no video.
        marking = some.copy(openServeMs = 12_000)
        app.waitForIdle()
        says(text(R.string.mark_serve_inside))
        says(text(R.string.mark_serve_inside_help, text(R.string.mark_drop_serve)))
        marking = some
        // The account has its match back, and the server has the video.
        analysis = AnalysisUi("m1")
        app.waitForIdle()
        says(text(R.string.mark_no_copy_size, size))
        says(text(R.string.mark_no_copy))
    }

    /** What the server no longer sends is no matter for a video that is on the phone. */
    @Test fun theCopyOnThePhonePlaysWhateverTheServerHas() {
        listOf(false, true).forEach { hidden ->
            match = match.copy(noAccess = hidden)
            analysis = AnalysisUi("m1", if (hidden) JobLoad.NO_ACCESS else JobLoad.VIDEO_MISSING)
            if (!hidden) show()
            app.waitForIdle()
            says(text(R.string.mark_first_play, text(R.string.mark_serve)))
            silent(text(R.string.mark_next, 1))
        }
    }

    /** The button that removes the match from the phone is not on this screen. What it takes along is said wherever the refusal is. */
    @Test fun withoutAccessTheScreenSaysThatTheMarksAreOnlyHere() {
        marking = marking.copy(marks = listOf(RallyMark(1_000, 9_000, HOME), RallyMark(20_000, 29_000, HOME, held = true)))
        match = match.copy(noAccess = true)
        control.positionMs = 40_000
        show()
        app.onNodeWithText(text(R.string.match_no_access)).performScrollTo().assertIsDisplayed()
        // The mark that waits for the person is on no other phone either.
        app.onNodeWithText(text(R.string.mark_only_here_no_access, 2)).performScrollTo().assertIsDisplayed()
        marking = marking.copy(marks = marking.marks.takeLast(1))
        app.waitForIdle()
        app.onNodeWithText(text(R.string.mark_only_here_no_access, 1)).performScrollTo().assertIsDisplayed()
        // The mark does not wait for the connection. The line below the picture speaks of the marks where nothing plays.
        control.failed = true
        app.mainClock.advanceTimeBy(10_100)
        app.waitForIdle()
        silent(text(R.string.mark_waiting, 1))
        marking = marking.copy(marks = emptyList())
        app.waitForIdle()
        app.onNodeWithText(text(R.string.match_no_access)).assertExists()
        silent(text(R.string.mark_only_here_no_access, 0))
        marking = marking.copy(marks = listOf(RallyMark(1_000, 9_000, HOME)))
        match = match.copy(noAccess = false)
        app.waitForIdle()
        silent(text(R.string.mark_only_here_no_access, 1))
        app.mainClock.advanceTimeBy(10_100)
        app.waitForIdle()
        says(text(R.string.mark_waiting, 1))
    }

    /** Somebody put an interval over the open serve. The lines say where the serve lies, wherever the picture stands and whatever the interval is. */
    @Test fun aServeInsideAnIntervalOfTheListIsSaidAsThat() {
        val listed = Span(100_000, 110_000)
        show()
        listOf(listed, listed.copy(rejected = true)).forEach { span ->
            listOf(104_000L to false, 300_000L to false, 600_000L to true).forEach { (atMs, ended) ->
                app.runOnIdle {
                    marking = Marking(jobId = "j1", durationMs = 600_000, listed = listOf(span), openServeMs = 102_000)
                    control.positionMs = atMs
                    control.ended = ended
                }
                app.waitForIdle()
                says(text(R.string.mark_serve_inside))
                says(text(R.string.mark_serve_inside_help, text(R.string.mark_drop_serve)))
                listOf(R.string.mark_clash, R.string.mark_clash_rejected).forEach { silent(text(it)) }
            }
        }
    }

    /** One moment of the match and how the picture came to the screen. */
    private class Case(val name: String, val marking: Marking, val atMs: Long, val ended: Boolean = false)

    /**
     * No line of the screen asks for a tap on a button that is off, in whatever state the person finds it. The long help below the
     * buttons is left out: it says what to do when something happens, and it stands there the whole match.
     */
    @Test fun noLineAsksForAButtonThatIsOff() {
        val listed = listOf(Span(10_000, 15_000), Span(100_000, 110_000))
        val whole = marking.copy(listed = listed)
        val cases = listOf(
            Case("nothing marked", marking, 0),
            Case("before the first rally", whole, 3_000),
            Case("after a rally of the list", whole, 40_000),
            Case("after a mark", whole.copy(marks = listOf(RallyMark(20_000, 29_000, HOME, held = true))), 40_000),
            Case("after a mark that waits", whole.copy(marks = listOf(RallyMark(20_000, 29_000, HOME))), 40_000),
            Case("before a mark that waits", marking.copy(marks = listOf(RallyMark(20_000, 29_000, HOME))), 1_000),
            Case("near a rally", whole, 96_000),
            Case("inside a rally", whole, 105_000),
            Case("inside an interval that is no rally", whole.copy(listed = listed.map { it.copy(rejected = true) }), 105_000),
            Case("an open rally", whole.copy(openServeMs = 28_000), 30_000),
            Case("an open rally that is long", whole.copy(openServeMs = 20_000), 95_000),
            Case("before the serve", whole.copy(openServeMs = 28_000), 20_000),
            Case("before the serve and inside a rally", whole.copy(openServeMs = 28_000), 12_000),
            Case("a rally in the way", whole.copy(openServeMs = 90_000), 100_000),
            Case("an interval that is no rally in the way", whole.copy(listed = listed.map { it.copy(rejected = true) }, openServeMs = 90_000), 100_000),
            Case("a serve inside a rally", whole.copy(openServeMs = 102_000), 104_000),
            Case("the end", whole, 600_000, ended = true),
            Case("the end with an open rally", whole.copy(openServeMs = 590_000), 600_000, ended = true),
            Case("the end with a serve inside a rally", whole.copy(listed = listed + Span(580_000, 599_000), openServeMs = 590_000), 600_000, ended = true),
        )
        val worlds = mapOf(
            "all is well" to AnalysisUi("m1"),
            "the player has failed" to AnalysisUi("m1"),
            "the server has no video" to AnalysisUi("m1", JobLoad.VIDEO_MISSING),
            "the server takes no rally" to AnalysisUi("m1", markTrouble = MarkTrouble.NOT_TAKEN),
            "no access" to AnalysisUi("m1", JobLoad.NO_ACCESS),
        )
        var turn by mutableStateOf(0)
        var source by mutableStateOf(false)
        var video by mutableStateOf(control)
        app.setContent {
            VolleyStatTheme {
                key(turn) {
                    MarkRalliesScreen(match, marking, analysis, video.video, onMark = { tap -> tap(marking)?.also { marking = it } }, onOpenList = {}, onBack = {}, fromServer = source)
                }
            }
        }
        val quoted = Regex("\"([^\"]+)\"")
        val asked = mutableSetOf<String>()
        fun on(label: String) = app.onAllNodes(hasClickAction() and hasText(label)).fetchSemanticsNodes().let { nodes ->
            nodes.isNotEmpty() && nodes.none { SemanticsProperties.Disabled in it.config }
        }
        fun playIsOn() = app.onAllNodesWithContentDescription(text(R.string.editor_play)).fetchSemanticsNodes().none { SemanticsProperties.Disabled in it.config }
        fun check(where: String) {
            val help = text(R.string.mark_help, text(R.string.mark_back_10), text(R.string.mark_drop_serve), text(R.string.mark_serve), text(R.string.mark_undo))
            val lines = app.onAllNodes(SemanticsMatcher("a text") { SemanticsProperties.Text in it.config && SemanticsActions.OnClick !in it.config })
                .fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.map { it.text }.filter { it != help }
            lines.forEach { line ->
                // The tap on Oynat comes first in such a line, and what follows is for the time after it.
                val plays = Regex("\\boynat\\b") in line
                if (plays) assertTrue("$where: '$line' and Oynat is off", playIsOn())
                quoted.findAll(line).map { it.groupValues[1] }.filterNot { plays && it == text(R.string.mark_serve) }.forEach { label ->
                    asked += label
                    assertTrue("$where: '$line' and $label is off", on(label))
                }
                if (!plays && ("takımın adına bas." in line || line == text(R.string.mark_ended_open))) assertTrue("$where: '$line' and the names are off", on("Kuzey") && on("Güney"))
            }
        }
        worlds.forEach { (world, ui) ->
            listOf(false, true).forEach { server ->
                cases.forEach { case ->
                    listOf(false, true).forEach { begun ->
                        val where = "${case.name}, $world, ${if (server) "from the server" else "from the phone"}, ${if (begun) "played" else "just opened"}"
                        app.runOnIdle {
                            source = server
                            analysis = ui
                            match = match.copy(noAccess = world == "no access")
                            marking = case.marking
                            video = FakeControl(case.atMs).also { it.ended = case.ended }
                            turn++
                        }
                        app.waitForIdle()
                        if (begun) {
                            app.runOnIdle { video.playing = true }
                            app.waitForIdle()
                            app.runOnIdle { video.playing = false }
                        }
                        if (world == "the player has failed") app.runOnIdle { video.failed = true }
                        app.waitForIdle()
                        check(where)
                    }
                }
            }
        }
        assertEquals("every button that a line can name was asked for", listOf(R.string.mark_serve, R.string.mark_drop_serve, R.string.mark_to_end, R.string.mark_back_10).map { text(it) }.toSet(), asked)
    }

    @Test fun theMatchIsFinishedOnceThePersonHasSeenItsEnd() {
        show()
        play.performClick()
        at(300_000)
        assertFalse(marking.finished)
        app.runOnIdle { control.positionMs = 599_700; control.ended = true }
        app.waitForIdle()
        assertTrue(marking.finished)
    }

    @Test fun theScreenSaysWhereItPlaysTheMatchFrom() {
        show(fromServer = true)
        says(text(R.string.mark_no_copy))
        says(text(R.string.mark_no_copy_size, formatBytesInText(3_110_000_000)))
        serve.assertIsNotEnabled()
        app.onNodeWithContentDescription(text(R.string.mark_forward_10_description)).performClick()
        app.waitForIdle()
        says(text(R.string.mark_no_copy_size, formatBytesInText(3_110_000_000)))
        app.onNodeWithContentDescription(text(R.string.editor_play)).performClick()
        app.waitForIdle()
        silent(text(R.string.mark_no_copy))
        says(text(R.string.mark_first, text(R.string.mark_serve)))
    }

    @Test fun whileThePhoneComparesItsCopyNothingCanBeMarked() {
        show(checking = true)
        says(text(R.string.mark_checking_copy))
        // Something works, so the person does not take the dark picture for a broken one.
        app.onNode(hasProgressBarRangeInfo(ProgressBarRangeInfo.Indeterminate)).assertIsDisplayed()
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

    /** What the screen shows at a point of it, in pixels. */
    private fun colour(x: Float, y: Float): Int {
        app.waitForIdle()
        return app.runOnUiThread { app.activity.window.decorView.drawToBitmap() }.getPixel(x.toInt(), y.toInt())
    }

    @Test fun thePictureHasABorderWhileARallyIsOpen() {
        val filmed = FakeControl { Box(Modifier.fillMaxSize().testTag("picture")) }
        app.setContent { VolleyStatTheme { MarkRalliesScreen(match, marking, analysis, filmed.video, onMark = { tap -> tap(marking)?.also { marking = it } }, onOpenList = {}, onBack = {}) } }
        val box = app.onNodeWithTag("picture").fetchSemanticsNode().boundsInRoot
        val edge = { colour(box.left + 2, box.center.y) }
        val inside = { colour(box.left + 40, box.center.y) }
        val plain = edge() to inside()
        app.runOnIdle { filmed.positionMs = 5_000 }
        app.waitForIdle()
        serve.performClick()
        assertNotEquals("the eyes are on the match, so the picture says it too", plain.first, edge())
        assertEquals("the match itself stays free", plain.second, inside())
        button(text(R.string.mark_drop_serve)).performClick()
        assertEquals(plain.first, edge())
    }

    @Test fun theLineOfTheWholeMatchShowsThePlace() {
        marking = marking.copy(listed = listOf(Span(60_000, 90_000)))
        show()
        val bar = app.onNodeWithTag(MARK_BAR_TAG).performScrollTo().fetchSemanticsNode().boundsInRoot
        fun at(part: Float) = colour(bar.left + bar.width * part, bar.center.y)
        at(300_000)
        val here = at(0.5f)
        val track = at(0.75f)
        assertNotEquals("half of the match has passed", track, here)
        assertNotEquals("the listed rally is no place of the picture", here, at(0.125f))
        at(450_000)
        assertEquals(listOf(track, here), listOf(at(0.5f), at(0.75f)))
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
