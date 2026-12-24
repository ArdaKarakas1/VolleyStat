package com.voleybolveveleybol.volleystat

import android.app.Application
import android.content.pm.ProviderInfo
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import androidx.camera.video.VideoRecordEvent.Finalize
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.ui.SlowGallery
import com.voleybolveveleybol.volleystat.ui.screens.earlyEnd
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File

/** A recording that the person did not end carries a mark, from its first second to the check screen and across the end of the app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EarlyEndTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()

    private fun start(stored: StoredState = StoredState()): AppViewModel {
        TestAccounts.seed(context, stored)
        return AppViewModel(context)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun onDisk() = TestAccounts.space(context).store.load()

    /** The recorder has written something, and the phone finds a length in it. */
    private fun AppViewModel.films(): File = prepareCapture().apply {
        writeBytes(ByteArray(4096))
        ShadowMediaMetadataRetriever.addMetadata(DataSource.toDataSource(path), MediaMetadataRetriever.METADATA_KEY_DURATION, "720000")
    }

    private fun AppViewModel.ends(end: EarlyEnd?) {
        onCaptureFinished(end)
        await("the read") { !state.value.readingVideo && state.value.draft.pendingCapturePath == null }
    }

    @Test fun onlyThePersonEndsARecordingOnTime() {
        assertNull("the stop button", earlyEnd(endedByPerson = true, Finalize.ERROR_NONE))
        assertNull("the phone filled up while the person ended it", earlyEnd(endedByPerson = true, Finalize.ERROR_INSUFFICIENT_STORAGE))
        assertEquals(EarlyEnd.SPACE, earlyEnd(endedByPerson = false, Finalize.ERROR_INSUFFICIENT_STORAGE))
        assertEquals(EarlyEnd.SIZE_LIMIT, earlyEnd(endedByPerson = false, Finalize.ERROR_FILE_SIZE_LIMIT_REACHED))
        assertEquals("a call, the power button or another app", EarlyEnd.UNKNOWN, earlyEnd(endedByPerson = false, Finalize.ERROR_SOURCE_INACTIVE))
        assertEquals("a camera error", EarlyEnd.UNKNOWN, earlyEnd(endedByPerson = false, Finalize.ERROR_ENCODING_FAILED))
        assertEquals("a rebuilt screen ends it without an error", EarlyEnd.UNKNOWN, earlyEnd(endedByPerson = false, Finalize.ERROR_NONE))
    }

    @Test fun theDraftKeepsTheReasonOfTheEarlyEnd() = EarlyEnd.entries.forEach { reason ->
        val app = start()
        val file = app.films()
        app.ends(reason)
        assertEquals(file.path, app.state.value.draft.video?.location)
        assertEquals(reason, app.state.value.draft.video?.earlyEnd)
        assertEquals("on the disk", reason, onDisk().draft.video?.earlyEnd)
        assertNull("the mark moved to the video", onDisk().draft.pendingEarlyEnd)
    }

    @Test fun aRecordingThePersonEndedCarriesNoMark() {
        val app = start()
        app.films()
        app.ends(null)
        assertNotNull(app.state.value.draft.video)
        assertNull(app.state.value.draft.video?.earlyEnd)
        assertNull(onDisk().draft.video?.earlyEnd)
    }

    /** The system ends the app while the camera films. No callback ran, and the next start offers the file. */
    @Test fun aRecordingTheEndOfTheAppCutOffIsMarkedAtTheNextStart() {
        val file = start().films()
        val stored = onDisk()
        assertEquals("the stored draft expects the worst", EarlyEnd.UNKNOWN, stored.draft.pendingEarlyEnd)
        val next = start(stored)
        await("the read") { next.state.value.draft.pendingCapturePath == null }
        assertEquals(file.path, next.state.value.draft.video?.location)
        assertEquals(EarlyEnd.UNKNOWN, next.state.value.draft.video?.earlyEnd)
        assertNull(onDisk().draft.pendingEarlyEnd)
    }

    /** The app ends between the recorder's last callback and the end of the read. The reason it gave is not lost. */
    @Test fun theReasonOutlivesAnAppThatEndsWhileItReadsTheFile() {
        val app = start()
        app.films()
        app.onCaptureFinished(EarlyEnd.SPACE)
        assertEquals(EarlyEnd.SPACE, onDisk().draft.pendingEarlyEnd)
        await("the read") { app.state.value.draft.pendingCapturePath == null }

        app.films()
        app.onCaptureFinished(null)
        assertNull("the person ended this one", onDisk().draft.pendingEarlyEnd)
        await("the read") { app.state.value.draft.pendingCapturePath == null }
    }

    @Test fun anotherVideoInheritsNoMark() {
        val app = start()
        app.films()
        app.ends(EarlyEnd.UNKNOWN)
        SlowGallery.held = null
        Robolectric.buildContentProvider(SlowGallery::class.java).create(ProviderInfo().apply { authority = "slow.gallery" })
        app.onVideoPicked(Uri.parse("content://slow.gallery/1"))
        await("the read") { app.state.value.draft.video?.fileName == "mac.mp4" }
        assertNull("a video of the gallery", app.state.value.draft.video?.earlyEnd)
        assertNull(onDisk().draft.run { video?.earlyEnd ?: pendingEarlyEnd })

        app.films()
        app.ends(EarlyEnd.SIZE_LIMIT)
        app.films()
        app.ends(null)
        assertNull("the next recording", app.state.value.draft.video?.earlyEnd)
    }

    /** The person picks a video while the draft still waits for a recording that nobody could read. */
    @Test fun aChosenVideoTakesTheWaitingMarkAway() {
        val app = start()
        app.prepareCapture()
        SlowGallery.held = null
        Robolectric.buildContentProvider(SlowGallery::class.java).create(ProviderInfo().apply { authority = "slow.gallery" })
        app.onVideoPicked(Uri.parse("content://slow.gallery/1"))
        await("the read") { app.state.value.draft.video?.fileName == "mac.mp4" }
        assertNull(app.state.value.draft.video?.earlyEnd)
        assertNull(app.state.value.draft.pendingEarlyEnd)
    }

    @Test fun aPhoneWithoutRoomSaysWhyNothingWasRecorded() {
        val app = start()
        app.prepareCapture()
        app.onCaptureFinished(EarlyEnd.SPACE)
        assertEquals(SourceProblem.CAMERA_NO_SPACE, app.state.value.sourceProblem)
        assertNull(app.state.value.draft.pendingEarlyEnd)
        app.prepareCapture()
        app.onCaptureFinished(EarlyEnd.UNKNOWN)
        assertEquals(SourceProblem.CAMERA_EMPTY, app.state.value.sourceProblem)
    }
}
