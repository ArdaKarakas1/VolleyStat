package com.voleybolveveleybol.volleystat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.BuildConfig
import com.voleybolveveleybol.volleystat.MainActivity
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.data.ApiClient
import com.voleybolveveleybol.volleystat.data.SignedIn
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.ServerTarget
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

private const val HOME_TEAM = "E2E Yükleme Ev"
private const val AWAY_TEAM = "E2E Yükleme Misafir"

/**
 * The upload as the user starts it: from the check screen of a setup that already holds a
 * recorded file, through "Yüklemeyi Başlat", to the status screen that follows the upload into
 * the analysis. Runs under the same conditions as [AppFlowE2eTest].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class AppUploadFlowE2eTest {
    private val url = System.getenv("VOLLEYSTAT_E2E_URL")
    private val clip = System.getenv("VOLLEYSTAT_E2E_VIDEO")?.let(::File)
    /** The account the test opens on the backend (VOLLEYSTAT_SIGNUP=open) and deletes afterwards. */
    private var account: SignedIn? = null
    private var password: String? = null
    private val store get() = TestAccounts.space(ApplicationProvider.getApplicationContext(), account!!.user.id).store

    /** A draft as the recording screen leaves it: two team names and a file in private storage. */
    @get:Rule(order = 0) val draftWithRecording = object : ExternalResource() {
        override fun before() {
            assumeTrue("needs a backend on ${BuildConfig.API_URL_USB}", url == BuildConfig.API_URL_USB && clip != null && clip.isFile)
            // See JourneyTest: the static factory would hand the view model another test's Application.
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
            val (opened, secret) = TestAccounts.registerOnBackend(url!!)
            account = opened
            password = secret
            TestAccounts.seed(
                ApplicationProvider.getApplicationContext(),
                StoredState(
                    draft = Draft(
                        homeTeam = HOME_TEAM, awayTeam = AWAY_TEAM,
                        video = LocalVideo(clip!!.path, VideoSource.CAMERA, clip.name, clip.length(), "video/mp4", null, null, null, null),
                    ),
                ),
                TestAccounts.sessionOf(opened),
                TestAccounts.SIGNED_IN_PHONE.copy(serverTarget = ServerTarget.USB_DEVICE),
            )
        }

        override fun after() {
            val opened = account ?: return
            runCatching { store.load().matches.singleOrNull()?.session?.serverMatchId?.let { ApiClient(url!!, token = opened.token).deleteMatch(it) } }
            TestAccounts.deleteOnBackend(url!!, opened, password!!)
        }
    }
    @get:Rule(order = 1) val app = createAndroidComposeRule<MainActivity>()

    private fun text(id: Int) = app.activity.getString(id)

    @Test fun startingTheUploadFromTheCheckScreenStaysOnTheStatusScreenUntilReview() {
        // Back into the unfinished setup and through its steps, as a user returning to the app would go.
        app.onNodeWithText(text(R.string.home_draft_action)).performClick()
        app.onNodeWithText(text(R.string.action_continue)).performClick()
        app.onNodeWithText(text(R.string.match_teams_title)).assertIsDisplayed()
        app.onNodeWithText(text(R.string.action_continue)).performClick()
        app.onNodeWithText(text(R.string.source_existing_action)).performClick()

        app.onNodeWithText(text(R.string.check_title)).assertIsDisplayed()
        app.onNodeWithText(text(R.string.check_rights)).performScrollTo().performClick()
        app.onNodeWithText(text(R.string.action_start_upload)).assertIsEnabled().performClick()

        // The app must stay on the status screen: that screen is what follows the upload into the
        // analysis. Being sent back to the home screen here left the analysis unwatched.
        app.waitUntil(60_000) { app.onAllNodesWithText(text(R.string.action_start_review)).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(text(R.string.status_title)).assertIsDisplayed()
        app.onNodeWithText(text(R.string.demo_title)).assertIsDisplayed()

        val match = store.load().matches.single()
        assertEquals(VideoCheck.READY, match.check!!.status)
        assertEquals(clip!!.length(), match.session.sentBytes)
        assertNotNull(match.session.serverMatchId)
        // The match on the phone names the job the server has.
        val job = ApiClient(url!!, token = account!!.token).latestAnalysis(match.check!!.videoId)!!
        assertEquals(job.id, match.analysis!!.jobId)

        app.onNodeWithText(text(R.string.action_start_review)).performClick()
        // The first review of this account asks what to ask, once.
        app.waitUntil(30_000) { app.onAllNodesWithText(text(R.string.review_ask_title)).fetchSemanticsNodes().isNotEmpty() }
        app.onNodeWithText(text(R.string.review_ask_winner)).performClick()
        app.waitUntil(30_000) { app.onAllNodesWithText(app.activity.getString(R.string.review_position, 1, job.rallies)).fetchSemanticsNodes().isNotEmpty() }
    }
}
