package com.voleybolveveleybol.volleystat.ui

import android.app.Application
import android.content.pm.ActivityInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Range
import android.view.Surface
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.R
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

    private fun show(zoom: Range<Float>? = null, front: Boolean = false) {
        provider = camera.open(zoom = zoom, front = front)
        shadowOf(context.getSystemService(SensorManager::class.java)).addSensor(accelerometer)
        video = matchVideo()
        compose.setContent {
            VolleyStatTheme {
                if (open) RecordRoute(prepareFile = { File(folder.root, "kayit.mp4") }, onRecorded = {}, onUseGallery = {}, onBack = {}, videoCapture = video)
            }
        }
        compose.waitForIdle()
        cameraInfo = provider.getCameraInfo(CameraSelector.DEFAULT_BACK_CAMERA)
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

    @Test fun aCameraWithoutAWideLensSaysSoWhereTheCornersAreMissing() {
        show()
        until("the camera") { shown(R.string.record_no_wide) }
        compose.onNodeWithContentDescription(text(R.string.record_zoom_normal)).assertDoesNotExist()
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
}
