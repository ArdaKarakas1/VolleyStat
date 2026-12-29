package com.voleybolveveleybol.volleystat.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.BuildConfig
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.VolleyStatApp
import com.voleybolveveleybol.volleystat.data.ApiClient
import com.voleybolveveleybol.volleystat.data.MatchInfo
import com.voleybolveveleybol.volleystat.data.SignedIn
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.data.UploadEngine
import com.voleybolveveleybol.volleystat.data.VideoBytes
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.ServerTarget
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

private const val HOME_TEAM = "İşaret Ev"
private const val AWAY_TEAM = "İşaret Misafir"

/**
 * The whole way out of an analysis that finds no rally, against a running backend with the analyzer "motion-baseline": the
 * analysis of a picture that stands still fails, a person marks the rallies, picks a winner that was left open, confirms the
 * scores and reads the report. After every step the server is asked what it holds.
 *
 * The demo analyzer always finds rallies, so this test needs a server and a video of its own (README, "Testler") and does not
 * carry the name of the end-to-end tests that run against the demo. As in RallyFixE2eTest a stand-in holds the place of the
 * video: this proves the way of a mark to the report, and nothing about playback.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RallyMarkRealServerTest {
    private val url = System.getenv("VOLLEYSTAT_E2E_URL")
    private val still = System.getenv("VOLLEYSTAT_E2E_STILL_VIDEO")?.let(::File)
    private var videoId: String? = null
    private var matchId: String? = null
    private var account: SignedIn? = null
    private var password: String? = null
    private val control = FakeControl()

    /** Uploads the video and stores the match the way the app itself would have left it. */
    @get:Rule(order = 0) val acceptedMatch = object : ExternalResource() {
        override fun before() {
            assumeTrue("needs a backend on ${BuildConfig.API_URL_USB} that runs motion-baseline", url == BuildConfig.API_URL_USB && still != null && still.isFile)
            // See JourneyTest: the static factory would hand the view model another test's Application.
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)

            val (opened, secret) = TestAccounts.registerOnBackend(url!!)
            account = opened
            password = secret
            var session = UploadSession()
            val check = UploadEngine(ApiClient(url, token = opened.token)).run(
                session, MatchInfo(HOME_TEAM, AWAY_TEAM), "still.mp4", "video/mp4", VideoBytes(still!!.length()) { still.inputStream() },
                onSession = { session = it }, onProgress = { _, _, _ -> }, cancelled = { false },
            )
            videoId = check.videoId
            matchId = session.serverMatchId
            TestAccounts.seed(
                ApplicationProvider.getApplicationContext(),
                StoredState(
                    detailQuestions = false,
                    matches = listOf(
                        MatchRecord(
                            "m1", HOME_TEAM, AWAY_TEAM, System.currentTimeMillis(),
                            LocalVideo(still.path, VideoSource.GALLERY, still.name, still.length(), "video/mp4", check.durationMs, check.width, check.height, null),
                            session = session, check = check, checkedAtMs = System.currentTimeMillis(),
                        )
                    ),
                ),
                TestAccounts.sessionOf(opened),
                TestAccounts.SIGNED_IN_PHONE.copy(serverTarget = ServerTarget.USB_DEVICE),
            )
        }

        override fun after() {
            val opened = account ?: return
            matchId?.let { runCatching { ApiClient(url!!, token = opened.token).deleteMatch(it) } }
            TestAccounts.deleteOnBackend(url!!, opened, password!!)
        }
    }
    @get:Rule(order = 1) val app = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int, vararg args: Any) = app.activity.getString(id, *args)
    private fun shown(text: String) = app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(text: String) = app.waitUntil(30_000) { shown(text) }
    private fun tap(label: String) = app.onNode(hasClickAction() and hasText(label)).performClick()
    private fun tap(id: Int) = tap(text(id))
    private fun back() {
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
    }

    /** The person watches until [positionMs]. */
    private fun watchTo(positionMs: Long) {
        app.runOnUiThread { control.positionMs = positionMs }
        app.waitForIdle()
    }

    private fun mark(startMs: Long, endMs: Long, end: String) {
        watchTo(startMs)
        tap(R.string.mark_serve)
        watchTo(endMs)
        tap(end)
        // The rare buttons rest for a moment after a tap.
        app.mainClock.advanceTimeBy(700)
    }

    @Test fun aMatchWithoutAFoundRallyEndsInAConfirmedReport() {
        app.setContent {
            VolleyStatTheme { VolleyStatApp(editorVideo = { _, startMs, _ -> remember { control.positionMs = startMs; control.video } }) }
        }
        val api = ApiClient(url!!, token = account!!.token)

        // Home and the match list ask the server for the analysis nobody asked for yet, and read it again when they open.
        app.waitUntil(60_000) {
            app.onAllNodesWithText(text(R.string.nav_home)).onFirst().performClick()
            app.onAllNodesWithText(text(R.string.nav_matches)).onFirst().performClick()
            shown(text(R.string.status_analysis_failed))
        }
        val job = api.latestAnalysis(videoId!!)!!
        assertEquals(AnalysisSummary.FAILED to "NO_RALLIES_FOUND", job.state to job.failureCode)
        assertTrue("the server takes rallies for this match", job.canAddRallies)

        app.onNodeWithText("$HOME_TEAM - $AWAY_TEAM").performClick()
        waitFor(text(R.string.analysis_failed_no_rallies))
        tap(R.string.mark_open)
        app.waitUntil(30_000) { app.onAllNodes(hasClickAction() and hasText(text(R.string.mark_serve))).fetchSemanticsNodes().isNotEmpty() }

        // Four rallies. The first one was a replay and starts again, and the person did not see who won the third.
        watchTo(1_000)
        tap(R.string.mark_serve)
        tap(R.string.mark_drop_serve)
        app.mainClock.advanceTimeBy(700)
        mark(5_000, 12_000, HOME_TEAM)
        mark(20_000, 31_500, AWAY_TEAM)
        mark(40_000, 47_250, text(R.string.mark_winner_later))
        mark(60_000, 66_000, AWAY_TEAM)
        tap(R.string.mark_change_winner)
        waitFor(text(R.string.mark_won, 4, HOME_TEAM))
        tap(R.string.report_open_rallies)

        waitFor(text(R.string.rallies_count, 4))
        waitFor(text(R.string.rallies_not_ready, 1))
        api.rallies(job.id).let { list ->
            assertEquals(listOf(5_000L to 12_000L, 20_000L to 31_500L, 40_000L to 47_250L, 60_000L to 66_000L), list.rallies.map { it.startMs to it.endMs })
            assertEquals(listOf("HOME", "AWAY", null, "HOME"), list.rallies.map { it.winner })
            assertTrue("a person made every rally", list.rallies.none { it.fromAnalyzer })
            assertFalse(list.confirmed)
        }
        assertEquals(AnalysisSummary.NEEDS_REVIEW, api.latestAnalysis(videoId!!)!!.state)

        // Unfinished, the report counts the list and says that it counts nothing else.
        back()
        waitFor(text(R.string.analysis_marking_body, 4, text(R.string.mark_resume)))
        assertFalse("the analysis is no failure any more", shown(text(R.string.analysis_failed_title)))
        tap(R.string.action_open_report)
        waitFor(text(R.string.report_open_review, 1))
        app.onNodeWithText(text(R.string.report_source_by_hand)).performScrollTo().assertIsDisplayed()
        api.report(matchId!!)!!.let {
            assertEquals(null to 4, it.ralliesProposed to it.ralliesTotal)
            assertTrue("rallies may be missing until the person confirms the list", it.ralliesMayBeMissing)
        }

        // The question the person left open, then the confirmation.
        app.onNodeWithText(text(R.string.report_open_review, 1)).performScrollTo().performClick()
        waitFor(text(R.string.review_position, 3, 4))
        app.onNodeWithText(AWAY_TEAM).performClick()
        waitFor(text(R.string.review_empty_title))
        tap(R.string.rallies_title)
        waitFor(text(R.string.action_check_score))
        app.onNode(hasClickAction() and hasText(text(R.string.action_check_score))).performScrollTo().performClick()
        tap(R.string.score_check_yes)
        waitFor(text(R.string.rallies_confirmed))
        api.rallies(job.id).let {
            assertTrue(it.confirmed)
            assertEquals(listOf(Rally.VERIFIED), it.rallies.map(Rally::status).distinct())
        }

        val report = api.report(matchId!!)!!
        assertEquals(2 to 2, report.home.points.value to report.away.points.value)
        assertEquals(4, report.ralliesUserCreated)
        assertNull("nobody knows what the analysis would have proposed", report.ralliesProposed)
        assertFalse(report.ralliesMayBeMissing)
        assertEquals(AnalysisSummary.COMPLETE, api.latestAnalysis(videoId!!)!!.state)
    }
}
