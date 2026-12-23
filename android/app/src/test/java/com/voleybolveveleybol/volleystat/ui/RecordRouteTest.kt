package com.voleybolveveleybol.volleystat.ui

import android.Manifest
import android.app.Application
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Range
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.video.ends
import androidx.camera.video.pauses
import androidx.camera.video.reports
import androidx.camera.video.sizeLimit
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.view.children
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.MAX_RECORDING_BYTES
import com.voleybolveveleybol.volleystat.ui.screens.RecordRoute
import com.voleybolveveleybol.volleystat.ui.screens.WideWhileOpen
import com.voleybolveveleybol.volleystat.ui.screens.matchVideo
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.SensorEventBuilder
import org.robolectric.shadows.ShadowDisplay
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowStatFs
import java.io.File

/** The camera screen with a camera CameraX can open. The camera delivers no picture, so a recording runs and never gets a byte. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], shadows = [NamedProfiles::class], qualifiers = "w411dp-h891dp-xxhdpi")
class RecordRouteTest {
    @get:Rule(order = 0) val folder = TemporaryFolder()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val camera = StandInCamera(context)
    private val accelerometer = ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER)
    private var open by mutableStateOf(true)
    private lateinit var video: VideoCapture<Recorder>

    @After fun stop() {
        open = false
        compose.waitForIdle()
        camera.close()
    }

    private fun text(id: Int) = context.getString(id)
    private fun shown(id: Int) = compose.onAllNodesWithText(text(id), substring = true).fetchSemanticsNodes().isNotEmpty()

    private val told = mutableListOf<EarlyEnd?>()
    private val filming = mutableListOf<Boolean>()

    @Composable private fun Route() = VolleyStatTheme {
        if (open) RecordRoute(prepareFile = { File(folder.root, "kayit.mp4") }, onRecorded = { told += it }, onUseGallery = {}, onBack = {}, onFilming = { filming += it }, videoCapture = video)
    }

    private fun show(zoom: Range<Float>? = null, front: Boolean = false, setContent: (@Composable () -> Unit) -> Unit = compose::setContent) {
        provider = camera.open(zoom = zoom, front = front)
        shadowOf(context.getSystemService(SensorManager::class.java)).addSensor(accelerometer)
        video = matchVideo()
        setContent { Route() }
        compose.waitForIdle()
        cameraInfo = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
    }

    private fun tap(description: Int) {
        compose.onNodeWithContentDescription(text(description)).performClick()
        compose.waitForIdle()
    }

    /** The recorder said [words], and the screen heard them. */
    private fun recorder(words: VideoCapture<Recorder>.() -> Unit) {
        video.words()
        camera.idle()
        compose.waitForIdle()
    }

    private lateinit var provider: ProcessCameraProvider
    private lateinit var cameraInfo: CameraInfo
    private fun ratio() = cameraInfo.zoomState.value!!.zoomRatio

    /** CameraX opens and closes the camera on its own threads. */
    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for $what" }
            camera.idle()
            compose.waitForIdle()
        }
    }

    /** The pull of the earth on the axes of the phone: [x] to its right, [y] to its upper edge. */
    private fun hold(x: Float, y: Float) {
        shadowOf(compose.activity.getSystemService(SensorManager::class.java))
            .sendSensorEventToListeners(SensorEventBuilder.newBuilder().setSensor(accelerometer).setValues(floatArrayOf(x, y, 0f)).build())
        compose.waitForIdle()
    }
    private fun upright() = hold(0f, 9.8f)
    private fun onItsLeftSide() = hold(9.8f, 0f)
    private fun onItsRightSide() = hold(-9.8f, 0f)

    @Test fun theDisplayLiesOnItsSideWhileTheCameraIsOpen() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
        show()
        assertEquals("also with automatic rotation off", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, compose.activity.requestedOrientation)
        open = false
        compose.waitForIdle()
        assertEquals("the old request is back", ActivityInfo.SCREEN_ORIENTATION_USER, compose.activity.requestedOrientation)
    }

    /** Android builds the activity again for a new text size, and the new one starts with the request this screen made. */
    @Test fun aRebuiltActivityStillGetsTheOldRequestBack() {
        val rebuilt = Robolectric.buildActivity(ComponentActivity::class.java).create().get()
        rebuilt.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        var activity = compose.activity.apply { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER }
        val state = StateRestorationTester(compose)
        state.setContent { CompositionLocalProvider(LocalActivity provides activity) { if (open) WideWhileOpen() } }
        activity = rebuilt
        state.emulateSavedInstanceStateRestore()
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, rebuilt.requestedOrientation)
        open = false
        compose.waitForIdle()
        assertEquals("the request from before the camera screen", ActivityInfo.SCREEN_ORIENTATION_USER, rebuilt.requestedOrientation)
    }

    /** The person goes back and opens the camera again at once, so the old screen still fades out while the new one is there. */
    @Test fun aCameraScreenThatFadesOutLeavesTheNextOneItsWideDisplay() {
        compose.activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_USER
        var screens by mutableStateOf(listOf(1))
        compose.setContent { screens.forEach { key(it) { WideWhileOpen() } } }
        compose.waitForIdle()
        screens = listOf(1, 2)
        compose.waitForIdle()
        screens = listOf(2)
        compose.waitForIdle()
        assertEquals("the new camera screen is open", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, compose.activity.requestedOrientation)
        screens = emptyList()
        compose.waitForIdle()
        assertEquals("the request from before the first one", ActivityInfo.SCREEN_ORIENTATION_USER, compose.activity.requestedOrientation)
    }

    /** Both screens share the one camera of the phone. The old one goes last, and it may give back only what it took itself. */
    @Test fun aCameraScreenThatFadesOutLeavesTheNextOneItsCamera() {
        provider = camera.open()
        val videos = listOf(matchVideo(), matchVideo())
        var screens by mutableStateOf(listOf(0))
        compose.setContent {
            VolleyStatTheme {
                screens.forEach { key(it) { RecordRoute(prepareFile = { File(folder.root, "$it.mp4") }, onRecorded = {}, onUseGallery = {}, onBack = {}, videoCapture = videos[it]) } }
            }
        }
        until("the camera of the first screen") { provider.isBound(videos[0]) }
        screens = listOf(0, 1)
        until("the camera of the next screen") { provider.isBound(videos[1]) }
        screens = listOf(1)
        compose.waitForIdle()
        assertTrue("the next screen still films", provider.isBound(videos[1]))
        val back = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
        until("the open camera") { back.cameraState.value?.type == CameraState.Type.OPEN }
        screens = emptyList()
        compose.waitForIdle()
        assertFalse("the last screen gives the camera back", provider.isBound(videos[1]))
        // The preview alone keeps the camera of the phone open, and no screen would be there to close it.
        until("the end of the camera") { back.cameraState.value?.type == CameraState.Type.CLOSED }
    }

    /** CameraX can answer after the person has gone back. A camera that opens then would stay open with no screen to close it. */
    @Test fun aScreenThatIsGoneTakesNoCamera() {
        show()
        open = false
        compose.waitForIdle()
        assertFalse(provider.isBound(video))
        filming.clear()
        // The answer of CameraX waits its turn on the main thread, and the screen comes and goes before that turn.
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            listOf(true, false).forEach {
                open = it
                Snapshot.sendApplyNotifications()
                compose.mainClock.advanceTimeByFrame()
            }
        }
        compose.mainClock.autoAdvance = true
        assertEquals("the screen was there", listOf(true, false), filming)
        camera.idle()
        assertFalse("nobody is there to close it", provider.isBound(video))
    }

    /** Android turned the display on its side. The activity stays the same one, and Compose hears nothing of it here. */
    private fun turnTheDisplay() {
        shadowOf(ShadowDisplay.getDefaultDisplay()).setRotation(Surface.ROTATION_90)
        camera.idle()
        compose.waitForIdle()
    }

    private fun picture(): View {
        fun find(view: View): View? = if (view is PreviewView) view else (view as? ViewGroup)?.children?.firstNotNullOfOrNull(::find)
        return find(compose.activity.window.decorView)!!
    }

    @Test fun thePictureAndTheRecordingTurnWithTheDisplay() {
        show()
        assertTrue("a tall display", picture().run { height > width })
        turnTheDisplay()
        assertEquals("the phone knows nothing about the hand yet", Surface.ROTATION_90, video.targetRotation)
        assertTrue("the picture stays ${picture().width}x${picture().height}", picture().run { width > height })
    }

    /** The camera screen turned the display, and the phone still stands upright on the tripod. */
    @Test fun aPhoneThatStandsUprightRecordsUprightOnAWideDisplay() {
        show()
        turnTheDisplay()
        upright()
        assertEquals(Surface.ROTATION_0, video.targetRotation)
        assertTrue(shown(R.string.record_rotate))
        onItsLeftSide()
        assertEquals(Surface.ROTATION_90, video.targetRotation)
        assertFalse(shown(R.string.record_rotate))
    }

    /** The hint comes first, so an upright phone hears nothing about its lens. The device test of the recording waits in the same order. */
    @Test fun theLensIsNamedOnceAnUprightPhoneLiesOnItsSide() {
        show()
        turnTheDisplay()
        upright()
        until("the camera") { provider.isBound(video) }
        assertTrue(shown(R.string.record_rotate))
        assertFalse(shown(R.string.record_no_wide))
        onItsLeftSide()
        until("the word about the lens") { shown(R.string.record_no_wide) }
        assertFalse(shown(R.string.record_rotate))
    }

    /** This display ignores the request, as a large screen may, and it does not turn. */
    @Test fun aDisplayThatStaysTallRecordsTheWayThePhoneIsHeld() {
        show()
        assertEquals(Surface.ROTATION_0, video.targetRotation)
        assertTrue("the display speaks until the phone knows", shown(R.string.record_rotate))
        onItsLeftSide()
        assertEquals(Surface.ROTATION_90, video.targetRotation)
        assertFalse("the phone already lies on its side", shown(R.string.record_rotate))
        onItsRightSide()
        assertEquals(Surface.ROTATION_270, video.targetRotation)
        upright()
        assertEquals(Surface.ROTATION_0, video.targetRotation)
        assertTrue(shown(R.string.record_rotate))
    }

    private fun freeSpace(bytes: Long) = ShadowStatFs.registerStats(context.filesDir.path, (bytes / 4096).toInt(), (bytes / 4096).toInt(), (bytes / 4096).toInt())

    @Test fun theFreeSpaceIsMinutesBeforeARecording() {
        freeSpace(40_000_000_000)
        show()
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.record_room_size, 105)).fetchSemanticsNodes().isNotEmpty())
        // Another app fills the phone while the camera screen is open.
        freeSpace(1_500_000_000)
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.record_room_short, 30)).fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithContentDescription(text(R.string.record_start)).performClick()
        compose.waitForIdle()
        assertTrue("the recording runs", compose.onAllNodesWithContentDescription(text(R.string.record_stop)).fetchSemanticsNodes().isNotEmpty())
        assertFalse("no number before the recorder wrote enough", compose.onAllNodesWithText("yaklaşık", substring = true).fetchSemanticsNodes().isNotEmpty())
    }

    private val wideLens get() = compose.onNodeWithContentDescription(context.getString(R.string.record_zoom_wide, "0,6x"))

    @Test fun theWideLensIsOnOfferAndOutlivesAPause() {
        show(zoom = Range(0.6f, 8f))
        until("the open camera") { cameraInfo.cameraState.value?.type == CameraState.Type.OPEN }
        assertEquals("the camera starts at 1x", 1f, ratio())
        assertFalse("the app found a wide lens", shown(R.string.record_no_wide))
        wideLens.assertIsNotSelected().performClick()
        until("the wide lens") { ratio() == 0.6f }
        wideLens.assertIsSelected()

        // The phone was locked for a moment. CameraX closes the camera and opens it at 1x again.
        val screen = compose.activityRule.scenario
        screen.moveToState(Lifecycle.State.CREATED)
        until("the closed camera") { cameraInfo.cameraState.value?.type == CameraState.Type.CLOSED && ratio() == 1f }
        screen.moveToState(Lifecycle.State.RESUMED)
        until("the wide lens after the pause") { cameraInfo.cameraState.value?.type == CameraState.Type.OPEN && ratio() == 0.6f }
        wideLens.assertIsSelected()

        compose.onNodeWithContentDescription(text(R.string.record_zoom_normal)).performClick()
        until("1x") { ratio() == 1f }
        compose.onNodeWithContentDescription(text(R.string.record_start)).performClick()
        compose.waitForIdle()
        wideLens.assertDoesNotExist()
    }

    @Test fun theWideLensOutlivesASwitchOfTheCamera() {
        show(zoom = Range(0.6f, 8f), front = true)
        wideLens.performClick()
        until("the wide lens") { ratio() == 0.6f }
        val front = provider.getCameraInfo(CameraSelector.DEFAULT_FRONT_CAMERA)
        val switch = compose.onNodeWithContentDescription(text(R.string.record_switch))
        switch.performClick()
        until("the wide lens of the other camera") { front.zoomState.value!!.zoomRatio == 0.6f && ratio() == 1f }
        switch.performClick()
        until("the wide lens of the first camera") { ratio() == 0.6f }
    }

    @Test fun aCameraWithoutAWideLensSaysSoUntilThePersonClosesIt() {
        val state = StateRestorationTester(compose)
        show(setContent = state::setContent)
        onItsLeftSide()
        until("the camera") { shown(R.string.record_no_wide) }
        compose.onNodeWithContentDescription(text(R.string.record_zoom_normal)).assertDoesNotExist()
        tap(R.string.record_no_wide_close)
        assertFalse(shown(R.string.record_no_wide))
        // Android builds the activity again for a new text size.
        state.emulateSavedInstanceStateRestore()
        onItsLeftSide()
        assertFalse("the person has read it", shown(R.string.record_no_wide))
    }

    @Test fun aRecordingThatRunsKeepsItsRotation() {
        show()
        onItsLeftSide()
        compose.onNodeWithContentDescription(text(R.string.record_start)).performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription(text(R.string.record_stop)).assertExists()
        upright()
        assertEquals(Surface.ROTATION_90, video.targetRotation)
    }

    @Test fun aRotationThatChangedDuringARecordingCountsForTheNextOne() {
        show()
        onItsLeftSide()
        tap(R.string.record_start)
        upright()
        tap(R.string.record_stop)
        until("the end of the recording") { told.isNotEmpty() }
        assertEquals(Surface.ROTATION_0, video.targetRotation)
    }

    @Test fun theSensorRestsOnceTheScreenIsGone() {
        show()
        val sensors = shadowOf(compose.activity.getSystemService(SensorManager::class.java))
        assertTrue("the open screen asks the sensor", sensors.listeners.isNotEmpty())
        open = false
        compose.waitForIdle()
        assertEquals(emptyList<Any>(), sensors.listeners)
    }

    /** The minutes come from what the recorder writes and from what the phone still has. */
    @Test fun theMinutesThatAreLeftFollowTheRecorderAndThePhone() {
        freeSpace(40_000_000_000)
        show()
        tap(R.string.record_start)
        assertEquals("the recorder ends the file before the server's limit", MAX_RECORDING_BYTES, video.sizeLimit)
        // 5 Mbit/s for ten minutes: 375 MB are written and about 3.7 GB still fit.
        recorder { reports(recordedMs = 600_000, bytes = 375_000_000) }
        assertTrue(compose.onAllNodesWithText(context.getString(R.string.record_left, 95)).fetchSemanticsNodes().isNotEmpty())
        // Another app fills the phone: 980 MB are free and 300 MB of them stay free.
        freeSpace(980_000_000)
        compose.mainClock.advanceTimeBy(5_000)
        compose.waitForIdle()
        assertTrue("the phone fills up first", compose.onAllNodesWithText(context.getString(R.string.record_left_space, 18)).fetchSemanticsNodes().isNotEmpty())
        // The advice to pause has been followed.
        recorder { pauses(recordedMs = 600_000, bytes = 375_000_000) }
        assertTrue("in a pause", compose.onAllNodesWithText(context.getString(R.string.record_paused_left, 18)).fetchSemanticsNodes().isNotEmpty())
        assertFalse(compose.onAllNodesWithText(context.getString(R.string.record_left_space, 18)).fetchSemanticsNodes().isNotEmpty())
    }

    /** The person ended the first recording. The second one stops by itself, and the screen must not say the same of it. */
    @Test fun everyRecordingTellsItsOwnEnd() {
        show()
        tap(R.string.record_start)
        tap(R.string.record_stop)
        until("the end of the first recording") { told.size == 1 }
        tap(R.string.record_start)
        recorder { ends(VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) }
        assertEquals(listOf(null, EarlyEnd.UNKNOWN), told)
    }

    /** The check of the video says why a recording ended at its limit or on a full phone. The camera did its work there and failed at nothing. */
    @Test fun onlyAnEndNobodyKnowsTheReasonOfIsAnErrorOfTheCamera() {
        show()
        onItsLeftSide()
        mapOf(
            VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED to EarlyEnd.SIZE_LIMIT, VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE to EarlyEnd.SPACE,
            VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE to EarlyEnd.UNKNOWN,
        ).forEach { (error, end) ->
            tap(R.string.record_start)
            recorder { ends(error) }
            assertEquals(end, told.last())
            assertEquals("the word about an error after $end", end == EarlyEnd.UNKNOWN, shown(R.string.record_error))
            // The recorder itself never ended, so the next recording gets a screen and a recorder of its own.
            open = false
            compose.waitForIdle()
            video = matchVideo()
            open = true
            compose.waitForIdle()
        }
    }

    /** Android builds the activity again for a new text size. */
    @Test fun aRebuiltScreenKeepsTheChosenLens() {
        val state = StateRestorationTester(compose)
        show(zoom = Range(0.6f, 8f), setContent = state::setContent)
        until("the camera") { compose.onAllNodesWithContentDescription(text(R.string.record_zoom_normal)).fetchSemanticsNodes().isNotEmpty() }
        wideLens.performClick()
        until("the wide lens") { ratio() == 0.6f }
        state.emulateSavedInstanceStateRestore()
        until("the camera of the new screen") { compose.onAllNodesWithContentDescription(text(R.string.record_zoom_normal)).fetchSemanticsNodes().isNotEmpty() }
        wideLens.assertIsSelected()
    }

    @Test fun theScreenFilmsWhileItHasACameraAndNotAfterwards() {
        show()
        assertEquals(listOf(true), filming)
        open = false
        compose.waitForIdle()
        assertEquals(listOf(true, false), filming)
    }

    @Test fun aScreenThatStillAsksForTheCameraFilmsNothing() {
        video = matchVideo()
        shadowOf(context).denyPermissions(Manifest.permission.CAMERA)
        compose.setContent { Route() }
        compose.waitForIdle()
        assertTrue(shown(R.string.record_permission_title))
        assertEquals(emptyList<Boolean>(), filming)
    }

    /** The phone has no front camera to change to. */
    @Test fun aScreenWithoutACameraFilmsNothing() {
        show()
        tap(R.string.record_switch)
        until("the answer of the camera") { shown(R.string.record_no_camera) }
        assertEquals(listOf(true, false), filming)
    }
}
