package com.voleybolveveleybol.volleystat.ui

import com.voleybolveveleybol.volleystat.data.StandInStorage
import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.content.res.Configuration
import android.database.MatrixCursor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.Parcel
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.voleybolveveleybol.volleystat.AccountStandIn
import com.voleybolveveleybol.volleystat.AppViewModel
import com.voleybolveveleybol.volleystat.MainActivity
import com.voleybolveveleybol.volleystat.MarkServer
import com.voleybolveveleybol.volleystat.MatchList
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.VolleyStatApp
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.partJson
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The app as MainActivity shows it, with a stand-in video: the range editor needs a picture before it lets the user mark. */
class EditorActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            VolleyStatTheme { VolleyStatApp(editorVideo = { _, startMs, _ -> remember { control.positionMs = startMs; control.video } }) }
        }
    }

    /** With [stoppedState] set, a rebuild uses the state Android saved when the activity stopped, as on the phone. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        stoppedState?.let { outState.clear(); outState.putAll(it) }
    }

    companion object {
        var control = FakeControl()
        var stoppedState: Bundle? = null
    }
}

/** The gallery's provider. While [held] is set it is slow, as a provider that fetches the video from elsewhere is. */
class SlowGallery : ContentProvider() {
    override fun onCreate() = true
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, arguments: Array<out String>?, order: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
            asked++
            held?.await(15, TimeUnit.SECONDS)
            addRow(arrayOf<Any>("mac.mp4", 4096L))
        }
    override fun getType(uri: Uri) = "video/mp4"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, arguments: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, arguments: Array<out String>?) = 0

    companion object {
        @Volatile var held: CountDownLatch? = null
        @Volatile var asked = 0
    }
}

