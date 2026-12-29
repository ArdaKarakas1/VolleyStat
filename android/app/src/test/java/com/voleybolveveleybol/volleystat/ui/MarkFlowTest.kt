package com.voleybolveveleybol.volleystat.ui

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.AppViewModel
import com.voleybolveveleybol.volleystat.MarkServer
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.VolleyStatApp
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.marksOpen
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The way out of an analysis that found no rally, through the whole app and against a stand-in server: marking, the list, the confirmation, the report. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class MarkFlowTest {
    private val server = MarkServer()
    private val control = FakeControl()
    /** What each player of the marking screen and of the range editor was opened with: the start, and whether it plays at once. */
    private val players = mutableListOf<Pair<Long, Boolean>>()

    private val seededMatch = MatchRecord(
        "m1", "Kuzey", "Güney", 1L, LocalVideo("/none/m1.mp4", VideoSource.CAMERA, "m1.mp4", 10, "video/mp4", null, null, null, null),
        session = UploadSession("sha", "server-1", "upload-1", 10),
        check = VideoCheck("video-1", VideoCheck.READY, null, null, null, null, 600_000, null, emptyList()),
        analysis = AnalysisSummary("j1", AnalysisSummary.FAILED, mock = false, reviewOpen = 0, reviewTotal = 0),
    )

    @get:Rule(order = 0) val seeded = object : ExternalResource() {
        override fun before() {
            // See JourneyTest: the static factory would hand the view model another test's Application.
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
            TestAccounts.seed(
                ApplicationProvider.getApplicationContext(),
                StoredState(
                    detailQuestions = false,
                    matches = listOf(seededMatch),
                ),
            )
        }

        override fun after() = server.close()
    }
    @get:Rule(order = 1) val app = createAndroidComposeRule<ComponentActivity>()

    private lateinit var window: View
    private val vm get() = ViewModelProvider(app.activity)[AppViewModel::class.java]
    private fun text(id: Int, vararg arguments: Any) = app.activity.getString(id, *arguments)
    private fun gone(text: String) = app.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty()
    private fun idleUntil(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (true) {
            app.waitForIdle()
            if (condition()) return
            check(System.currentTimeMillis() < end) {
                val shown = app.onAllNodes(SemanticsMatcher("a text") { SemanticsProperties.Text in it.config }).fetchSemanticsNodes().flatMap { it.config[SemanticsProperties.Text] }.joinToString(" | ")
                "timed out waiting for $what; on the screen: $shown; the server saw ${server.requests}"
            }
            Thread.sleep(10)
        }
    }
    private fun waitFor(text: String) = idleUntil(text) { !gone(text) }
    private fun button(label: String) = app.onNode(hasClickAction() and hasText(label))
    private fun back() {
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
    }

    private fun openTheMatch() {
        vm.baseUrlOverride = server.url
        app.setContent {
            window = LocalView.current
            VolleyStatTheme {
                VolleyStatApp(
                    editorVideo = { _, startMs, _ ->
                        val plays = playing
                        remember {
                            players += startMs to plays
                            control.positionMs = startMs
                            control.playing = plays
                            control.video
                        }
                    },
                    clipPlayer = { _, _, _, _ -> },
                )
            }
        }
        waitFor("Kuzey - Güney")
        app.onAllNodesWithText("Kuzey - Güney", substring = true).onFirst().performClick()
    }

    /** The recording of this match is not on the phone, so the screen says that it plays it from the server. */
    private fun waitForThePlayer() = waitFor(text(R.string.mark_no_copy))

    private fun rally(start: Long, end: Long, winner: String) {
        app.runOnIdle { control.positionMs = start }
        app.waitForIdle()
        button(text(R.string.mark_serve)).performClick()
        app.runOnIdle { control.positionMs = end }
        app.waitForIdle()
        button(winner).performClick()
        app.waitForIdle()
    }

    @Test fun aPersonMarksTheMatchConfirmsTheListAndReadsTheReport() {
        openTheMatch()
        waitFor(text(R.string.analysis_failed_no_rallies))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        assertEquals("the match stands still until the person presses play", listOf(0L to false), players.toList())
        assertFalse("nothing keeps the display on yet", window.keepScreenOn)
        app.runOnIdle { control.play() }
        app.waitForIdle()
        assertTrue("nobody touches the phone while the match plays", window.keepScreenOn)
        app.runOnIdle { control.pause() }
        app.waitForIdle()
        assertFalse(window.keepScreenOn)

        rally(10_000, 20_000, "Kuzey")
        rally(30_000, 45_000, "Güney")
        rally(60_000, 70_000, "Kuzey")
        idleUntil("the first two rallies") { server.listed.size == 2 && vm.state.value.matches.single().marking!!.marks.size == 1 }
        assertTrue("the last one waits for the person", vm.state.value.matches.single().marking!!.marks.single().held)

        button(text(R.string.report_open_rallies)).performClick()
        waitFor(text(R.string.rallies_count, 3))
        waitFor(text(R.string.action_check_score))
        assertEquals(listOf("HOME", "AWAY", "HOME"), server.listed.map { it.winner })
        assertTrue("the marks wait no more", vm.state.value.matches.single().marking!!.marks.isEmpty())
        button(text(R.string.action_check_score)).performScrollTo().performClick()
        button(text(R.string.score_check_yes)).performClick()
        waitFor(text(R.string.rallies_confirmed))

        // Back is the analysis screen, and it calls nothing a failure any more.
        back()
        waitFor(text(R.string.analysis_complete_title))
        assertTrue(gone(text(R.string.analysis_failed_title)))
        app.onNodeWithText(text(R.string.stage_rallies_by_hand, 3)).assertExists()
        button(text(R.string.action_open_report)).performClick()
        waitFor(text(R.string.report_list_confirmed))
        app.onNodeWithText(text(R.string.report_source_by_hand)).performScrollTo().assertIsDisplayed()
        assertTrue("nobody knows what the analysis would have proposed", gone(text(R.string.report_rallies_total)))
    }

    /** Everything the person marked stays on the phone, and every screen says that its numbers lack it. */
    @Test fun withoutAConnectionTheScreensSayWhatTheServerDoesNotHave() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        rally(10_000, 20_000, "Kuzey")
        rally(30_000, 45_000, "Güney")
        idleUntil("the first rally") { server.listed.singleOrNull()?.winner != null && vm.state.value.matches.single().marking!!.marks.size == 1 }
        server.offline = { it.startsWith("POST") }
        rally(60_000, 70_000, "Kuzey")
        waitFor(text(R.string.mark_waiting, 1))
        // Leaving releases the last mark too.
        button(text(R.string.report_open_rallies)).performClick()
        waitFor(text(R.string.mark_waiting_list, 2))
        assertTrue("nobody confirms a list that lacks a rally", gone(text(R.string.action_check_score)))
        button(text(R.string.mark_resume)).assertIsDisplayed()

        back()
        waitFor(text(R.string.mark_waiting_list, 2))
        button(text(R.string.action_open_report)).performClick()
        waitFor(text(R.string.mark_waiting_report, 2))
        back(); back()
        waitFor(text(R.string.status_marking))
        assertTrue(gone(text(R.string.status_report_ready)))

        // The match opens where its marking goes on, and not on a report of a part of it. The connection is back.
        server.offline = { false }
        app.onAllNodesWithText("Kuzey - Güney", substring = true).onFirst().performClick()
        idleUntil("the marks") { vm.state.value.matches.single().marking!!.marks.isEmpty() }
        waitFor(text(R.string.analysis_marking_body, 3, text(R.string.mark_resume)))
        button(text(R.string.action_open_report)).performClick()
        idleUntil("the report of now") { gone(text(R.string.mark_waiting_report, 2)) && vm.analysis.value.report?.ralliesTotal == 3 }
        button(text(R.string.mark_resume)).performScrollTo().performClick()
        waitFor(text(R.string.mark_position, "01:10", "10:00"))
        assertEquals("the person comes back to the same second", 70_000L to false, players.last())
    }

    private fun leaveToTheList() {
        button(text(R.string.report_open_rallies)).performScrollTo().performClick()
        waitFor(text(R.string.rallies_title))
    }

    /** With a connection two rallies of a whole match are on the server a moment after the person leaves. No screen calls that a report. */
    @Test fun aMatchThatIsNotMarkedToItsEndIsFinishedNowhere() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        rally(10_000, 20_000, "Kuzey")
        rally(30_000, 45_000, "Güney")
        back()
        idleUntil("both rallies") { server.state == "COMPLETE" && server.listed.count { it.winner != null } == 2 && vm.state.value.matches.single().marking!!.marks.isEmpty() }
        waitFor(text(R.string.analysis_marking_body, 2, text(R.string.mark_resume)))
        assertTrue(gone(text(R.string.analysis_complete_title)) && gone(text(R.string.stage_review_done)))
        back()
        waitFor(text(R.string.home_section_now))
        waitFor(text(R.string.status_marking))
        button(text(R.string.nav_matches)).performClick()
        waitFor(text(R.string.status_marking))
        assertTrue(gone(text(R.string.status_report_ready)))

        // The person comes back, sees the match to its end and has nothing to go on with.
        app.onAllNodesWithText("Kuzey - Güney", substring = true).onFirst().performClick()
        waitFor(text(R.string.mark_resume))
        button(text(R.string.mark_resume)).performClick()
        waitForThePlayer()
        app.runOnIdle { control.play(); control.positionMs = 600_000; control.ended = true }
        app.waitForIdle()
        back()
        waitFor(text(R.string.analysis_complete_title))
        back()
        waitFor(text(R.string.status_report_ready))
        assertTrue(gone(text(R.string.status_marking)))
    }

    /** The third rally has a serve and no end. The person looks at the list and has to learn that it is not on it. */
    @Test fun aListWithAnOpenServeIsNotConfirmed() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        rally(10_000, 20_000, "Kuzey")
        app.runOnIdle { control.positionMs = 60_000 }
        app.waitForIdle()
        button(text(R.string.mark_serve)).performClick()
        leaveToTheList()
        waitFor(text(R.string.rallies_count, 1))
        waitFor(text(R.string.mark_open_serve_list, "01:00"))
        idleUntil("the winner") { server.listed.single().winner != null }
        app.waitForIdle()
        assertTrue(gone(text(R.string.action_check_score)))
        // The marking screen takes them back to it, and "Servisi Sil" is enough.
        button(text(R.string.mark_resume)).performClick()
        waitFor(text(R.string.mark_drop_serve))
        button(text(R.string.mark_drop_serve)).performClick()
        leaveToTheList()
        waitFor(text(R.string.action_check_score))
    }

    /**
     * An account loses its match for a while. The marks stay on the phone, the screens say so, and once the server shows the match
     * again the marks go: the person who comes back to the app does not have to look for a screen that starts them.
     */
    @Test fun marksThatWaitedForTheAccessGoWhenThePersonComesBackToTheApp() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        rally(10_000, 20_000, "Kuzey")
        rally(30_000, 45_000, "Güney")
        waitFor(text(R.string.match_no_access))
        // The mark made last still waits for the person, and it lies on this phone alone like the other one.
        waitFor(text(R.string.mark_only_here_no_access, 2))
        assertTrue(gone(text(R.string.mark_not_taken)))
        back()
        waitFor(text(R.string.match_no_access_title))
        waitFor(text(R.string.mark_only_here_no_access, 2))
        // Nothing asks while nobody does anything.
        app.waitForIdle()
        val requests = server.requests.size
        app.mainClock.advanceTimeBy(120_000)
        app.waitForIdle()
        assertEquals(requests, server.requests.size)

        app.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        server.refuse = { null }
        app.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        idleUntil("the marks") { vm.state.value.matches.single().marking!!.marks.isEmpty() }
        assertEquals(listOf("HOME", "AWAY"), server.listed.map { it.winner })
        waitFor(text(R.string.analysis_marking_body, 2, text(R.string.mark_resume)))
        listOf(text(R.string.match_no_access), text(R.string.mark_only_here_no_access, 2), text(R.string.mark_not_taken_list, 2)).forEach { assertTrue(it, gone(it)) }
    }

    /** The report is open while the account loses the match. With the access the marks go, and the report comes back with them. */
    @Test fun theReportThatWaitedForTheAccessComesBackWithIt() {
        server.put(10_000, 20_000, winner = "HOME")
        server.failure = null
        val marks = Marking(jobId = "j1", listVersion = 1, durationMs = 600_000, atMs = 50_000, listed = listOf(Span(10_000, 20_000)), marks = listOf(RallyMark(30_000, 45_000, "AWAY")))
        TestAccounts.seed(
            ApplicationProvider.getApplicationContext(),
            StoredState(
                detailQuestions = false,
                matches = listOf(seededMatch.copy(analysis = AnalysisSummary("j1", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 1), marking = marks)),
            ),
        )
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        openTheMatch()
        waitFor(text(R.string.match_no_access))

        app.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        server.refuse = { null }
        app.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        idleUntil("the marks") { vm.state.value.matches.single().marking!!.marks.isEmpty() }
        idleUntil("the report") { gone(text(R.string.match_no_access)) && vm.analysis.value.report != null }
        assertTrue(gone(text(R.string.mark_only_here_no_access, 1)))
    }

    /** The server refused a removal because the account had no access. With the access that refusal is over too. */
    @Test fun aRefusedRemovalIsForgottenOnceTheServerShowsTheMatchAgain() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        app.runOnUiThread { vm.removeMatch("m1") { error("the app forgot a match the server still holds") } }
        waitFor(text(R.string.match_no_access_title))
        server.refuse = { null }
        back()
        app.onAllNodesWithText("Kuzey - Güney", substring = true).onFirst().performClick()
        waitFor(text(R.string.mark_open))
        assertTrue(gone(text(R.string.match_no_access_title)))
    }

    /** The analysis made this list. A rally that waits, or a serve without an end, is a detail of a report that is there. */
    @Test fun anOrdinaryListOpensOnItsReportWhateverWaits() {
        server.put(10_000, 20_000, winner = "HOME")
        server.failure = null
        val analysed = seededMatch.copy(analysis = seededMatch.analysis!!.copy(state = AnalysisSummary.COMPLETE), marking = Marking(jobId = "j1", openServeMs = 30_000))
        assertTrue("the lists call it unfinished all the same", analysed.marksOpen)
        TestAccounts.seed(ApplicationProvider.getApplicationContext(), StoredState(detailQuestions = false, matches = listOf(analysed)))
        openTheMatch()
        waitFor(text(R.string.report_title))
        waitFor(text(R.string.mark_open_serve_report, "00:30"))
        assertTrue(gone(text(R.string.status_title)))
    }

    /** The mark that goes to the server is no rule, and a rule is sent on its own. */
    @Test fun theRuleScreenDoesNotTakeAMarkForARule() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        rally(10_000, 20_000, "Kuzey")
        rally(30_000, 45_000, "Güney")
        idleUntil("the first rally") { server.listed.singleOrNull()?.winner != null && vm.state.value.matches.single().marking!!.marks.size == 1 }
        val slow = CountDownLatch(1)
        server.before = { if (it.startsWith("POST /analyses")) slow.await(15, TimeUnit.SECONDS) }
        try {
            leaveToTheList()
            idleUntil("a mark on its way") { vm.analysis.value.run { correcting && sendingMarks } }
            // The list stays while the queue moves it on.
            app.onNodeWithText(text(R.string.rallies_count, 1)).assertIsDisplayed()
            button(text(R.string.rule_card_change)).performScrollTo().performClick()
            waitFor(text(R.string.rule_title))
            assertTrue("nobody sent a rule", gone(text(R.string.rule_sending)))
            button(text(R.string.rule_sets_option, 2)).performScrollTo().performClick()
            button(text(R.string.action_save_rule)).assertIsNotEnabled()
            back()
            waitFor(text(R.string.rallies_title))
        } finally {
            slow.countDown()
        }
        waitFor(text(R.string.rallies_count, 2))
    }

    /** A winner that went through makes the list on the screen an old one, and the next list comes only after the last mark. */
    @Test fun theListStaysOnTheScreenBetweenTwoMarks() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        val gates = List(2) { CountDownLatch(1) }
        val sent = AtomicInteger()
        val decided = AtomicBoolean()
        server.before = {
            if (it.startsWith("POST /analyses")) gates[sent.getAndIncrement()].await(15, TimeUnit.SECONDS)
            if (it.startsWith("POST /review-cards")) decided.set(true)
            // A screen that lost its list would read it again, and a fast answer would hide that.
            if (it == "GET /analyses/j1/rallies" && decided.get()) gates[1].await(15, TimeUnit.SECONDS)
        }
        try {
            rally(10_000, 20_000, "Kuzey")
            rally(30_000, 45_000, "Güney")
            leaveToTheList()
            gates[0].countDown()
            idleUntil("the second mark on its way") { sent.get() == 2 }
            app.waitForIdle()
            assertTrue("the list is behind the job", vm.analysis.value.run { currentRallies == null && sendingMarks })
            app.onNodeWithText(text(R.string.rallies_count, 1)).assertIsDisplayed()
        } finally {
            gates.forEach { it.countDown() }
        }
        waitFor(text(R.string.rallies_count, 2))
    }

    /** The serve of a rally that is still open lies long before the pause the person taps. */
    @Test fun aPauseBehindAnOpenServeLeadsToThatServe() {
        server.put(10_000, 20_000, winner = "HOME")
        server.failure = null
        openTheMatch()
        waitFor(text(R.string.action_open_report))
        vm.openMarking("m1")
        vm.mark("m1") { it.serve(1_000) }
        button(text(R.string.action_open_report)).performClick()
        waitFor(text(R.string.rallies_title))
        app.onNodeWithText(text(R.string.rallies_title)).performScrollTo().performClick()
        waitFor(text(R.string.rallies_count, 1))
        app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.rallies_gap, formatDuration(580_000))))
        app.onNode(hasClickAction() and hasText(text(R.string.rallies_gap, formatDuration(580_000)))).performClick()
        waitFor(text(R.string.editor_gap_help))
        button(text(R.string.mark_open_gap)).performScrollTo().performClick()
        // The open rally says why the screen does not stand at the pause. The size of the video stands below it.
        waitFor(text(R.string.mark_still_open, 1))
        waitFor(text(R.string.mark_no_copy_size, formatBytesInText(seededMatch.video.sizeBytes)))
        assertEquals(1_000L to false, players.last())
        app.runOnIdle { control.play() }
        waitFor(text(R.string.mark_open_rally, 1))
    }

    /** The app was closed in the middle of a match, and the gym has no connection. */
    @Test fun withoutAConnectionAPersonGoesOnWhereTheyClosedTheApp() {
        val marked = Marking(jobId = "j1", listVersion = 2, durationMs = 600_000, atMs = 50_000, listed = listOf(Span(10_000, 20_000)), marks = listOf(RallyMark(30_000, 45_000, "AWAY")))
        TestAccounts.seed(
            ApplicationProvider.getApplicationContext(),
            StoredState(detailQuestions = false, matches = listOf(seededMatch.copy(analysis = seededMatch.analysis!!.copy(state = AnalysisSummary.COMPLETE, failureCode = "NO_RALLIES_FOUND"), marking = marked))),
        )
        server.offline = { true }
        openTheMatch()
        waitFor(text(R.string.analysis_unreachable))
        app.onNodeWithText(text(R.string.mark_waiting_list, 1)).assertExists()
        button(text(R.string.mark_resume)).performClick()
        waitForThePlayer()
        assertEquals(50_000L to false, players.last())
        rally(60_000, 70_000, "Kuzey")
        assertEquals(listOf(30_000L, 60_000L), vm.state.value.matches.single().marking!!.marks.map { it.startMs })
    }

    @Test fun aLongPauseOfAnOrdinaryListOpensTheMarkingScreenAtItsStart() {
        server.put(10_000, 20_000, winner = "HOME")
        server.put(100_000, 110_000, winner = "AWAY")
        server.put(130_000, 140_000, winner = "AWAY")
        server.failure = null
        openTheMatch()
        waitFor(text(R.string.action_open_report))
        button(text(R.string.action_open_report)).performClick()
        waitFor(text(R.string.rallies_title))
        assertTrue("the analysis found this list, so the report leads to the list", gone(text(R.string.mark_open)))
        app.onNodeWithText(text(R.string.rallies_title)).performScrollTo().performClick()
        waitFor(text(R.string.rallies_count, 3))
        button(text(R.string.mark_open)).assertExists()
        fun openGap(length: String) {
            app.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text(R.string.rallies_gap, length)))
            app.onNode(hasClickAction() and hasText(text(R.string.rallies_gap, length))).performClick()
            waitFor(text(R.string.editor_gap_help))
        }
        openGap(formatDuration(20_000))
        assertTrue("one rally fits into a short pause", gone(text(R.string.mark_open_gap)))
        back()
        waitFor(text(R.string.rallies_count, 3))
        openGap(formatDuration(80_000))
        button(text(R.string.mark_open_gap)).performScrollTo().performClick()
        waitForThePlayer()
        assertEquals(20_000L to false, players.last())
        rally(30_000, 40_000, "Kuzey")
        // The list lies below, and there is only one of it.
        button(text(R.string.report_open_rallies)).performScrollTo().performClick()
        waitFor(text(R.string.rallies_count, 4))
        assertEquals(listOf(10_000L, 30_000L, 100_000L, 130_000L), server.listed.map { it.start })
        back()
        waitFor(text(R.string.report_title))
    }

    @Test fun anEmptyListLeadsToTheMarkingScreenAndToNothingElse() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        button(text(R.string.report_open_rallies)).performClick()
        waitFor(text(R.string.rallies_count, 0))
        button(text(R.string.mark_open)).assertIsDisplayed()
        listOf(R.string.action_check_score, R.string.action_go_review, R.string.rallies_help).forEach { assertTrue(gone(text(it))) }
    }

    /** Android rebuilds the activity for another text size. The person has not left: the last mark can still be taken back. */
    @Test fun aRebuiltActivityKeepsThePlaceAndTheLastMark() {
        openTheMatch()
        waitFor(text(R.string.mark_open))
        button(text(R.string.mark_open)).performClick()
        waitForThePlayer()
        rally(10_000, 20_000, "Kuzey")
        app.runOnIdle { control.play(); control.positionMs = 25_000 }
        app.waitForIdle()
        app.activityRule.scenario.recreate()
        val marking = vm.state.value.matches.single().marking!!
        assertEquals(25_000L, marking.atMs)
        assertTrue(marking.marks.single().held)
        assertTrue(server.listed.isEmpty())
        assertNull(marking.openServeMs)
    }
}
