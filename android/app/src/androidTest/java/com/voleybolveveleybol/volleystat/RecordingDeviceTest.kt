package com.voleybolveveleybol.volleystat

import android.Manifest
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.MediaMetadataRetriever
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.MAX_RECORDING_BYTES
import com.voleybolveveleybol.volleystat.ui.formatClock
import com.voleybolveveleybol.volleystat.ui.screens.RecordRoute
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The recording screen on a device with a camera: the recorder starts, its own clock runs on
 * the screen, and stopping leaves a video file that the platform can read back.
 *
 * The device has to lie on its side, as a phone on the tripod does. No test can turn it: a person lays the phone down, and CI
 * gives its emulator the pull of the earth on that side before the tests start.
 */
@RunWith(AndroidJUnit4::class)
class RecordingDeviceTest {
    @get:Rule(order = 0) val camera: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.CAMERA)
    @get:Rule(order = 1) val screen = createAndroidComposeRule<ComponentActivity>()

    /**
     * The recording screen asks for a display on its side. The app's activity lives through that turn, and this test's own does
     * not: Android builds it again without the screen. So the display turns before the screen opens.
     */
    private fun turnDisplay() {
        screen.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE }
        screen.waitUntil(30_000) { screen.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
    }

    /** Opens the recording screen and starts a recording. [maxBytes] stands in for the 4 GB nobody records in a test. */
    private fun record(file: File, maxBytes: Long = MAX_RECORDING_BYTES) {
        turnDisplay()
        val context = screen.activity
        assumeTrue("this device has no camera", context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY))
        screen.setContent {
            VolleyStatTheme { RecordRoute(prepareFile = { file }, onRecorded = { early = it; finished = true }, onUseGallery = {}, onBack = {}, maxBytes = maxBytes) }
        }
        val start = context.getString(R.string.record_start)
        waitFor("The record button") { screen.onAllNodesWithContentDescription(start).fetchSemanticsNodes().isNotEmpty() }
        // An upright phone gets the hint to turn it, no word about a missing wide lens, and an upright picture in the file.
        waitFor("The end of the hint to turn the phone") { !saysTurn() }
        // The camera has told the screen whether it has a wide lens: the switch is there, or the sentence that says why not. The sensor
        // can speak after the camera, so the hint is asked for again.
        waitFor("The word of the camera about its wide lens") {
            !saysTurn() && (screen.onAllNodesWithContentDescription(context.getString(R.string.record_zoom_normal)).fetchSemanticsNodes().isNotEmpty() ||
                screen.onAllNodesWithText(context.getString(R.string.record_no_wide), substring = true).fetchSemanticsNodes().isNotEmpty())
        }
        screen.onNodeWithContentDescription(start).performClick()
    }

    private fun saysTurn() = screen.onAllNodesWithText(screen.activity.getString(R.string.record_rotate)).fetchSemanticsNodes().isNotEmpty()

    /** Without a picture of the screen a log has only these words, so they name the one thing a person has to do. */
    private fun waitFor(what: String, condition: () -> Boolean) {
        try {
            screen.waitUntil(30_000, condition)
        } catch (timeout: ComposeTimeoutException) {
            val reason = if (saysTurn()) " The device feels that it stands upright. Lay it on its side, or give an emulator 'adb emu sensor set acceleration 9.81:0:0'." else ""
            throw AssertionError("$what did not come within 30 s.$reason", timeout)
        }
    }

    private var finished = false
    private var early: EarlyEnd? = null
    private fun recording(name: String) = File(screen.activity.cacheDir, name).apply { delete() }

    /** What the platform reads from the file: its length in milliseconds. */
    private fun read(file: File, more: (MediaMetadataRetriever) -> Unit = {}): Long {
        assertTrue("the recording is empty", file.length() > 0)
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
            assertNotNull(duration)
            more(retriever)
            return duration!!
        } finally {
            retriever.release()
        }
    }

    @Test fun theCameraRecordsAVideoFileThePlatformCanRead() {
        val file = recording("recording-device-test.mp4")
        record(file)
        // The clock on the screen is the recorder's own count of recorded time, so reaching
        // three seconds proves that frames are being written, not only that a button was pressed.
        screen.waitUntil(60_000) { (3L..30L).any { second -> screen.onAllNodesWithText(formatClock(second * 1000)).fetchSemanticsNodes().isNotEmpty() } }
        screen.onNodeWithContentDescription(screen.activity.getString(R.string.record_stop)).performClick()
        screen.waitUntil(30_000) { finished }

        val duration = read(file) { video ->
            // The app records no sound.
            assertEquals(null, video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
            // The picture a player shows: on its side, and 16:9 as the preview.
            val stored = listOf(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).map { video.extractMetadata(it)!!.toInt() }
            val turned = video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)!!.toInt() % 180 != 0
            val (width, height) = if (turned) stored.reversed() else stored
            assertEquals("the picture is $width x $height", 16.0 / 9, width.toDouble() / height, 0.05)
        }
        assertTrue("recorded $duration ms", duration >= 2_000)
        assertNull("the person ended it", early)
        file.delete()
    }

    /** Nobody presses stop here: the recorder reaches its size limit, and the file it leaves is whole. */
    @Test fun aRecordingThatReachesItsSizeLimitLeavesAReadableFile() {
        val limit = 2_000_000L
        val file = recording("size-limit-test.mp4")
        record(file, maxBytes = limit)
        screen.waitUntil(120_000) { finished }

        assertTrue("${file.length()} bytes with a limit of $limit", file.length() <= limit)
        assertTrue("the file holds a picture that moves", read(file) > 0)
        assertEquals(EarlyEnd.SIZE_LIMIT, early)
        file.delete()
    }
}