/**
 * Android rebuilds the activity for a text size, a language and more. The view model and what it does live on, and
 * the navigation is a new one: what ends meanwhile has to reach the screen that is there now. The rebuild comes before the
 * answer, or the answer comes while the app is in the background and Android then builds the screen from the state it saved
 * earlier.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class RebuildFlowTest {
    // See JourneyTest: the static factory would hand the view model another test's Application.
    @get:Rule(order = 0) val freshViewModelFactory = object : ExternalResource() {
        override fun before() {
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
        }
    }
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val standIn = AccountStandIn()
    private val camera = StandInCamera(ApplicationProvider.getApplicationContext())
    private var scenario: ActivityScenario<EditorActivity>? = null
    private lateinit var viewModel: AppViewModel

    @Before fun prepare() {
        EditorActivity.control = FakeControl()
        EditorActivity.stoppedState = null
        SlowGallery.held = null
        SlowGallery.asked = 0
        shadowOf(context.packageManager).addActivityIfNotPresent(ComponentName(context, EditorActivity::class.java))
    }

    @After fun stop() {
        EditorActivity.stoppedState = null
        scenario?.close()
        standIn.close()
        camera.close()
    }

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun shown(value: String) = compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun shown(id: Int) = shown(text(id))
    private fun described(id: Int) = compose.onAllNodesWithContentDescription(text(id)).fetchSemanticsNodes().isNotEmpty()
    private fun button(id: Int, inDialog: Boolean = false) =
        compose.onNode(hasClickAction() and hasText(text(id)) and (if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog())))
    private fun count(route: String) = standIn.requests.count { it.first == route }

    /** Waits for a condition on the view model's state, which only moves while the main thread runs what was posted to it. */
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (true) {
            compose.waitForIdle()
            if (condition()) return
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }
    private fun waitFor(value: String) = until("'$value'") { shown(value) }
    private fun waitFor(id: Int) = waitFor(text(id))

    /** The same while the activity is stopped. Only the main looper runs then: a stopped window composes nothing. */
    private fun untilStopped(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun launch(stored: StoredState) {
        standIn.add(TestAccounts.SESSION.username, TestAccounts.SESSION.displayName, "bir iki uc dort", token = TestAccounts.SESSION.token, id = TestAccounts.SESSION.userId)
        TestAccounts.seed(context, stored)
        val launched = ActivityScenario.launch(EditorActivity::class.java)
        scenario = launched
        launched.onActivity { viewModel = ViewModelProvider(it)[AppViewModel::class.java] }
        viewModel.baseUrlOverride = standIn.baseUrl
        compose.waitForIdle()
    }

    private fun rebuild() {
        scenario!!.recreate()
        compose.waitForIdle()
        scenario!!.onActivity { assertSame("the view model lives through the rebuild", viewModel, ViewModelProvider(it)[AppViewModel::class.java]) }
    }

    /** Another app is in front: this one is stopped, and Android has saved its state, as it does right after the stop. */
    private fun toBackground() {
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.onActivity { activity ->
            val saved = Bundle()
            InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(activity, saved)
            // A copy of its own, as the phone's: the save at the rebuild must not write into it.
            val bytes = Parcel.obtain().run { writeBundle(saved); marshall().also { recycle() } }
            EditorActivity.stoppedState = Parcel.obtain().run { unmarshall(bytes, 0, bytes.size); setDataPosition(0); readBundle(activity.classLoader) }
        }
    }

    /** The user comes back after changing the phone's text size: Android builds the stopped activity again from its saved state. */
    private fun backRebuilt() {
        scenario!!.recreate()
        EditorActivity.stoppedState = null
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
    }

    private fun systemBack() {
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    // ----- The display stays on while an upload or the camera needs it, on every screen -----

    /** Whether the window on screen now keeps the display on: Android asks its visible views for that. */
    private fun awake(): Boolean {
        fun android.view.View.asks(): Boolean = keepScreenOn || (this is android.view.ViewGroup && (0 until childCount).any { getChildAt(it).asks() })
        var asks = false
        compose.waitForIdle()
        scenario!!.onActivity { asks = it.window.decorView.asks() }
        return asks
    }

    @Test fun anUploadKeepsTheDisplayOnOnEveryScreenUntilItEnds() {
        val answer = CountDownLatch(1).also { standIn.hold["GET /health"] = it }
        val film = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-7.mp4").apply { writeBytes(ByteArray(10)) }
        val video = LocalVideo(film.path, VideoSource.CAMERA, film.name, 10, "video/mp4", null, null, null, null)
        launch(StoredState(matches = listOf(MatchRecord("U", "Ev", "Misafir", 1L, video))))
        assertFalse("nothing runs yet", awake())

        viewModel.resumeUpload("U")
        assertTrue("on Home", awake())
        compose.onNodeWithText(text(R.string.nav_profile)).performClick()
        assertTrue("on another tab", awake())
        compose.onNodeWithText(text(R.string.nav_matches)).performClick()
        compose.onNodeWithText("Ev - Misafir").performClick()
        waitFor(R.string.status_title)
        assertTrue("on the match's own screen", awake())
        rebuild()
        assertTrue("in the window Android built again", awake())

        button(R.string.action_pause).performClick()
        answer.countDown()
        until("the pause") { viewModel.state.value.upload?.running == false }
        assertFalse("a paused upload needs no display", awake())
    }

    @Test fun theCameraScreenKeepsTheDisplayOnAndLetsItGoWhenItCloses() {
        slowCamera()
        launch(StoredState(draft = draft))
        toSource()
        assertFalse(awake())
        button(R.string.action_record).performClick()
        until("the camera screen") { described(R.string.record_start) }
        assertTrue(awake())
        cameraMayStart()
        systemBack()
        waitFor(R.string.source_title)
        assertFalse(awake())
    }

    /** Nobody films there: the app still asks for the camera, or the phone has none. */
    @Test fun aCameraScreenWithoutACameraLetsTheDisplayGo() {
        shadowOf(context).denyPermissions(Manifest.permission.CAMERA)
        launch(StoredState(draft = draft))
        toSource()
        button(R.string.action_record).performClick()
        waitFor(R.string.record_permission_title)
        assertFalse("the question for the camera", awake())
        systemBack()
        waitFor(R.string.source_title)

        slowCamera()
        button(R.string.action_record).performClick()
        until("the camera screen") { described(R.string.record_start) }
        assertTrue("the camera may still come", awake())
        cameraMayStart()
        waitFor(R.string.record_no_camera)
        assertFalse(awake())
    }

    // ----- Home and Maçlar ask the server for the state of a match -----

    private val analysing = MatchRecord(
        "M", "Ev", "Misafir", 1L, LocalVideo("/none/mac.mp4", VideoSource.CAMERA, "mac.mp4", 10, "video/mp4", null, null, null, null),
        session = UploadSession("sha", "server-1", "upload-1", 10),
        check = VideoCheck("video-7", VideoCheck.READY, null, null, null, null, null, null, emptyList()),
        analysis = AnalysisSummary("j7", AnalysisSummary.QUEUED, mock = false, reviewOpen = 0, reviewTotal = 0),
    )
    /** The list of the account's matches carries the state of every analysis. */
    private val question = "GET /matches"
    private fun answerWith(state: String) {
        val job = JSONObject().put("id", "j7").put("videoId", "video-7").put("state", state).put("mock", false).put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE"))
            .put("counts", JSONObject().put("rallies", 3).put("reviewOpen", 3).put("reviewTotal", 3))
        standIn.matches = JSONArray().put(
            JSONObject().put("id", "server-1").put("homeTeamName", "Ev").put("awayTeamName", "Misafir").put("kind", "TRAINING").put("createdAt", "2026-12-29T10:00:00Z")
                .put("rules", JSONObject().put("setsToWin", 3).put("setTarget", 25).put("decidingSetTarget", 15))
                .put("upload", JSONObject.NULL).put("video", JSONObject().put("id", "video-7").put("status", "READY").put("quality", JSONObject())).put("analysis", job),
        )
    }

    /** The app asks while it starts, when it does not know the stand-in's address yet. Once that round ended, the stand-in gets its first question. */
    private fun firstQuestion() = until("the first question") {
        // A round that has asked can end before the next look here, and another call would then ask a second time.
        if (count(question) == 0) viewModel.refreshMatches()
        count(question) > 0
    }

    @Test fun homeShowsTheNewStateOfAMatchAlsoWhenTheAnswerComesAfterARebuild() {
        val answer = CountDownLatch(1).also { standIn.hold[question] = it }
        answerWith("PROCESSING")
        launch(StoredState(matches = listOf(analysing)))
        firstQuestion()
        rebuild()
        answer.countDown()
        until("the answer") { viewModel.state.value.matches.single().analysis?.state == "PROCESSING" }
        assertEquals("the rebuilt Home joins the round that runs", 1, count(question))

        // The server ends its work while the phone is in a pocket, and nothing asks for that.
        answerWith("NEEDS_REVIEW")
        scenario!!.moveToState(Lifecycle.State.CREATED)
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, count(question))
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        waitFor(R.string.status_needs_review)
        assertEquals(2, count(question))
    }

    @Test fun openingTheMatchListAndHomeAsksAgain() {
        fun state(name: String) = until(name) { viewModel.state.value.matches.single().analysis?.state == name }
        answerWith("PROCESSING")
        launch(StoredState(matches = listOf(analysing)))
        firstQuestion()
        state("PROCESSING")
        // The server started again and put the job back into its queue.
        answerWith("QUEUED")
        compose.onNodeWithText(text(R.string.nav_matches)).performClick()
        state("QUEUED")
        answerWith("NEEDS_REVIEW")
        compose.onNodeWithText(text(R.string.nav_home)).performClick()
        waitFor(R.string.status_needs_review)
    }

    /** Another phone deleted the match, and the list that says so arrives while the person looks at it here. */
    @Test fun aMatchStaysWhileThePersonLooksAtItAndLeavesTheListAfterwards() {
        val answer = CountDownLatch(1).also { standIn.hold[question] = it }
        launch(StoredState(matches = listOf(analysing.copy(video = null))))
        firstQuestion()
        compose.onNodeWithText("Ev - Misafir").performClick()
        waitFor(R.string.status_title)
        answer.countDown()
        until("the list") { viewModel.state.value.matchList == MatchList.READ }
        assertEquals("M", viewModel.state.value.matches.single().localId)
        assertTrue("the screen stays", shown(text(R.string.status_title)))

        // The round ends with a question about this one match. The next round begins when a list opens after that.
        until("the end of the round") { count("GET /matches/server-1") == 1 }
        Thread.sleep(300)
        systemBack()
        waitFor(R.string.home_no_matches)
        assertTrue(viewModel.state.value.matches.isEmpty())
    }

    /** The server has no video of it any more, so there is no analysis to follow. */
    @Test fun nothingAsksForTheAnalysisOfAMatchThatIsGone() {
        launch(StoredState(matches = listOf(analysing.lost())))
        firstQuestion()
        until("the list") { viewModel.state.value.matchList == MatchList.READ }
        compose.onNodeWithText("Ev - Misafir").performClick()
        waitFor(R.string.match_gone_title)
        Thread.sleep(300)
        compose.waitForIdle()
        assertEquals(emptyList<String>(), standIn.requests.map { it.first }.filter { "/videos/" in it || "/matches/" in it })
    }

    /** The unfinished upload can lie on a match of another phone. The app sends the person to the list once the list has such matches. */
    @Test fun theRefusalOfASecondUploadNamesTheMatchListOnlyOnceTheAppHasReadIt() {
        val file = File(context.filesDir, "mac.mp4").apply { writeBytes(ByteArray(10)) }
        val notSent = MatchRecord("M", "Ev", "Misafir", 1L, LocalVideo(file.path, VideoSource.CAMERA, "mac.mp4", 10, "video/mp4", null, null, null, null))
        standIn.answers[question] = { standIn.refuse(405, "METHOD_NOT_ALLOWED") }
        standIn.answersLike[Regex("PUT /matches/[^/]+")] = { MockResponse().setHeader("Content-Type", "application/json").setBody("{}") }
        standIn.answersLike[Regex("POST /matches/[^/]+/uploads")] = {
            standIn.refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("reason", "UNFINISHED_UPLOAD").put("usedBytes", 5).put("limitBytes", 100))
        }
        launch(StoredState(matches = listOf(notSent)))
        until("the refused list") { viewModel.state.value.matchList == MatchList.FAILED }
        compose.onNodeWithText("Ev - Misafir").performClick()
        waitFor(R.string.action_resume)
        button(R.string.action_resume).performClick()
        waitFor(R.string.upload_one_unfinished)

        standIn.answers.remove(question)
        systemBack()
        until("the list") { viewModel.state.value.matchList == MatchList.READ }
        compose.onNodeWithText("Ev - Misafir").performClick()
        waitFor(R.string.upload_one_unfinished_listed)
        assertFalse(shown(text(R.string.upload_one_unfinished)))
    }

    // ----- A picked or a recorded video (A-RB-1, A-RB-2 and A-RB-5) -----

    private val draft = Draft(homeTeam = "Liste Ev", awayTeam = "Liste Misafir")

    /** From Home to 05 through the two steps of the form. The draft already names the teams. */
    private fun toSource() {
        compose.onNodeWithText(text(R.string.home_new_match_body)).performClick()
        repeat(2) {
            waitFor(R.string.action_continue)
            button(R.string.action_continue).performClick()
            compose.waitForIdle()
        }
        waitFor(R.string.source_title)
    }

    /** The user picks a video, and the phone starts to read it. The read waits for the latch this returns. */
    private fun pickSlowVideo(): CountDownLatch {
        Robolectric.buildContentProvider(SlowGallery::class.java).create(ProviderInfo().apply { authority = "slow.gallery"; grantUriPermissions = true })
        launch(StoredState(draft = draft))
        toSource()
        compose.onNodeWithText(text(R.string.source_gallery_title)).performClick()
        button(R.string.action_pick_video).performClick()
        compose.waitForIdle()
        val held = CountDownLatch(1).also { SlowGallery.held = it }
        scenario!!.onActivity {
            val picker = shadowOf(it).nextStartedActivityForResult.intent
            shadowOf(it).receiveResult(picker, Activity.RESULT_OK, Intent().setData(Uri.parse("content://slow.gallery/1")).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
        until("the read") { SlowGallery.asked == 1 && viewModel.state.value.readingVideo }
        return held
    }

    private fun CountDownLatch.readEnds() {
        countDown()
        until("the end of the read") { !viewModel.state.value.readingVideo }
        compose.waitForIdle()
    }

    @Test fun aRebuildWhileThePhoneReadsAPickedVideoStillOpensTheCheckScreen() {
        val held = pickSlowVideo()
        rebuild()
        held.readEnds()
        waitFor(R.string.check_title)
        assertEquals("mac.mp4", viewModel.state.value.draft.video?.fileName)
        systemBack()
        waitFor(R.string.source_title)
        assertFalse("the check screen opened once", shown(R.string.check_title))
    }

    @Test fun aVideoReadInTheBackgroundOpensTheCheckScreenOfTheRebuiltApp() {
        val held = pickSlowVideo()
        toBackground()
        held.countDown()
        untilStopped("the end of the read") { !viewModel.state.value.readingVideo }
        backRebuilt()
        waitFor(R.string.check_title)
    }

    /** The guard of 05: a user who left the screen before the read ended stays where they are, also after a rebuild. */
    @Test fun aVideoReadAfterTheUserLeftTheSourceScreenOpensNothing() {
        val held = pickSlowVideo()
        rebuild()
        systemBack()
        held.readEnds()
        assertNotNull("the draft keeps the video", viewModel.state.value.draft.video)
        assertFalse("no screen opened by itself", shown(R.string.check_title))
        assertFalse("the source screen stays closed", shown(R.string.source_title))
        // Back on 05 the video is on offer, and the end of the old read opens nothing any more.
        button(R.string.action_continue).performClick()
        waitFor(R.string.source_title)
        assertTrue("the source screen offers the video", shown(R.string.source_existing_action))
        assertFalse("no screen opened by itself", shown(R.string.check_title))
    }

    /** The same guard with the guide on top: the way back from the guide ends on the source screen. */
    @Test fun aVideoReadUnderTheGuideOpensNothingOnTheWayBack() {
        val held = pickSlowVideo()
        compose.onNodeWithText(text(R.string.source_guide_link)).performScrollTo().performClick()
        compose.waitForIdle()
        held.readEnds()
        assertFalse("nothing opens over the guide", shown(R.string.check_title))
        systemBack()
        waitFor(R.string.source_title)
        assertFalse("nothing opens on the way back", shown(R.string.check_title))
        assertTrue("the source screen offers the video", shown(R.string.source_existing_action))
    }

    /** The camera takes its time to start until [cameraStarts] opens: the screen has not said yet that this machine has none. */
    private var cameraStarts = CountDownLatch(1)

    private fun slowCamera() {
        cameraStarts = CountDownLatch(1)
        camera.slow(cameraStarts)
    }

    /** The start of the camera ends in a moment. Leaving 06 waits for it. */
    private fun cameraMayStart() = cameraStarts.let { starts -> Thread { Thread.sleep(300); starts.countDown() }.start() }

    /**
     * 06 with a recording that runs. No camera is there, so the recorder never gets a picture: the test writes the [bytes] of
     * the file itself.
     */
    private fun record(bytes: Int): File {
        toSource()
        button(R.string.action_record).performClick()
        until("the camera screen") { described(R.string.record_start) }
        compose.onNodeWithContentDescription(text(R.string.record_start)).performClick()
        compose.waitForIdle()
        cameraMayStart()
        assertTrue("the recording runs", described(R.string.record_stop))
        return File(viewModel.state.value.draft.pendingCapturePath!!).apply { writeBytes(ByteArray(bytes)) }
    }

    @Test fun aRebuildDuringARecordingLeadsToTheCheckScreen() {
        slowCamera()
        launch(StoredState(draft = draft))
        val file = record(bytes = 4096)
        rebuild()
        waitFor(R.string.check_title)
        assertEquals("the recording went into the draft", file.path, viewModel.state.value.draft.video?.location)
        assertTrue("nobody ended this recording, and the screen says so", shown(R.string.check_early_unknown))
        systemBack()
        waitFor(R.string.source_title)
        assertFalse("the recorder closed", described(R.string.record_start) || described(R.string.record_stop))
    }

    private fun askedOrientation(): Int {
        var asked = 0
        scenario!!.onActivity { asked = it.requestedOrientation }
        return asked
    }

    /** A recording the person ends with [end] opens the check screen and carries no mark. */
    private fun thePersonEndsARecording(end: () -> Unit) {
        slowCamera()
        launch(StoredState(draft = draft))
        val before = askedOrientation()
        val file = record(bytes = 4096)
        assertEquals("the camera lies on its side", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, askedOrientation())
        end()
        waitFor(R.string.check_title)
        until("the display as it was before the camera") { askedOrientation() == before }
        assertEquals(file.path, viewModel.state.value.draft.video?.location)
        assertFalse("the person ended it", shown(R.string.check_early_note))
    }

    @Test fun aRecordingThePersonEndsWithTheButtonIsWhole() =
        thePersonEndsARecording { compose.onNodeWithContentDescription(text(R.string.record_stop)).performClick() }

    @Test fun aRecordingThePersonEndsInTheExitQuestionIsWhole() = thePersonEndsARecording {
        systemBack()
        button(R.string.record_exit_confirm, inDialog = true).performClick()
    }

    /** The question is still open when the recorder stops by itself. Nobody has answered it. */
    @Test fun aRecordingThatStopsUnderTheExitQuestionEndedEarly() {
        slowCamera()
        launch(StoredState(draft = draft))
        record(bytes = 4096)
        systemBack()
        assertTrue(shown(R.string.record_exit_title))
        rebuild()
        waitFor(R.string.check_title)
        assertTrue(shown(R.string.check_early_unknown))
    }

    @Test fun aRebuildDuringARecordingThatHoldsNothingSaysSoOnTheSourceScreen() {
        slowCamera()
        launch(StoredState(draft = draft))
        record(bytes = 0)
        rebuild()
        waitFor(R.string.source_camera_cancelled)
        assertFalse("the recorder closed", described(R.string.record_start) || described(R.string.record_stop))
    }

    private fun night(on: Boolean, now: Configuration) = Configuration(now).apply {
        uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or if (on) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    }

    /** A Bluetooth keyboard, or a camera remote that Android counts as one, comes or goes. */
    private fun keyboard(on: Boolean, now: Configuration) = Configuration(now).apply {
        keyboard = if (on) Configuration.KEYBOARD_QWERTY else Configuration.KEYBOARD_NOKEYS
        hardKeyboardHidden = if (on) Configuration.HARDKEYBOARDHIDDEN_NO else Configuration.HARDKEYBOARDHIDDEN_YES
        navigation = if (on) Configuration.NAVIGATION_DPAD else Configuration.NAVIGATION_NONAV
    }

    /**
     * The app's own activity and its manifest entry (A-RB-2): while a match is filmed the phone turns dark by its schedule, or
     * a Bluetooth keyboard connects or goes to sleep.
     */
    @Test fun aChangeNobodyMadeOnThePhoneLeavesARecordingRunning() {
        slowCamera()
        standIn.add(TestAccounts.SESSION.username, TestAccounts.SESSION.displayName, "bir iki uc dort", token = TestAccounts.SESSION.token, id = TestAccounts.SESSION.userId)
        TestAccounts.seed(context, StoredState(draft = draft))
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val activity = controller.get()
            viewModel = ViewModelProvider(activity)[AppViewModel::class.java]
            viewModel.baseUrlOverride = standIn.baseUrl
            compose.waitForIdle()
            val file = record(bytes = 4096)
            fun darkBarIcons() = WindowCompat.getInsetsController(activity.window, activity.window.decorView).run { isAppearanceLightStatusBars to isAppearanceLightNavigationBars }
            assertEquals("dark icons over the light theme", true to true, darkBarIcons())
            controller.configurationChange(night(true, activity.resources.configuration))
            assertSame("Android keeps the activity", activity, controller.get())
            compose.waitForIdle()
            assertTrue("the recording runs", described(R.string.record_stop))
            assertEquals("the recorder still writes its file", file.path, viewModel.state.value.draft.pendingCapturePath)
            assertEquals("light icons over the dark theme", false to false, darkBarIcons())
            controller.configurationChange(night(false, activity.resources.configuration))
            compose.waitForIdle()
            assertEquals("dark icons over the light theme again", true to true, darkBarIcons())
            listOf(true, false).forEach { on ->
                controller.configurationChange(keyboard(on, activity.resources.configuration))
                assertSame("Android keeps the activity, keyboard $on", activity, controller.get())
                compose.waitForIdle()
                assertTrue("the recording runs, keyboard $on", described(R.string.record_stop))
            }
        } finally {
            controller.pause().stop().destroy()
            // The end of the activity posts work to Compose's dispatcher, which every test of this process shares. Work that is
            // still waiting when the test ends is lost, and the screens of later tests would never compose a change again.
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A file in the account's recordings that the stored draft still waits for: the system ended the app before 06 could hand it over. */
    private fun leftRecording() = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-1.mp4").apply { writeBytes(ByteArray(4096)) }

    /** The phone finds a length in the file, so a player can read it. */
    private fun File.playable() = ShadowMediaMetadataRetriever.addMetadata(DataSource.toDataSource(path), MediaMetadataRetriever.METADATA_KEY_DURATION, "2400000")

    @Test fun aRecordingTheEndedAppLeftBehindIsOnOfferOnTheSourceScreen() {
        val file = leftRecording().apply { playable() }
        launch(StoredState(draft = draft.copy(pendingCapturePath = file.path)))
        until("the read") { viewModel.state.value.draft.pendingCapturePath == null }
        assertEquals(file.path, viewModel.state.value.draft.video?.location)
        assertFalse("nothing opens by itself", shown(R.string.check_title))
        toSource()
        assertTrue("the source screen offers the recording", shown(R.string.source_existing_action))
        assertFalse("nothing opens by itself", shown(R.string.check_title))
    }

    /**
     * The draft already holds a video from the gallery while the phone reads the recording left behind. The recording takes the
     * video's place when the read ends, so the source screen lets nobody go on with the video before that.
     */
    @Test fun theVideoOnOfferWaitsUntilThePhoneHasReadTheLeftRecording() {
        val file = leftRecording().apply { playable() }
        val chosen = LocalVideo("content://gallery/1", VideoSource.GALLERY, "secilen.mp4", 10, "video/mp4", null, null, null, null)
        val reads = holdReads()
        try {
            launch(StoredState(draft = draft.copy(video = chosen, pendingCapturePath = file.path)))
            toSource()
            assertTrue("the phone still reads", viewModel.state.value.readingVideo)
            button(R.string.source_existing_action).assertIsNotEnabled().performClick()
            compose.waitForIdle()
            assertFalse("the check screen does not open on a video that is about to change", shown(R.string.check_title))
            reads.readEnds()
            assertEquals(file.path, viewModel.state.value.draft.video?.location)
            button(R.string.source_existing_action).assertIsEnabled().performClick()
            waitFor(R.string.check_title)
            assertEquals("the check screen shows what the source screen offered", file.path, viewModel.state.value.draft.video?.location)
        } finally {
            reads.countDown()
        }
    }

    /** A recorder that was cut off may leave a file no player can read. The app does not offer it, and Profil still lists it. */
    @Test fun aLeftRecordingThePhoneCanNotReadIsNotOffered() {
        val file = leftRecording()
        val chosen = LocalVideo("content://gallery/1", VideoSource.GALLERY, "secilen.mp4", 10, "video/mp4", null, null, null, null)
        launch(StoredState(draft = draft.copy(video = chosen, pendingCapturePath = file.path)))
        until("the read") { viewModel.state.value.draft.pendingCapturePath == null }
        assertEquals("the video the user chose stays", chosen, viewModel.state.value.draft.video)
        assertNull("the user chose no unreadable video", viewModel.state.value.sourceProblem)
        assertEquals("Profil lists the file", listOf(file.path), viewModel.state.value.recordings.map { it.path })
    }

    private fun tab(id: Int) {
        compose.onNode(hasText(text(id)) and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    /** A recording no match uses: from Profil into a setup, and back to a free recording when Home deletes the setup. */
    @Test fun aRecordingInProfilStartsAMatchAndHomeDeletesTheSetupWithoutIt() {
        val file = leftRecording().apply { playable() }
        launch(StoredState())
        tab(R.string.nav_profile)
        waitFor(R.string.action_use_recording)
        button(R.string.action_use_recording).performScrollTo().performClick()
        waitFor(R.string.action_continue)
        until("the read") { viewModel.state.value.draft.video?.location == file.path }
        assertFalse("the match still needs its teams, so nothing jumps ahead", shown(R.string.check_title))

        // Left at its first step, the setup keeps the recording, and Profil says who holds it.
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.waitForIdle()
        assertTrue(shown(R.string.recording_in_setup))
        tab(R.string.nav_home)
        button(R.string.action_discard_draft).performScrollTo().performClick()
        button(R.string.action_delete, inDialog = true).performClick()
        until("the end of the setup") { !shown(R.string.home_draft_title) }
        assertTrue(file.exists())
        tab(R.string.nav_profile)
        waitFor(R.string.action_use_recording)
        assertFalse(shown(R.string.recording_in_setup))
    }

    @Test fun theSystemsSaveDialogNamesThePlaceOfTheCopyAndADismissedOneCopiesNothing() {
        val file = leftRecording().apply { playable() }
        val storage = StandInStorage.open(File(context.cacheDir, "Download"))
        launch(StoredState())
        tab(R.string.nav_profile)
        /** What the app asked the system for, answered with [place]. */
        fun ask(place: Uri?) {
            waitFor(R.string.action_save_copy)
            button(R.string.action_save_copy).performScrollTo().performClick()
            scenario!!.onActivity { activity ->
                val asked = shadowOf(activity).nextStartedActivityForResult.intent
                assertEquals(Intent.ACTION_CREATE_DOCUMENT, asked.action)
                assertEquals("video/mp4", asked.type)
                assertEquals(file.name, asked.getStringExtra(Intent.EXTRA_TITLE))
                shadowOf(activity).receiveResult(asked, if (place == null) Activity.RESULT_CANCELED else Activity.RESULT_OK, place?.let { Intent().setData(it) })
            }
            compose.waitForIdle()
        }
        ask(null)
        assertNull(viewModel.state.value.recordingCopy)
        ask(storage.named("mac.mp4"))
        waitFor(R.string.copy_done)
        assertTrue(file.readBytes().contentEquals(File(storage.folder, "mac.mp4").readBytes()))
        // The outcome waits for a person who looked at another screen meanwhile.
        tab(R.string.nav_home)
        tab(R.string.nav_profile)
        assertTrue(shown(R.string.copy_done))
    }

    /** The save dialog is another app. The system can take this one's screen down behind it, and the answer reaches the new one. */
    @Test fun aSaveDialogThatOutlivesTheScreenStillGetsItsCopy() {
        val file = leftRecording().apply { playable() }
        val storage = StandInStorage.open(File(context.cacheDir, "Download-rebuilt"))
        launch(StoredState())
        tab(R.string.nav_profile)
        waitFor(R.string.action_save_copy)
        button(R.string.action_save_copy).performScrollTo().performClick()
        var request = 0
        scenario!!.onActivity { request = shadowOf(it).nextStartedActivityForResult.requestCode }
        rebuild()
        scenario!!.onActivity { it.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(storage.named("mac.mp4"))) }
        waitFor(R.string.copy_done)
        assertTrue(file.readBytes().contentEquals(File(storage.folder, "mac.mp4").readBytes()))
    }

    /** The app's reads wait until the latch opens: all workers they run on are busy. */
    @OptIn(DelicateCoroutinesApi::class)
    private fun holdReads() = CountDownLatch(1).also { latch -> repeat(64) { GlobalScope.launch(Dispatchers.IO) { latch.await(15, TimeUnit.SECONDS) } } }

    /**
     * The system ends the app while 06 records, and the next start comes back on 06. The user records again at once, and only
     * then has the phone read the old file.
     */
    @Test fun aNewRecordingKeepsItsPlaceWhenThePhoneReadsTheOldOneLate() {
        slowCamera()
        launch(StoredState(draft = draft))
        val old = record(bytes = 4096).apply { playable() }
        val disk = TestAccounts.space(context).store.load()
        val saved = Bundle()
        scenario!!.onActivity { InstrumentationRegistry.getInstrumentation().callActivityOnSaveInstanceState(it, saved) }
        scenario!!.close()
        scenario = null
        shadowOf(Looper.getMainLooper()).idle()
        // The system ends an app without a word: the phone holds what it held during the recording.
        old.writeBytes(ByteArray(4096))
        TestAccounts.space(context).store.save(disk)
        assertEquals("the stored draft waits for the old file", old.path, disk.draft.pendingCapturePath)

        slowCamera()
        val reads = holdReads()
        val controller = Robolectric.buildActivity(EditorActivity::class.java).setup(saved)
        try {
            viewModel = ViewModelProvider(controller.get())[AppViewModel::class.java]
            viewModel.baseUrlOverride = standIn.baseUrl
            until("the camera screen") { described(R.string.record_start) }
            assertTrue("the phone reads the old file", viewModel.state.value.readingVideo)
            compose.onNodeWithContentDescription(text(R.string.record_start)).performClick()
            compose.waitForIdle()
            assertTrue("the new recording runs", described(R.string.record_stop))
            val new = File(viewModel.state.value.draft.pendingCapturePath!!).apply { writeBytes(ByteArray(8192)) }
            assertNotEquals(old, new)

            reads.readEnds()
            assertEquals("the draft waits for the new recording", new.path, viewModel.state.value.draft.pendingCapturePath)
            assertNull("the old one does not take its place", viewModel.state.value.draft.video)
            compose.onNodeWithContentDescription(text(R.string.record_stop)).performClick()
            cameraMayStart()
            waitFor(R.string.check_title)
            assertEquals("the new recording went into the draft", new.path, viewModel.state.value.draft.video?.location)
            assertEquals("Profil lists both", setOf(old.path, new.path), viewModel.state.value.recordings.map { it.path }.toSet())
        } finally {
            reads.countDown()
            cameraStarts.countDown()
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle() // see aChangeNobodyMadeOnThePhoneLeavesARecordingRunning
        }
    }

    // ----- A correction of the rally list (A-RB-3 and A-RB-4) -----

    private val server = RallyServer(standIn)

    private fun openList() {
        launch(
            StoredState(
                matches = listOf(
                    MatchRecord(
                        "m1", "Liste Ev", "Liste Misafir", 1L, LocalVideo("/none/m1.mp4", VideoSource.CAMERA, "m1.mp4", 10, "video/mp4", null, null, null, null),
                        session = UploadSession("sha", "server-1", "upload-1", 10),
                        check = VideoCheck("video-1", VideoCheck.READY, null, null, null, null, null, null, emptyList()),
                        analysis = AnalysisSummary("j1", AnalysisSummary.NEEDS_REVIEW, mock = false, reviewOpen = 1, reviewTotal = 3),
                    )
                )
            )
        )
        compose.onAllNodesWithText("Liste Ev - Liste Misafir", substring = true).onFirst().performClick()
        waitFor(R.string.rallies_title)
        compose.onNodeWithText(text(R.string.rallies_title)).performScrollTo().performClick()
        waitFor(text(R.string.rallies_count, 3))
    }

    private fun listShown() = shown(text(R.string.rallies_count, viewModel.analysis.value.rallies?.rallies?.size ?: 0))

    private fun videoAt(ms: Long) {
        scenario!!.onActivity { EditorActivity.control.positionMs = ms }
        compose.waitForIdle()
    }

    /** The range editor on the third rally, from 48 to 56 seconds, or on what a correction made of it. */
    private fun openEditor(row: String = "00:48 · 8 sn") {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(row))
        compose.onNodeWithText(row).performClick()
        waitFor(R.string.action_end_here)
    }

    private fun move() {
        videoAt(52_000)
        button(R.string.action_end_here).performClick()
    }

    private fun split() {
        videoAt(52_000)
        button(R.string.action_split_here).performClick()
    }

    private fun merge() {
        button(R.string.action_merge_previous).performScrollTo().performClick()
        button(R.string.merge_confirm, inDialog = true).performClick()
    }

    /** The editor on the pause before the third rally, with the start of a missing rally marked. */
    private fun openPause(startMs: Long = 28_000) {
        val pause = text(R.string.rallies_gap, formatDuration(24_000))
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(pause))
        compose.onNodeWithText(pause).performClick()
        waitFor(R.string.action_rally_started)
        videoAt(startMs)
        button(R.string.action_rally_started).performClick()
        videoAt(40_000)
    }

    private fun add() = button(R.string.action_rally_ended).performClick()

    /** Screen 13 with another rule chosen. */
    private fun openRules() {
        compose.onNodeWithText(text(R.string.rule_card_change)).performScrollTo().performClick()
        waitFor(R.string.rule_sets_question)
        compose.onNodeWithText(text(R.string.rule_sets_option, 2)).performScrollTo().performClick()
        compose.onAllNodesWithText(text(R.string.rule_points_option, 21)).onFirst().performScrollTo().performClick()
    }

    private fun saveRule() = button(R.string.action_save_rule).performClick()

    private fun confirmList() {
        button(R.string.action_check_score).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.score_check_yes)).performClick()
    }

    /** The user taps, and Android rebuilds the activity before the server answers, or once it answered in the background. */
    private fun answered(route: String, inBackground: Boolean = false, tap: () -> Unit) {
        val held = CountDownLatch(1)
        standIn.hold[route] = held
        val sent = count(route)
        tap()
        until("the call") { count(route) == sent + 1 && viewModel.analysis.value.correcting }
        if (inBackground) toBackground() else rebuild()
        held.countDown()
        if (inBackground) {
            untilStopped("the answer") { !viewModel.analysis.value.correcting }
            backRebuilt()
        } else {
            until("the answer") { !viewModel.analysis.value.correcting }
        }
        compose.waitForIdle()
    }

    /** The correction closed the one screen that sent it: the rally list is on the screen, and one step back leads to the report. */
    private fun assertOnlyTheEditorClosed(what: String) {
        until("the rally list after $what") { listShown() }
        assertFalse("$what closed the screen that sent it", listOf(R.string.editor_title_rally, R.string.editor_title_gap, R.string.rule_title).any(::shown))
        systemBack()
        waitFor(R.string.report_title)
    }

    @Test fun aRebuildDuringAMoveStillClosesTheEditor() {
        openList(); openEditor()
        answered("POST /rallies/r3/move") { move() }
        assertOnlyTheEditorClosed("a move")
    }

    @Test fun aRebuildDuringASplitStillClosesTheEditor() {
        openList(); openEditor()
        answered("POST /rallies/r3/split") { split() }
        assertOnlyTheEditorClosed("a split")
    }

    /** A merge that seems to have done nothing invites a second tap, which would merge one more rally. */
    @Test fun aRebuildDuringAMergeStillClosesTheEditor() {
        openList(); openEditor()
        answered("POST /rallies/r3/merge-previous") { merge() }
        assertOnlyTheEditorClosed("a merge")
        assertEquals("one merge", 1, count("POST /rallies/r3/merge-previous"))
    }

    @Test fun aRebuildDuringAnAddedRallyStillClosesTheEditor() {
        openList(); openPause()
        answered("POST /analyses/j1/rallies") { add() }
        assertOnlyTheEditorClosed("an added rally")
    }

    /** The added rally takes the place of the pause: the editor closes for the mark and for the pause that is gone, and the list below stays. */
    @Test fun aRallyAddedFromTheStartOfThePauseClosesTheEditorOnce() {
        standIn.answers["POST /analyses/j1/rallies"] = { server.add(24_000, 40_000) }
        openList(); openPause(startMs = 24_000)
        answered("POST /analyses/j1/rallies") { add() }
        assertOnlyTheEditorClosed("a rally added from the start of the pause")
    }

    @Test fun aRebuildDuringANewRuleStillClosesTheRuleScreen() {
        openList(); openRules()
        answered("PUT /matches/server-1/rules") { saveRule() }
        assertOnlyTheEditorClosed("a new rule")
    }

    @Test fun aCorrectionAppliedInTheBackgroundClosesTheRebuiltEditor() {
        openList(); openEditor()
        answered("POST /rallies/r3/merge-previous", inBackground = true) { merge() }
        assertOnlyTheEditorClosed("a merge in the background")
    }

    @Test fun aRuleSavedInTheBackgroundClosesTheRebuiltRuleScreen() {
        openList(); openRules()
        answered("PUT /matches/server-1/rules", inBackground = true) { saveRule() }
        assertOnlyTheEditorClosed("a new rule in the background")
    }

    /** The mark of an applied correction closes the screen that sent it and no later one. */
    @Test fun anEditorOpenedAfterACorrectionStaysOpen() {
        openList(); openEditor()
        answered("POST /rallies/r3/move") { move() }
        until("the rally list") { listShown() }
        openEditor("00:48 · 4 sn")
        rebuild()
        assertTrue("the editor opened again stays", shown(R.string.action_end_here))
    }

    private fun refuse(route: String, code: String, details: JSONObject = JSONObject()) {
        standIn.answers[route] = { server.refused(code, details) }
    }
    private val overlap get() = text(R.string.correction_overlap, 2)

    @Test fun aRefusedMoveKeepsItsReasonThroughARebuild() {
        refuse("POST /rallies/r3/move", "RALLY_OVERLAP", JSONObject().put("rallyId", "r2"))
        openList(); openEditor()
        answered("POST /rallies/r3/move") { move() }
        assertTrue("the editor says why", shown(overlap))
        // The reason also stays when it was on the screen already.
        rebuild()
        assertTrue("the editor still says why", shown(overlap))
        assertTrue("the editor is still open", shown(R.string.action_end_here))
        // It belongs to the editor: the list below starts without it.
        systemBack()
        until("the rally list") { listShown() }
        assertFalse("the list does not repeat the editor's refusal", shown(overlap))
    }

    @Test fun aMoveRefusedInTheBackgroundSaysWhyInTheRebuiltEditor() {
        refuse("POST /rallies/r3/move", "RALLY_OVERLAP", JSONObject().put("rallyId", "r2"))
        openList(); openEditor()
        answered("POST /rallies/r3/move", inBackground = true) { move() }
        assertTrue("the editor says why", shown(overlap))
    }

    @Test fun aRuleRefusedInTheBackgroundSaysSoOnTheRebuiltRuleScreen() {
        refuse("PUT /matches/server-1/rules", "VALIDATION_ERROR")
        openList(); openRules()
        answered("PUT /matches/server-1/rules", inBackground = true) { saveRule() }
        assertTrue("the rule screen says so", shown(R.string.rule_refused))
    }

    @Test fun aConfirmationRefusedInTheBackgroundSaysWhyOnTheRebuiltList() {
        refuse("POST /analyses/j1/rally-list/confirm", "LIST_NOT_READY")
        openList()
        answered("POST /analyses/j1/rally-list/confirm", inBackground = true) { confirmList() }
        assertTrue("the list says why", shown(R.string.correction_not_ready))
        compose.onNodeWithText(text(R.string.correction_not_ready)).assertIsDisplayed()
    }

    /** The marking screen was opened for a pause of the list, and the person has marked on from there. The rebuilt one stands where they are. */
    @OptIn(DelicateCoroutinesApi::class)
    @Test fun theRebuiltMarkingScreenStandsWhereThePersonStoppedAndNotAtThePauseItWasOpenedFor() = MarkServer().use { server ->
        server.put(10_000, 20_000, winner = "HOME")
        server.failure = null
        launch(
            StoredState(
                matches = listOf(
                    MatchRecord(
                        "m1", "Liste Ev", "Liste Misafir", 1L, LocalVideo("/none/m1.mp4", VideoSource.CAMERA, "m1.mp4", 10, "video/mp4", null, null, null, null),
                        session = UploadSession("sha", "server-1", "upload-1", 10),
                        check = VideoCheck("video-1", VideoCheck.READY, null, null, null, null, 600_000, null, emptyList()),
                        analysis = AnalysisSummary("j1", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 1),
                    )
                )
            )
        )
        viewModel.baseUrlOverride = server.url
        compose.onNodeWithText(text(R.string.nav_matches)).performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("Liste Ev - Liste Misafir", substring = true).onFirst().performClick()
        waitFor(R.string.rallies_title)
        compose.onNodeWithText(text(R.string.rallies_title)).performScrollTo().performClick()
        val pause = text(R.string.rallies_gap, formatDuration(580_000))
        waitFor(pause)
        compose.onNodeWithText(pause).performClick()
        waitFor(R.string.mark_open_gap)
        button(R.string.mark_open_gap).performScrollTo().performClick()
        waitFor(R.string.mark_no_copy)
        assertEquals("the pause", 20_000L, EditorActivity.control.positionMs)
        compose.runOnIdle { EditorActivity.control.play(); EditorActivity.control.positionMs = 95_000 }
        compose.waitForIdle()
        compose.runOnIdle { EditorActivity.control.pause() }
        compose.waitForIdle()

        // Unconfined, so that the test reads every state on its way and not only the last one.
        val places = mutableSetOf<Long>()
        val reading = GlobalScope.launch(Dispatchers.Unconfined) { viewModel.state.collect { places += it.matches.single().marking!!.atMs } }
        rebuild()
        waitFor(R.string.mark_title)
        until("the player") { described(R.string.editor_play) }
        reading.cancel()
        assertEquals("the place never leaves the phone, not even for the moment the player needs", setOf(95_000L), places)
        assertEquals(95_000L, EditorActivity.control.positionMs)
    }
}

