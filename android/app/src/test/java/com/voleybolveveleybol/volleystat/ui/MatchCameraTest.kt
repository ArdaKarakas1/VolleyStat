package com.voleybolveveleybol.volleystat.ui

import android.app.Application
import android.graphics.RectF
import android.media.CamcorderProfile
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ResolutionInfo
import androidx.camera.core.ZoomState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.ui.screens.heldRotation
import com.voleybolveveleybol.volleystat.ui.screens.isWide
import com.voleybolveveleybol.volleystat.ui.screens.matchPreview
import com.voleybolveveleybol.volleystat.ui.screens.matchVideo
import com.voleybolveveleybol.volleystat.ui.screens.recordingRotation
import com.voleybolveveleybol.volleystat.ui.screens.samePicture
import com.voleybolveveleybol.volleystat.ui.screens.wideRatio
import com.voleybolveveleybol.volleystat.ui.screens.zoomTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/** The picture sizes CameraX chooses for the camera screen, by its own code, and the rotation a recording is stored with. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [NamedProfiles::class], qualifiers = "w411dp-h891dp-xxhdpi")
class MatchCameraTest {
    private val camera = StandInCamera(ApplicationProvider.getApplicationContext<Application>())

    @After fun stop() = camera.close()

    /** What CameraX takes for the screen and for the file when the maker names these [recordings]. */
    private fun chosen(recordings: Map<Int, Size>): Pair<ResolutionInfo, ResolutionInfo> {
        val provider = camera.open(recordings)
        val screen = object : LifecycleOwner { override val lifecycle = LifecycleRegistry(this) }
        screen.lifecycle.currentState = Lifecycle.State.RESUMED
        val preview = matchPreview()
        val video = matchVideo()
        // Cutting a stream takes the GPU, which the JVM does not have. CameraX has set the cut by then.
        runCatching { provider.bindToLifecycle(screen, CameraSelector.DEFAULT_BACK_CAMERA, samePicture(preview, video)) }
        val chosen = preview.resolutionInfo!! to video.resolutionInfo!!
        screen.lifecycle.currentState = Lifecycle.State.DESTROYED
        return chosen
    }

    /** The part of the sensor a stream shows. The camera cuts a stream out of the middle of the sensor, as large as its shape allows. */
    private fun ResolutionInfo.onSensor(): RectF {
        val sensor = StandInCamera.SENSOR
        val scale = minOf(sensor.width() / resolution.width.toFloat(), sensor.height() / resolution.height.toFloat())
        val left = (sensor.width() - resolution.width * scale) / 2
        val top = (sensor.height() - resolution.height * scale) / 2
        return RectF(left + cropRect.left * scale, top + cropRect.top * scale, left + cropRect.right * scale, top + cropRect.bottom * scale)
    }

    private fun assertSamePicture(name: String, screen: ResolutionInfo, file: ResolutionInfo) {
        val a = screen.onSensor()
        val b = file.onSensor()
        // One row of the smallest recording is seven rows of this sensor.
        listOf(a.left to b.left, a.top to b.top, a.right to b.right, a.bottom to b.bottom).forEach { (shown, stored) -> assertEquals("$name: $a on the screen, $b in the file", shown, stored, 7f) }
        assertEquals("$name: the file is 16:9", 16f / 9f, file.cropRect.width() / file.cropRect.height().toFloat(), 0.01f)
    }

    @Test fun theScreenShowsThePictureTheFileGets() {
        chosen(StandInCamera.FULL_HD).let { (screen, file) ->
            assertEquals(Size(1920, 1080), file.resolution)
            assertEquals(Size(1920, 1080), screen.resolution)
            assertSamePicture("Full HD", screen, file)
            assertEquals("nothing is cut", Size(1920, 1080), Size(file.cropRect.width(), file.cropRect.height()))
        }
    }

    @Test fun theRecorderAsksForTheRateThatFitsAMatch() = assertEquals(5_000_000, matchVideo().output.targetVideoEncodingBitRate)

    @Test fun aPhoneThatFilmsOnlyHdShowsItsPicture() {
        chosen(StandInCamera.HD).let { (screen, file) ->
            assertEquals(Size(1280, 720), file.resolution)
            assertSamePicture("HD", screen, file)
            assertEquals("nothing is cut", Size(1280, 720), Size(file.cropRect.width(), file.cropRect.height()))
        }
    }

    /** The two sizes makers name for SD are 3:2 and 4:3. The file is cut to the 16:9 the screen shows. */
    @Test fun aPhoneThatFilmsOnlySdShowsItsPicture() = listOf(Size(720, 480), Size(640, 480)).forEach { size ->
        chosen(mapOf(CamcorderProfile.QUALITY_480P to size)).let { (screen, file) ->
            assertEquals(size, file.resolution)
            assertSamePicture("SD $size", screen, file)
        }
    }

    @Test fun onlyARatioBelowOneIsAWideLens() {
        assertEquals(0.5f, wideRatio(0.5f))
        assertEquals(0.67f, wideRatio(0.67f))
        assertNull("a camera that only cuts its picture", wideRatio(1f))
        assertNull("the screen would write 1x next to 1x", wideRatio(0.97f))
        assertEquals(listOf("0,5x", "0,6x", "0,7x", "1x"), listOf(0.5f, 0.6f, 0.67f, 1f).map(::formatZoom))
    }

    @Test fun thePhoneTellsHowItIsHeld() {
        val expected = mapOf(
            0 to Surface.ROTATION_0, 44 to Surface.ROTATION_0, 45 to Surface.ROTATION_270, 90 to Surface.ROTATION_270, 134 to Surface.ROTATION_270,
            135 to Surface.ROTATION_180, 224 to Surface.ROTATION_180, 225 to Surface.ROTATION_90, 270 to Surface.ROTATION_90, 314 to Surface.ROTATION_90,
            315 to Surface.ROTATION_0, 359 to Surface.ROTATION_0,
        )
        expected.forEach { (degrees, rotation) -> assertEquals("$degrees degrees", rotation, heldRotation(degrees, before = null)) }
        assertNull("nobody knows it of a phone that lay flat from the start", heldRotation(OrientationEventListener.ORIENTATION_UNKNOWN, before = null))
        assertEquals("a phone laid flat keeps its last answer", Surface.ROTATION_90, heldRotation(OrientationEventListener.ORIENTATION_UNKNOWN, before = Surface.ROTATION_90))
    }

    /** The camera screen turns the display on its side on every phone, so the display says nothing about a phone that stands upright. */
    @Test fun theHandTellsTheRotationOfTheRecording() {
        assertEquals("the phone lies on its side", Surface.ROTATION_90, recordingRotation(Surface.ROTATION_90, held = Surface.ROTATION_90))
        assertEquals("the display is wide and the phone still upright", Surface.ROTATION_0, recordingRotation(Surface.ROTATION_90, held = Surface.ROTATION_0))
        assertEquals("a display that is locked the other way round", Surface.ROTATION_270, recordingRotation(Surface.ROTATION_90, held = Surface.ROTATION_270))
        // A large screen or a split one: Android ignored the request for a wide display, and automatic rotation is off.
        assertEquals("a display that stays tall", Surface.ROTATION_90, recordingRotation(Surface.ROTATION_0, held = Surface.ROTATION_90))
        assertEquals("without a sensor the display is all there is", Surface.ROTATION_90, recordingRotation(Surface.ROTATION_90, held = null))
        assertNull("nobody knows it, so the recorder keeps what it has", recordingRotation(null, held = null))
    }

    /** CameraX refuses a ratio while the camera is closed, and the screen asks again when it opens. */
    @Test fun onlyAnOpenCameraIsAskedForALens() {
        val asked = mutableListOf<Float>()
        val state = MutableLiveData(CameraState.create(CameraState.Type.CLOSED))
        val zoom = MutableLiveData<ZoomState>(object : ZoomState {
            override fun getZoomRatio() = 1f
            override fun getMaxZoomRatio() = 8f
            override fun getMinZoomRatio() = 0.6f
            override fun getLinearZoom() = 0f
        })
        val info = standIn<CameraInfo> { name, _ -> if (name == "getCameraState") state else zoom }
        val control = standIn<CameraControl> { _, arguments -> asked += arguments.first() as Float; null }
        val lens = standIn<Camera> { name, _ -> if (name == "getCameraInfo") info else control }
        listOf(CameraState.Type.CLOSED, CameraState.Type.OPENING, CameraState.Type.PENDING_OPEN, CameraState.Type.CLOSING).forEach { type ->
            state.value = CameraState.create(type)
            lens.zoomTo(wide = true)
            assertEquals("$type", emptyList<Float>(), asked)
        }
        state.value = CameraState.create(CameraState.Type.OPEN)
        lens.zoomTo(wide = false)
        assertEquals("the camera is at 1x already", emptyList<Float>(), asked)
        lens.zoomTo(wide = true)
        assertEquals(listOf(0.6f), asked)
    }

    /** One of CameraX's interfaces, with [answer] for each call by its name and its arguments. */
    private inline fun <reified T> standIn(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, arguments -> answer(method.name, arguments ?: emptyArray()) } as T

    @Test fun aWideRotationDependsOnTheDevice() {
        assertEquals(listOf(false, true, false, true), listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270).map { isWide(it, naturallyWide = false) })
        assertEquals(listOf(true, false, true, false), listOf(Surface.ROTATION_0, Surface.ROTATION_90, Surface.ROTATION_180, Surface.ROTATION_270).map { isWide(it, naturallyWide = true) })
    }
}
