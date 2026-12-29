package com.voleybolveveleybol.volleystat

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.data.CopyResult
import com.voleybolveveleybol.volleystat.data.FakeServer
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.data.WaitClock
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.status
import okhttp3.mockwebserver.MockResponse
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
        assertTrue("a match a person watches while they mark it", screenNeeded(filming = false, upload = null, marking = true))
        assertFalse("nothing runs", screenNeeded(filming = false, upload = null))
        assertFalse("a paused or failed upload", screenNeeded(filming = false, running.copy(running = false)))
        val copy = RecordingCopy("kayit-1.mp4", sizeBytes = 100)
        assertTrue("the copy of a recording", screenNeeded(filming = false, upload = null, copy))
        assertFalse("a copy that ended", screenNeeded(filming = false, upload = null, copy.copy(result = CopyResult(CopyEnd.DONE))))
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

    // ----- The analysis starts by itself -----

    private val start = "POST /videos/video-1/analyses"
    private val latest = "GET /videos/video-1/analyses/latest"
    private fun asked(request: String) = server.requests.count { it == request }

    /** An upload whose request for the analysis stands still until the latch this returns opens. */
    private fun AppViewModel.uploadedUpToTheStart(): CountDownLatch {
        val arrived = CountDownLatch(1)
        val go = CountDownLatch(1)
        server.before = { if (it == start) { arrived.countDown(); go.await(15, TimeUnit.SECONDS) } }
        resumeUpload("U")
        await("the request for the analysis") { arrived.count == 0L }
        return go
    }

    @Test fun theAnalysisStartsWithTheEndOfTheUploadWhateverScreenIsOpen() {
        val vm = phone()
        val go = vm.uploadedUpToTheStart()
        settle()
        assertNull("the check comes out together with the job", vm.match!!.check)
        assertTrue(vm.upload!!.running)
        go.countDown()
        await("the check") { vm.match!!.check != null }
        assertEquals(MatchStatus.ANALYZING, vm.match!!.status)
        assertNull(vm.upload)

        // The status screen opens its watch the moment it sees the check. It finds the job.
        vm.watchAnalysis("U")
        await("the job on the status screen") { vm.analysis.value.job != null }
        assertEquals(1 to 1, asked(start) to server.jobKeys.size)
        vm.stopWatchingAnalysis()
    }

    @Test fun aStartWhoseAnswerIsLostLeavesTheUploadDoneAndTheStatusScreenFindsItsJob() {
        server.loseAnswer = { it == start }
        val vm = phone()
        vm.resumeUpload("U")
        await("the check") { vm.match!!.check != null }
        assertEquals(MatchStatus.FILE_ACCEPTED, vm.match!!.status)
        assertNull("the upload is done and did not fail", vm.upload)
        server.loseAnswer = { false }
        vm.watchAnalysis("U")
        await("the job on the status screen") { vm.analysis.value.job != null }
        assertEquals(1, server.jobKeys.size)
        vm.stopWatchingAnalysis()
    }

    /** The first job has one key on this phone, so two screens that miss it at the same moment get the same one. */
    @Test fun aStartThatNeverArrivedIsMadeByTheStatusScreenWithTheSameKey() {
        val vm = phone()
        server.offline = { it == latest }
        vm.resumeUpload("U")
        await("the check") { vm.match!!.check != null }
        assertEquals(0, server.jobKeys.size)
        server.offline = { false }
        vm.watchAnalysis("U")
        await("the job on the status screen") { vm.analysis.value.job != null }
        vm.stopWatchingAnalysis()

        // A second phone state that does not know the job asks as the upload does.
        val other = phone()
        other.resumeUpload("U")
        await("the check of the same video") { other.match!!.check != null }
        assertEquals(1, server.jobKeys.toSet().size)
    }

    @Test fun aServerWithoutAnAnalyzerKeepsTheVideoAsBefore() {
        server.analyzer = false
        val vm = phone()
        vm.resumeUpload("U")
        await("the check") { vm.match!!.check != null }
        assertEquals(MatchStatus.FILE_ACCEPTED, vm.match!!.status)
        assertNull(vm.upload)
        vm.watchAnalysis("U")
        await("the reason on the status screen") { vm.analysis.value.jobLoad == JobLoad.NO_ANALYZER }
    }

    @Test fun aFileTheServerRejectsGetsNoAnalysis() {
        server.videoStatus = VideoCheck.QUARANTINED
        val vm = phone()
        vm.resumeUpload("U")
        await("the check") { vm.match!!.check != null }
        assertEquals(MatchStatus.FILE_REJECTED, vm.match!!.status)
        assertEquals(0 to 0, asked(latest) to asked(start))
    }

    @Test fun aRemovalWhileTheAnalysisStartsTakesTheMatchAwayForGood() {
        val vm = phone()
        val go = vm.uploadedUpToTheStart()
        var done = false
        vm.removeMatch("U") { done = true }
        settle()
        assertFalse("the server deletes only what no request of the upload still touches", server.requests.any { it.startsWith("DELETE") })
        go.countDown()
        await("the removal") { done }
        settle()
        assertTrue("the start came before the deletion", server.requests.last().startsWith("DELETE /matches/"))
        assertTrue(vm.state.value.matches.isEmpty())
        assertTrue(TestAccounts.space(context).store.load().matches.isEmpty())
        assertNull(vm.upload)
    }

    /** The person pauses while the server still reads the file. The file is accepted, and nothing more goes out by itself. */
    @Test fun aPauseDuringTheCheckAsksForNoAnalysis() {
        val arrived = CountDownLatch(1)
        val go = CountDownLatch(1)
        server.before = { if (it.endsWith("/complete")) { arrived.countDown(); go.await(15, TimeUnit.SECONDS) } }
        val vm = phone()
        vm.resumeUpload("U")
        await("the check of the file") { arrived.count == 0L }
        vm.pauseUpload()
        settle()
        go.countDown()
        await("the check") { vm.match!!.check != null }
        settle()
        assertEquals(MatchStatus.FILE_ACCEPTED, vm.match!!.status)
        assertEquals(0 to 0, asked(latest) to asked(start))
        assertNull(vm.upload)
    }

    /** A captive portal answers every request in place of the server. */
    @Test fun anAnswerThatIsNotTheServersKeepsTheUploadRunning() {
        server.foreignAnswer = { request ->
            if (server.stored.size() > 0 && request != "GET /health") MockResponse().setHeader("Content-Type", "application/octet-stream") else null
        }
        val vm = phone()
        vm.resumeUpload("U")
        await("the loss of the connection") { vm.upload?.connectionLost == true }
        assertNull(vm.upload!!.failure)
        server.foreignAnswer = { null }
        await("the end of the upload") { vm.match!!.check != null }
        assertArrayEquals(film, server.stored.toByteArray())
    }

    @Test fun aPauseWhileTheAnalysisStartsTakesNothingBack() {
        val vm = phone()
        val go = vm.uploadedUpToTheStart()
        vm.pauseUpload()
        go.countDown()
        await("the check") { vm.match!!.check != null }
        assertEquals(MatchStatus.ANALYZING, vm.match!!.status)
        assertNull(vm.upload)
    }

    @Test fun aLogoutWhileTheAnalysisStartsLeavesTheNextStartOfTheAppWithOneJob() {
        val vm = phone()
        val go = vm.uploadedUpToTheStart()
        vm.logout()
        await("the logout") { vm.state.value.account.user == null && !vm.state.value.account.busy }
        go.countDown()
        await("the start of the account that left") { server.jobKeys.size == 1 }
        settle()
        assertTrue("its late answer reaches no screen", vm.state.value.matches.isEmpty())
        val kept = TestAccounts.space(context).store.load()
        assertEquals("the folder knows that every byte went out", film.size.toLong(), kept.matches.single().session.sentBytes)

        // The same account signs in again, and the upload goes on from where the phone left it.
        TestAccounts.seed(context, kept)
        val next = AppViewModel(context).also { it.baseUrlOverride = server.baseUrl; it.uploadClock = clock }
        next.resumeUpload("U")
        await("the check") { next.match!!.check != null }
        assertEquals(MatchStatus.ANALYZING, next.match!!.status)
        assertEquals("no byte went twice, and there is one job", 2 to 1, server.chunksReceived to server.jobKeys.size)
    }

    // ----- Another phone of the same account -----

    private fun kept() = TestAccounts.space(context).store.load().matches.single()
    private fun restarted() = AppViewModel(context).also { it.baseUrlOverride = server.baseUrl; it.uploadClock = clock }

    @Test fun aMatchDeletedOnAnotherPhoneStopsTheUploadAndOnlyTheNextTapOpensItAgain() {
        val vm = waiting()
        server.deleteElsewhere()
        server.offline = { false }
        await("the end of the upload") { vm.upload?.running == false }
        assertEquals(UploadFailure.SERVER_REFUSED to UploadRefusal.UploadGone, vm.upload!!.failure to vm.upload!!.refusal)
        assertEquals("the app names no part of the video that the server does not have", 0L to 0L, vm.upload!!.doneBytes to vm.match!!.session.sentBytes)
        assertNull(vm.match!!.session.uploadId)
        assertEquals("nothing was opened again", 0 to 1, server.matchesCreated to server.uploadsCreated)

        // The app starts again, and the match still says it.
        val next = restarted()
        assertTrue(next.match!!.gone)
        assertEquals("the video can go out from this phone", MatchStatus.UPLOAD_PENDING, next.match!!.status)
        next.refreshMatches()
        await("the list") { next.state.value.matchList == MatchList.READ }
        settle()
        assertTrue("the list changes nothing about it", next.match!!.gone)
        assertTrue("and nobody asks by name about a match that is known to be gone", server.requests.none { it.startsWith("GET /matches/") })

        next.resumeUpload("U")
        await("the check") { next.match!!.check != null }
        assertFalse(next.match!!.gone)
        assertArrayEquals(film, server.stored.toByteArray())
        assertEquals(1 to 2, server.matchesCreated to server.uploadsCreated)
    }

    /** The upload never opened, because the account was full. The person then deletes the match on the other phone. */
    @Test fun aMatchDeletedOnAnotherPhoneAfterAQuotaRefusalIsNotOpenedAgainByTheNextTap() {
        server.refuseUpload = Triple(409, "QUOTA_EXCEEDED", org.json.JSONObject())
        val vm = phone()
        vm.resumeUpload("U")
        await("the refusal") { vm.upload?.running == false }
        server.refuseUpload = null
        server.deleteElsewhere()
        vm.resumeUpload("U")
        await("the end of the second try") { vm.upload?.running == false }
        assertEquals(UploadRefusal.UploadGone, vm.upload!!.refusal)
        assertTrue(kept().gone)
        assertEquals(0 to 0, server.matchesCreated to server.uploadsCreated)

        // Without the connection the next tap changes nothing the server has: the match stays gone.
        server.offline = { true }
        vm.resumeUpload("U")
        await("the loss of the connection") { vm.upload?.connectionLost == true }
        vm.pauseUpload()
        await("the stop") { vm.upload?.running == false }
        assertTrue(kept().gone)
        server.offline = { false }
        vm.resumeUpload("U")
        await("the check") { vm.match!!.check != null }
        assertEquals(1 to false, server.matchesCreated to kept().gone)
    }

    /** The answer to the last step was lost for good, and the server finished the file on its own. */
    @Test fun aListThatHasTheVideoTakesTheFailureOfTheUploadAway() {
        server.loseAnswer = { it.endsWith("/complete") }
        val vm = phone()
        vm.resumeUpload("U")
        await("the lost answer") { vm.upload?.connectionLost == true }
        vm.pauseUpload()
        await("the stop") { vm.upload?.running == false }
        assertNull(vm.match!!.check)
        vm.refreshMatches()
        await("the check from the list") { vm.match!!.check != null }
        assertNull("nothing is left to say about the upload", vm.upload)
        assertEquals("the video stays on the phone", film.size.toLong(), vm.match!!.video!!.sizeBytes)
        await("the first job") { vm.match!!.analysis != null }
        assertEquals(1, server.jobKeys.size)
    }

    /** The list names the match without a video. An upload that runs goes on, and what a stopped one said stays on the screen. */
    @Test fun aListWithoutTheVideoLeavesTheUploadAsItIs() {
        val release = CountDownLatch(1)
        val underway = CountDownLatch(1)
        server.before = { if (isChunk(it)) { underway.countDown(); release.await(15, TimeUnit.SECONDS) } }
        val vm = phone()
        vm.resumeUpload("U")
        await("a part on its way") { underway.count == 0L }
        vm.refreshMatches()
        await("the list") { vm.state.value.matchList == MatchList.READ }
        assertTrue("the upload runs", vm.upload!!.running)

        server.offline = isChunk
        release.countDown()
        await("the lost connection") { vm.upload?.connectionLost == true }
        vm.pauseUpload()
        await("the stop") { vm.upload?.running == false }
        val stopped = vm.upload
        val lists = server.requests.count { it == "GET /matches" }
        vm.refreshMatches()
        await("the next list") { server.requests.count { it == "GET /matches" } > lists }
        settle()
        assertNull(vm.match!!.check)
        assertEquals(stopped, vm.upload)
    }

    /** The question left while the upload ran. Its answer shows the match without the video that arrived meanwhile. */
    @Test fun aListThatWasAskedDuringTheUploadChangesNothingOfItsMatch() {
        val release = CountDownLatch(1)
        val old = java.util.concurrent.atomic.AtomicReference<MockResponse>()
        server.foreignAnswer = { if (it == "GET /matches") old.get() else null }
        old.set(MockResponse().setHeader("Content-Type", "application/json").setBody("{\"matches\":[]}"))
        server.before = { if (it == "GET /matches") release.await(15, TimeUnit.SECONDS) }
        val vm = phone()
        vm.refreshMatches()
        vm.resumeUpload("U")
        await("the end of the upload") { vm.match!!.check != null }
        val done = vm.match
        release.countDown()
        await("the list") { vm.state.value.matchList == MatchList.READ }
        settle()
        assertEquals(done, vm.match)
        assertEquals(done, kept())
    }
}