/** A server with one analysed match of three rallies. It applies the corrections the tests above send, at the times they send. */
private class RallyServer(standIn: AccountStandIn) {
    private class Rally(val id: String, var startMs: Long, var endMs: Long, val winner: String?, val user: Boolean = false)

    private val list = mutableListOf(Rally("r1", 2_000, 9_000, "HOME"), Rally("r2", 15_000, 24_000, "AWAY"), Rally("r3", 48_000, 56_000, "HOME"))
    private var version = 7
    private var rules = MatchRules.FIVB

    private fun ok(json: JSONObject) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json.toString())
    fun refused(code: String, details: JSONObject): MockResponse = MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put("error", JSONObject().put("code", code).put("message", code).put("details", details)).toString())

    fun add(startMs: Long, endMs: Long): MockResponse {
        list.add(2, Rally("r9", startMs, endMs, null, user = true))
        return corrected("r9")
    }

    private fun job() = JSONObject().put("id", "j1").put("videoId", "video-1").put("state", "NEEDS_REVIEW")
        .put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
        .put("counts", JSONObject().put("rallies", list.size).put("reviewOpen", list.count { it.winner == null }).put("reviewTotal", list.size))
        .put("rallyListVersion", version).put("listConfirmed", false)

    private fun rulesJson() = JSONObject().put("setsToWin", rules.setsToWin).put("setTarget", rules.setTarget)
        .put("decidingSetTarget", rules.decidingSetTarget).put("winBy", 2).put("decidingSetNumber", rules.decidingSetNumber)

    private fun rally(index: Int) = list[index].let {
        JSONObject().put("id", it.id).put("sequence", index + 1).put("startMs", it.startMs).put("endMs", it.endMs)
            .put("origin", if (it.user) "USER" else "ANALYZER").put("status", if (it.winner != null) "VERIFIED" else "PROPOSED")
            .put("proposedWinner", "UNKNOWN").put("winner", it.winner ?: JSONObject.NULL).put("scoreAfter", JSONObject.NULL)
    }

    private val part = JSONArray(listOf(partJson(listOf(SetScore(1, 2, 1, false)))))

    private fun rallies() = JSONObject().put("rallies", JSONArray(list.indices.map(::rally))).put("rallyListVersion", version).put("listConfirmed", false)
        .put("videoDurationMs", 60_000).put("rules", rulesJson()).put("matches", part)

    private fun cards() = JSONObject().put("cards", JSONArray(list.mapIndexed { index, it ->
        JSONObject().put("id", "c-${it.id}").put("rallyId", it.id).put("rallySequence", index + 1).put("questionType", "RALLY_WINNER").put("scope", "SCORE")
            .put("clipStartMs", it.startMs).put("clipEndMs", it.endMs).put("options", JSONArray(listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE")))
            .put("status", if (it.winner == null) "OPEN" else "ANSWERED").put("answer", it.winner ?: JSONObject.NULL).put("version", version)
    })).put("position", JSONObject().put("answered", list.count { it.winner != null }).put("total", list.size))

    private fun report(): JSONObject {
        val nothing = JSONObject().put("value", JSONObject.NULL).put("status", "UNKNOWN")
        fun team(points: Int) = JSONObject().put("points", JSONObject().put("value", points).put("status", "PARTIAL")).put("attackPoints", nothing)
            .put("blockPoints", nothing).put("aces", nothing).put("opponentErrors", nothing)
        return JSONObject().put("jobId", "j1").put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
            .put("verificationStatus", "PARTIALLY_VERIFIED").put("ralliesMayBeMissing", true).put("rules", rulesJson())
            .put("rallyList", JSONObject().put("confirmed", false).put("confirmedAt", JSONObject.NULL).put("corrections", 0))
            .put("rallies", JSONObject().put("proposed", 3).put("total", list.size).put("userCreated", 0).put("verified", 3).put("rejected", 0).put("unresolved", 0).put("open", 0))
            .put("score", JSONObject().put("status", "PARTIAL").put("stoppedAtRally", JSONObject.NULL).put("unplacedRallies", 0).put("matches", part))
            .put("teams", JSONObject().put("home", team(2)).put("away", team(1))).put("players", JSONArray())
            .put("unattributed", JSONObject().put("home", 2).put("away", 1))
            .put("coverage", JSONArray(listOf(JSONObject().put("metricId", "RALLY_WINNER").put("eligibleN", 3).put("observedN", 3).put("verifiedN", 3).put("status", "PARTIAL"))))
    }

    private fun corrected(vararg affected: String, removed: List<String> = emptyList()): MockResponse {
        version++
        return ok(
            JSONObject().put("correctionId", "k$version").put("affected", JSONArray(list.indices.filter { list[it].id in affected }.map(::rally)))
                .put("removed", JSONArray(removed)).put("job", job()).put("reportRevision", version)
        )
    }

    init {
        standIn.answers += mapOf<String, () -> MockResponse>(
            "GET /matches/server-1/report" to { ok(report()) },
            "GET /videos/video-1/analyses/latest" to { ok(job()) },
            "GET /analyses/j1/rallies" to { ok(rallies()) },
            "GET /analyses/j1/review-cards" to { ok(cards()) },
            "POST /rallies/r3/move" to { list[2].endMs = 52_000; corrected("r3") },
            "POST /rallies/r3/split" to { list.add(2, Rally("r9", 48_000, 52_000, null)); list[3].startMs = 52_000; corrected("r9", "r3") },
            "POST /rallies/r3/merge-previous" to {
                val at = list.indexOfFirst { it.id == "r3" }
                val gone = list.removeAt(at - 1)
                list[at - 1].startMs = gone.startMs
                corrected("r3", removed = listOf(gone.id))
            },
            "POST /analyses/j1/rallies" to { add(28_000, 40_000) },
            "PUT /matches/server-1/rules" to { rules = MatchRules(2, 21, 15); version++; ok(JSONObject().put("id", "server-1")) },
        )
    }
}
