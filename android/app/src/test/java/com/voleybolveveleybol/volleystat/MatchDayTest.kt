package com.voleybolveveleybol.volleystat

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.data.FakeServer
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.data.WaitClock
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * The way of a match from the phone to a started analysis: the view model against the stand-in of the upload API, over a
 * line that comes and goes, while the user pauses, signs out or removes the match.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MatchDayTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val server = FakeServer()
    private val film = ByteArray(5 * 1024 * 1024) { (it * 31 + 7).toByte() }

    /** The time the upload waits on. A wait of a minute passes in a moment. */
    @Volatile private var now = 0L
    private val clock = WaitClock(nowMs = { now }, sleep = { ms -> Thread.sleep(1); now += ms })

    @After fun stop() = server.close()

    /** A phone on which an account is signed in and has a match whose video is not on the server yet. */
    private fun phone(vararg more: MatchRecord): AppViewModel {
        val file = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-1.mp4").apply { writeBytes(film) }
        val video = LocalVideo(file.path, VideoSource.CAMERA, file.name, film.size.toLong(), "video/mp4", null, null, null, null)
        TestAccounts.seed(context, StoredState(matches = listOf(MatchRecord("U", "Ev", "Misafir", 1L, video)) + more))
        return AppViewModel(context).also { it.baseUrlOverride = server.baseUrl; it.uploadClock = clock }
    }

    private val AppViewModel.match get() = state.value.matches.firstOrNull { it.localId == "U" }
    private val AppViewModel.upload get() = state.value.upload
    private val isChunk = { request: String -> "/chunks" in request }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** Lets answers that are already on their way arrive. */
    private fun settle() = repeat(40) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    /** An upload that sent its first chunk and then lost the connection. */
    private fun waiting(vm: AppViewModel = phone()): AppViewModel {
        server.offline = { server.stored.size() > 0 }
        vm.resumeUpload("U")
        await("the loss of the connection") { vm.upload?.connectionLost == true }
        return vm
    }

    // ----- The display -----

    @Test fun theDisplayStaysOnForTheCameraAndForAnUploadThatMayGoOnInAMoment() {
        val running = UploadProgress("U", UploadPhase.SENDING, running = true)
        assertTrue("the camera", screenNeeded(filming = true, upload = null))
        assertTrue("an upload", screenNeeded(filming = false, running))
        assertTrue("an upload that just lost its connection", screenNeeded(filming = false, running.copy(connectionLost = true)))
        assertFalse("an upload that has waited for long", screenNeeded(filming = false, running.copy(connectionLost = true, waitingLong = true)))
        assertTrue("the camera needs it whatever the upload does", screenNeeded(filming = true, running.copy(connectionLost = true, waitingLong = true)))
        assertFalse("nothing runs", screenNeeded(filming = false, upload = null))
        assertFalse("a paused or failed upload", screenNeeded(filming = false, running.copy(running = false)))
    }

    // ----- A lost connection -----

    @Test fun aLostConnectionKeepsTheUploadAndItsProgressAndTheUploadGoesOnByItself() {
        val vm = waiting()
        val upload = vm.upload!!
        assertTrue(upload.running)
        assertNull(upload.failure)
        assertEquals(UploadPhase.SENDING, upload.phase)
        assertEquals(4L * 1024 * 1024, vm.match!!.session.sentBytes)

        server.offline = { false }
        await("the end of the upload") { vm.match!!.check != null }
        assertEquals(VideoCheck.READY, vm.match!!.check!!.status)
        assertArrayEquals(film, server.stored.toByteArray())
        assertNull(vm.upload)
    }

    @Test fun aWaitOfTenMinutesIsALongOneUntilAStepGoesThrough() {
        val vm = waiting()
        assertFalse("the wait has just begun", vm.upload!!.waitingLong)
        await("ten minutes") { vm.upload!!.waitingLong }
        assertTrue("not before", now >= LONG_WAIT_MS)
        assertTrue("and not much later", now < LONG_WAIT_MS + 120_000)

        // The server is there again. It holds its answer to the last step, so the upload still runs.
        server.stillChecking = { true }
        server.offline = { false }
        await("the check of the file") { vm.upload!!.phase == UploadPhase.VERIFYING }
        assertFalse(vm.upload!!.waitingLong)
        assertFalse(vm.upload!!.connectionLost)
        assertTrue("the upload takes the display back", screenNeeded(filming = false, vm.upload))
        vm.pauseUpload()
        await("the pause") { vm.upload!!.running.not() }
    }

    @Test fun aPauseEndsTheWaitForTheConnection() {
        val vm = waiting()
        await("a long wait") { vm.upload!!.waitingLong }
        vm.pauseUpload()
        await("the pause") { vm.upload!!.running.not() }
        val upload = vm.upload!!
        assertTrue(upload.pausedByUser)
        assertEquals("a paused upload waits for nothing", listOf(false, false, null), listOf(upload.connectionLost, upload.waitingLong, upload.failure))
        val asked = server.requests.size
        settle()
        assertEquals("nothing goes out any more", asked, server.requests.size)

        server.offline = { false }
        vm.resumeUpload("U")
        await("the rest of the upload") { vm.match!!.check != null }
        assertEquals("only the missing part went out", 2, server.chunksReceived)
    }

    @Test fun aLogoutEndsTheWaitForTheConnection() {
        val vm = waiting()
        server.offline = { "/auth/" !in it }
        vm.logout()
        await("the logout") { vm.state.value.account.user == null && !vm.state.value.account.busy }
        settle()
        val asked = server.requests.size
        server.offline = { false }
        settle()
        assertEquals("the upload of the account that left asks for nothing more", asked, server.requests.size)
        assertNull(vm.upload)
        assertTrue(vm.state.value.matches.isEmpty())
        assertEquals("its folder keeps how far it came", 4L * 1024 * 1024, TestAccounts.space(context).store.load().matches.single().session.sentBytes)
    }

    @Test fun aRemovalEndsTheWaitForTheConnection() {
        val vm = waiting()
        server.offline = { !it.startsWith("DELETE") }
        var done = false
        vm.removeMatch("U") { done = true }
        await("the removal") { done }
        server.offline = { false }
        settle()
        assertTrue("nothing follows the deletion", server.requests.last().startsWith("DELETE /matches/"))
        assertTrue(vm.state.value.matches.isEmpty())
        assertNull(vm.upload)
    }
}
