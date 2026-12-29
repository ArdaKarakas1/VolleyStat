package com.voleybolveveleybol.volleystat.ui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.AppViewModel
import com.voleybolveveleybol.volleystat.MainActivity
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.data.ApiClient
import com.voleybolveveleybol.volleystat.data.ApiException
import com.voleybolveveleybol.volleystat.data.MatchInfo
import com.voleybolveveleybol.volleystat.data.SignedIn
import com.voleybolveveleybol.volleystat.data.UploadCancelled
import com.voleybolveveleybol.volleystat.data.UploadEngine
import com.voleybolveveleybol.volleystat.data.UploadException
import com.voleybolveveleybol.volleystat.data.VideoBytes
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Settings
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

private const val HOME_TEAM = "E2E İlk Telefon"
private const val AWAY_TEAM = "E2E Konuk"

/**
 * One account on two phones, against a running backend with the demo analyzer (see [AppFlowE2eTest] for how to start it).
 * The first phone is the app's own API client and upload engine; the second is the whole app, which starts empty and logs in
 * through the form. The second phone knows only what the server tells it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class NewPhoneE2eTest {
    // See JourneyTest: the static factory would hand the view model another test's Application.
    @get:Rule(order = 0) val freshViewModelFactory = object : ExternalResource() {
        override fun before() {
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
        }
    }
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    private val url = System.getenv("VOLLEYSTAT_E2E_URL")
    private val clip = System.getenv("VOLLEYSTAT_E2E_VIDEO")?.let(::File)
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private var account: Pair<SignedIn, String>? = null
    private var scenario: ActivityScenario<MainActivity>? = null
    private val firstPhone by lazy { ApiClient(url!!, token = account!!.first.token) }

    @Before fun openAnAccount() {
        assumeTrue("needs VOLLEYSTAT_E2E_URL and VOLLEYSTAT_E2E_VIDEO", url != null && clip != null && clip.isFile)
        account = TestAccounts.registerOnBackend(url!!)
    }

    /** The server deletes the matches with the account, so a test that stops half way leaves nothing behind. */
    @After fun deleteTheAccount() {
        scenario?.close()
        account?.let { (signedIn, password) -> TestAccounts.deleteOnBackend(url!!, signedIn, password) }
    }

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun shown(value: String) = compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(value: String) = compose.waitUntil(30_000) { shown(value) }
    private fun tap(id: Int) = compose.onAllNodesWithText(text(id)).onFirst().performClick()

    /** The first phone sends the clip, and stops after [chunks] parts when the test names a number. */
    private fun send(session: UploadSession = UploadSession(), chunks: Int = Int.MAX_VALUE): Pair<UploadSession, VideoCheck?> {
        var saved = session
        var sent = 0
        val check = try {
            UploadEngine(firstPhone).run(
                session, MatchInfo(HOME_TEAM, AWAY_TEAM), "mac.mp4", "video/mp4", VideoBytes(clip!!.length()) { clip.inputStream() },
                onSession = { if (it.sentBytes > saved.sentBytes) sent++; saved = it }, onProgress = { _, _, _ -> }, cancelled = { sent >= chunks },
            )
        } catch (stopped: UploadCancelled) {
            null
        }
        return saved to check
    }

    /** The app on an empty phone, from the login form to the list of the matches. */
    private fun openTheSecondPhone() {
        TestAccounts.device(context, Settings(welcomeSeen = true, accountSeen = true, legacyHandled = true))
        val launched = ActivityScenario.launch(MainActivity::class.java)
        scenario = launched
        lateinit var viewModel: AppViewModel
        launched.onActivity { viewModel = ViewModelProvider(it)[AppViewModel::class.java] }
        viewModel.baseUrlOverride = url
        compose.waitForIdle()
        val (signedIn, password) = account!!
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_username))).performTextReplacement(signedIn.user.username)
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_password))).performTextReplacement(password)
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).performClick()
        waitFor(text(R.string.home_new_match_body))
        tap(R.string.nav_matches)
        waitFor("$HOME_TEAM - $AWAY_TEAM")
    }

    private fun confirmTheDeletion() {
        compose.onNode(hasClickAction() and hasText(text(R.string.action_delete)) and hasAnyAncestor(isDialog())).performClick()
        waitFor(text(R.string.home_no_matches))
        assertEquals("the server holds no match of the account", emptyList<Any>(), firstPhone.matches())
    }

    /** What the server answers to an upload of the largest size it takes. */
    private fun answerToALargeUpload(): String? {
        val matchId = UUID.randomUUID().toString()
        firstPhone.putMatch(matchId, MatchInfo("E2E Yeni", AWAY_TEAM))
        return try {
            firstPhone.createUpload(matchId, "yeni.mp4", firstPhone.health().maxVideoBytes, "video/mp4", "0".repeat(64))
            null
        } catch (refused: ApiException) {
            refused.code
        } finally {
            firstPhone.deleteMatch(matchId)
        }
    }

    @Test fun aSecondPhoneShowsTheReportOfTheFirstAndItsDeletionFreesTheQuota() {
        val (session, check) = send()
        var job = firstPhone.startAnalysis(check!!.videoId, "e2e-${UUID.randomUUID()}")
        val deadline = System.nanoTime() + 60_000_000_000
        while (job.state == AnalysisSummary.QUEUED || job.state == AnalysisSummary.PROCESSING) {
            assertTrue("the job did not finish within a minute", System.nanoTime() < deadline)
            Thread.sleep(200)
            job = firstPhone.latestAnalysis(check.videoId)!!
        }
        // The person on the first phone says who won each rally: the home team all but the last.
        val cards = firstPhone.reviewCards(job.id, "SCORE").cards
        cards.forEachIndexed { index, card ->
            firstPhone.decide(card.id, if (index == cards.lastIndex) "AWAY" else "HOME", card.version, "e2e-${UUID.randomUUID()}")
        }
        val report = firstPhone.report(session.serverMatchId!!)!!
        assertEquals(cards.size - 1 to 1, report.home.points.value to report.away.points.value)
        assertEquals("the video holds a part of the quota", "QUOTA_EXCEEDED", answerToALargeUpload())

        openTheSecondPhone()
        waitFor(text(R.string.status_report_ready))
        compose.onNodeWithText("$HOME_TEAM - $AWAY_TEAM").performClick()
        waitFor(text(R.string.report_verification_done))
        compose.onNodeWithText("${cards.size - 1}-1").assertIsDisplayed()

        compose.onNode(hasClickAction() and hasText(text(R.string.report_status_body))).performScrollTo().performClick()
        waitFor(text(R.string.action_open_report))
        compose.onNode(hasClickAction() and hasContentDescription(text(R.string.action_delete_match))).performClick()
        confirmTheDeletion()
        // A test machine may still lack the free disk for a video of that size, and its answer is another one then.
        assertNotEquals("QUOTA_EXCEEDED", answerToALargeUpload())
    }

    @Test fun aDeletionOnTheSecondPhoneEndsTheUploadOfTheFirst() {
        val (started, none) = send(chunks = 1)
        assumeTrue("needs a clip of more than one part", none == null && started.uploadId != null)

        openTheSecondPhone()
        waitFor(text(R.string.status_upload_unfinished))
        compose.onNodeWithText("$HOME_TEAM - $AWAY_TEAM").performClick()
        waitFor(text(R.string.upload_unfinished_title))
        compose.onNodeWithText(text(R.string.action_delete_match)).performClick()
        confirmTheDeletion()

        val refused = runCatching { send(started) }.exceptionOrNull()
        assertEquals("UPLOAD_NOT_FOUND", (refused as? UploadException)?.serverCode)
        assertEquals("the first phone opened nothing again by itself", emptyList<Any>(), firstPhone.matches())
    }
}
