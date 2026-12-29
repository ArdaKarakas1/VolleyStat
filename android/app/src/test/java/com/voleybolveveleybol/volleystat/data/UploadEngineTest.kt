package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import kotlin.concurrent.thread

/** Runs under Robolectric only because org.json is an Android class. Bytes are generated, not real video. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UploadEngineTest {
    private val server = FakeServer()
    private val data = ByteArray(9 * 1024 * 1024 + 123) { (it * 31 % 251).toByte() }  // three chunks
    private var opens = 0
    private val bytes = VideoBytes(data.size.toLong()) { opens++; ByteArrayInputStream(data) }
    private val sessions = mutableListOf<UploadSession>()
    private val phases = mutableListOf<UploadPhase>()

    @After fun stop() = server.close()

    /** The time of these tests. Only the engine's waits move it, and [onTime] runs whenever they do. */
    private var now = 0L
    private var onTime: () -> Unit = {}
    private val clock = WaitClock(nowMs = { now }, sleep = { ms -> now += ms; onTime() })
    /** What the engine said about the connection, and when. */
    private val connection = mutableListOf<Triple<Long, Boolean, Long>>()

    private fun run(
        initial: UploadSession = UploadSession(), cancelled: () -> Boolean = { false }, rules: MatchRules = MatchRules.FIVB, source: VideoBytes = bytes,
        api: ApiClient = ApiClient(server.baseUrl),
    ): VideoCheck =
        UploadEngine(api, clock).run(
            initial, MatchInfo("A Takımı", "B Takımı", rules = rules), "video.mp4", "video/mp4", source,
            onSession = { sessions += it },
            onProgress = { phase, _, _ -> if (phases.lastOrNull() != phase) phases += phase },
            cancelled = cancelled,
            onConnection = { lost, sinceMs -> connection += Triple(now, lost, sinceMs) },
        )

    @Test fun sendsEveryByteOnceAndReportsTheFileCheck() {
        val check = run()
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(1, server.matchesCreated)
        assertEquals(3, server.chunksReceived)
        assertEquals(listOf(UploadPhase.CONNECTING, UploadPhase.HASHING, UploadPhase.SENDING, UploadPhase.VERIFYING), phases)
        assertEquals(VideoCheck.READY, check.status)
        assertEquals(640, check.width)
        assertEquals(listOf("LOW_RESOLUTION"), check.warnings)
        assertEquals(sha256(data), sessions.last().sha256)
        assertEquals(data.size.toLong(), sessions.last().sentBytes)
    }

    @Test fun aFailedRunContinuesFromTheServerOffsetWithoutASecondMatch() {
        server.failChunk = 2
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED, failure.failure)
        val saved = sessions.last()
        assertNotNull(saved.uploadId)
        assertEquals(4L * 1024 * 1024, saved.sentBytes)

        val check = run(saved)
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals("one match and one upload session in total", 1, server.matchesCreated)
        assertEquals(1, server.uploadsCreated)
    }

    @Test fun theMatchIdIsSavedBeforeTheServerHearsOfItSoALostAnswerLeavesNoMatchThePhoneCanNotName() {
        server.loseMatchAnswers = 1
        // The app ends while the run waits for the connection.
        assertThrows(UploadCancelled::class.java) { run(cancelled = { now > 0 }) }
        // The server stored the match and the phone never saw the answer, yet the phone holds the id.
        val saved = sessions.last()
        assertEquals(server.matchIds.single(), saved.serverMatchId)

        val check = run(saved)
        assertEquals(VideoCheck.READY, check.status)
        assertEquals("the repeat found the match and created no second one", 1, server.matchesCreated)
        assertEquals(saved.serverMatchId, sessions.last().serverMatchId)
    }

    @Test fun theMatchIsCreatedWithItsRule() {
        run(rules = MatchRules(2, 21, 15))
        // The whole rule, under the names of the contract and nothing more: the server refuses any other key.
        val sent = server.matchBodies.single().getJSONObject("rules")
        assertEquals(setOf("setsToWin", "setTarget", "decidingSetTarget"), sent.keys().asSequence().toSet())
        assertEquals(listOf(2, 21, 15), listOf(sent.getInt("setsToWin"), sent.getInt("setTarget"), sent.getInt("decidingSetTarget")))
    }

    @Test fun aMatchRequestRepeatedAfterALostAnswerCarriesTheSameRule() {
        server.loseMatchAnswers = 1
        run(rules = MatchRules(2, 15, 15))
        assertEquals(2, server.matchBodies.size)
        assertEquals(server.matchBodies[0].getJSONObject("rules").toString(), server.matchBodies[1].getJSONObject("rules").toString())
        assertEquals(15, server.matchBodies[1].getJSONObject("rules").getInt("setTarget"))
    }

    @Test fun aMatchTheServerLostIsCreatedAgainUnderTheSameIdBeforeTheUploadOpens() {
        val known = UploadSession(sha256 = sha256(data), serverMatchId = "0d1c8a52-7b1e-4f3a-9a55-0c6d2e1f4b7a")
        val check = run(known)  // a server whose storage was reset knows neither the match nor an upload
        assertEquals(VideoCheck.READY, check.status)
        assertEquals(listOf(known.serverMatchId), server.matchIds)
    }

    @Test fun theServerOffsetWinsOverAStaleSavedOffset() {
        server.failChunk = 3
        assertThrows(UploadException::class.java) { run() }
        val stale = sessions.last().copy(sentBytes = 0)  // the app died before saving progress
        run(stale)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals("two good chunks, one failed, one resent", 4, server.chunksReceived)
    }

    @Test fun aSavedSessionForAFinishedUploadReturnsTheVideoWithoutSending() {
        run()
        val chunksBefore = server.chunksReceived
        val check = run(sessions.last())
        assertEquals("video-1", check.videoId)
        assertEquals(chunksBefore, server.chunksReceived)
    }

    @Test fun oneChecksumMismatchIsRepairedByResending() {
        server.checksumFailures = 1
        val check = run()
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(6, server.chunksReceived)
    }

    @Test fun repeatedChecksumMismatchStopsInsteadOfLooping() {
        server.checksumFailures = 5
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.CHECKSUM_KEEPS_FAILING, failure.failure)
        assertEquals(6, server.chunksReceived)
        // The server dropped every byte at the second mismatch too: the phone keeps no number of bytes the
        // server deleted, so the status screen names none.
        assertEquals(0, server.stored.size())
        assertEquals(0L, sessions.last().sentBytes)
    }

    @Test fun anOversizedFileIsRefusedBeforeItIsRead() {
        server.maxVideoBytes = 1024
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.TOO_LARGE, failure.failure)
        assertEquals(0, opens)
        assertEquals(0, server.matchesCreated)
    }

    @Test fun aStoppedServerIsReportedBeforeTheFileIsRead() {
        server.close()
        assertThrows(UploadCancelled::class.java) { run(cancelled = { now >= 60_000 }) }
        assertEquals("the app says it at once", Triple(0L, true, 0L), connection.first())
        assertEquals(listOf(UploadPhase.CONNECTING), phases)
        assertEquals(0, opens)
    }

    /** No word of the server came, so the app does not say that the server refused the upload. */
    @Test fun aServiceThatIsNotThisApiIsNoServerAndNoCrash() {
        server.answersWithAPage = true
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_UNREACHABLE, failure.failure)
        assertEquals(0, opens)
        assertEquals("the API was never heard, so a wrong address ends the run soon", 2_000L + 5_000 + 15_000, now)
    }

    @Test fun cancellingKeepsTheSessionForALaterResume() {
        var calls = 0
        assertThrows(UploadCancelled::class.java) { run(cancelled = { server.chunksReceived >= 1 && ++calls > 0 }) }
        assertTrue(server.chunksReceived in 1..2)
        val check = run(sessions.last())
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(1, server.uploadsCreated)
    }

    // ----- Slice B3: the server closes an upload that got no chunk for a day, and it refuses with its numbers -----

    private val gib = 1024L * 1024 * 1024

    /** A run that stopped after the first chunk, as the app saves it: upload-1 with 4 MiB on the server. */
    private fun stoppedAfterOneChunk(): UploadSession {
        server.failChunk = 2
        assertThrows(UploadException::class.java) { run() }
        server.failChunk = null
        return sessions.last().also {
            assertEquals("upload-1", it.uploadId)
            assertEquals(4L * 1024 * 1024, it.sentBytes)
            sessions.clear()
        }
    }

    /** The sweep closed the saved upload (ABORTED), so the next run opens a new one and sends from byte 0. */
    @Test fun anAbortedUploadStartsAgainFromZero() {
        val saved = stoppedAfterOneChunk()
        server.status = "ABORTED"
        val check = run(saved)
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(2, server.uploadsCreated)
        assertEquals("upload-2", sessions.last().uploadId)
        assertEquals("the same match, under the same id", listOf(saved.serverMatchId), server.matchIds)
        assertEquals(saved.serverMatchId, sessions.last().serverMatchId)
    }

    /**
     * The offset of a closed upload names bytes the sweep deleted. The phone forgets it before it asks for a
     * new upload, so a refusal of that request leaves no "the server holds 4 MB" behind (Status, upload_kept).
     */
    @Test fun anAbortedUploadForgetsItsOldOffsetBeforeItAsksForANewOne() {
        val saved = stoppedAfterOneChunk()
        server.status = "ABORTED"
        server.refuseUpload = Triple(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", 8 * gib).put("limitBytes", 8 * gib))
        val failure = assertThrows(UploadException::class.java) { run(saved) }
        assertEquals("QUOTA_EXCEEDED", failure.serverCode)
        val last = sessions.last()
        assertNull(last.uploadId)
        assertEquals(0L, last.sentBytes)
        assertEquals("the match and the file's digest stay", saved.serverMatchId to saved.sha256, last.serverMatchId to last.sha256)
    }

    /** The sweep closed the upload between the status read and a chunk: one round of the loop opens a new upload. */
    @Test fun aChunkThatFindsTheUploadClosedStartsAgainFromZeroOnce() {
        server.closeAtChunks = setOf(2)
        val check = run()
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(2, server.uploadsCreated)
        assertEquals("chunk 1, the refused chunk 2, then the three chunks of the new upload", 5, server.chunksReceived)
        val reset = sessions.indexOfFirst { it.uploadId == null && it.sentBytes == 0L && it.serverMatchId != null && it.sha256 != null }
        assertTrue("the phone forgot the closed upload before it opened the new one", reset in 0 until sessions.indexOfFirst { it.uploadId == "upload-2" })
    }

    @Test fun aCompleteThatFindsTheUploadClosedStartsAgainFromZeroOnce() {
        server.closedCompletes = 1
        val check = run()
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(2, server.uploadsCreated)
        assertEquals(6, server.chunksReceived)
        assertEquals("upload-2", sessions.last().uploadId)
    }

    // ----- A match that another phone of the account deleted -----

    /** The refusal ends the run at whatever step it meets the deletion, and nothing opens the match again by itself. */
    private fun assertEndsWithout(code: String, uploads: Int, run: () -> Unit) {
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED to code, failure.failure to failure.serverCode)
        assertEquals("no match was created again", emptyList<String>(), server.matchIds)
        assertEquals("and no upload", uploads, server.uploadsCreated)
    }

    @Test fun anUploadThatIsGoneEndsTheRunAtTheQuestionTheChunkAndTheEnd() {
        val saved = stoppedAfterOneChunk()
        server.deleteElsewhere()
        assertEndsWithout("UPLOAD_NOT_FOUND", 1) { run(saved) }

        var chunks = 0
        server.before = { if ("/chunks" in it && ++chunks == 2) server.deleteElsewhere() }
        assertEndsWithout("UPLOAD_NOT_FOUND", 2) { run() }

        server.before = { if (it.endsWith("/complete")) server.deleteElsewhere() }
        assertEndsWithout("UPLOAD_NOT_FOUND", 3) { run() }
    }

    /** A quota refusal leaves the match on the server without an upload. Its deletion is a fact the next run has to ask for. */
    @Test fun aMatchTheServerOnceHeldIsAskedForBeforeTheRunOpensItAgain() {
        server.refuseUpload = Triple(409, "QUOTA_EXCEEDED", JSONObject())
        assertThrows(UploadException::class.java) { run() }
        val refused = sessions.last()
        assertEquals("the server has the match and no upload", true to null, refused.matchConfirmed to refused.uploadId)
        server.deleteElsewhere()
        server.requests.clear()
        assertEndsWithout("MATCH_NOT_FOUND", 0) { run(refused) }
        assertEquals("GET /matches/${refused.serverMatchId}", server.requests.last())

        // The person taps after they read it: the phone no longer counts on the match, and the run opens it.
        server.refuseUpload = null
        assertEquals(VideoCheck.READY, run(refused.copy(matchConfirmed = false)).status)
        assertEquals(listOf(refused.serverMatchId), server.matchIds)

        // A match that is still there gets its upload, and a page in the server's place says nothing about it.
        val other = FakeServer()
        other.use {
            it.refuseUpload = Triple(409, "QUOTA_EXCEEDED", JSONObject())
            assertThrows(UploadException::class.java) { run(api = ApiClient(it.baseUrl)) }
            it.refuseUpload = null
            var pages = 2
            it.foreignAnswer = { request -> if (request.startsWith("GET /matches/") && pages-- > 0) MockResponse().setResponseCode(404).setBody("<html>no page</html>") else null }
            assertEquals(VideoCheck.READY, run(sessions.last(), api = ApiClient(it.baseUrl)).status)
            assertEquals(1 to 1, it.matchesCreated to it.uploadsCreated)
        }
    }

    @Test fun anUploadTheSweepClosedNeedsNoQuestionAboutItsMatch() {
        val saved = stoppedAfterOneChunk()
        server.status = "ABORTED"
        server.requests.clear()
        run(saved)
        assertTrue(server.requests.none { it.startsWith("GET /matches/") })
    }

    @Test fun aSecondClosedUploadInOneRunIsARefusal() {
        server.closeAtChunks = setOf(1, 2)
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED, failure.failure)
        assertEquals("UPLOAD_CLOSED", failure.serverCode)
        assertEquals("one new upload, not a loop", 2, server.uploadsCreated)
    }

    /** The view model words a quota refusal with the server's own numbers, so the engine hands them over untouched. */
    @Test fun aQuotaRefusalKeepsTheServersNumbers() {
        server.refuseUpload = Triple(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", 6 * gib).put("limitBytes", 8 * gib))
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED, failure.failure)
        assertEquals("QUOTA_EXCEEDED", failure.serverCode)
        val details = (failure.cause as ApiException).details
        assertEquals("PERSONAL", details.getString("scope"))
        assertEquals(6 * gib, details.getLong("usedBytes"))
        assertEquals(8 * gib, details.getLong("limitBytes"))
        assertEquals(0, server.chunksReceived)
        assertNull(sessions.last().uploadId)
    }

    /** A chunk that would fill the server's disk is not written: the phone keeps the offset the server confirmed last and goes on from there later. */
    @Test fun aStorageFullChunkKeepsTheLastConfirmedOffset() {
        server.storageFullAtChunk = 2
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED, failure.failure)
        assertEquals("STORAGE_FULL", failure.serverCode)
        assertEquals(10 * gib, (failure.cause as ApiException).details.getLong("floorBytes"))
        assertEquals(4L * 1024 * 1024, sessions.last().sentBytes)
        assertEquals("upload-1", sessions.last().uploadId)

        server.storageFullAtChunk = null
        val check = run(sessions.last())
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(1, server.uploadsCreated)
    }

    /** A 403 is no "upload gone": the saved upload stays saved, and nothing opens a second one. */
    @Test fun aMatchThisAccountCanNotSeeIsARefusalAndTheSavedUploadStays() {
        val saved = stoppedAfterOneChunk()
        server.notAMember = true
        val failure = assertThrows(UploadException::class.java) { run(saved) }
        assertEquals(UploadFailure.SERVER_REFUSED, failure.failure)
        assertEquals("NOT_A_MEMBER", failure.serverCode)
        assertTrue(sessions.all { it.uploadId == "upload-1" && it.sentBytes == saved.sentBytes })
        assertEquals(1, server.uploadsCreated)
    }

    @Test fun aSourceThatShrankIsNotUploaded() {
        val short = VideoBytes(data.size.toLong()) { ByteArrayInputStream(data, 0, 1000) }
        val failure = assertThrows(UploadException::class.java) {
            UploadEngine(ApiClient(server.baseUrl)).run(UploadSession(), MatchInfo("A Takımı", "B Takımı"), "video.mp4", "video/mp4", short, {}, { _, _, _ -> }, { false })
        }
        assertEquals(UploadFailure.SOURCE_UNREADABLE, failure.failure)
        assertEquals(0, server.uploadsCreated)
    }

    // ----- A lost connection does not end an upload -----

    private val mib = 1024L * 1024

    private fun chunk(offset: Long) = "PUT /uploads/upload-1/chunks?offset=$offset"
    private val isChunk = { request: String -> "/chunks" in request }
    /** Says yes to the first [times] requests that [match]. */
    private fun first(times: Int, match: (String) -> Boolean): (String) -> Boolean {
        var left = times
        return { request -> match(request) && left-- > 0 }
    }

    @Test fun aLostChunkIsSentAgainFromTheOffsetTheServerNames() {
        server.offline = first(1) { it == chunk(4 * mib) }
        val check = run()
        assertEquals(VideoCheck.READY, check.status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals("one match and one upload session in total", 1 to 1, server.matchesCreated to server.uploadsCreated)
        assertEquals(2_000L, now)
        val lost = server.requests.indexOf(chunk(4 * mib))
        assertEquals("the server names its offset before more bytes go", listOf("GET /uploads/upload-1", chunk(4 * mib)), server.requests.subList(lost + 1, lost + 3))
    }

    @Test fun aChunkTheServerStoredGoesOutOnceAlsoWhenItsAnswerIsLost() {
        server.loseAnswer = first(1) { it == chunk(4 * mib) }
        run()
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(listOf(0L, 4 * mib, 8 * mib).map(::chunk), server.requests.filter(isChunk))
    }

    @Test fun theWaitsGrowToAMinuteAndEveryStepThatGoesThroughStartsThemAgain() {
        val tries = mutableListOf<Long>()
        // The line is gone for five minutes at the second chunk, and once more for a moment at the third.
        val onceMore = first(1) { it == chunk(8 * mib) }
        server.offline = { request ->
            val gone = (server.stored.size() == (4 * mib).toInt() && now < 300_000) || onceMore(request)
            if (gone || isChunk(request)) tries += now
            gone
        }
        run()
        assertArrayEquals(data, server.stored.toByteArray())
        val seconds = tries.map { it / 1_000 }.distinct()
        assertEquals(listOf(0L, 2L, 7L, 22L, 52L, 112L, 172L, 232L, 292L, 352L, 354L), seconds)
    }

    @Test fun theEngineSaysHowLongNoStepWentThrough() {
        // The server answers every question for its offset, and no chunk gets through for twelve minutes.
        server.offline = { isChunk(it) && server.stored.size() == (4 * mib).toInt() && now < 720_000 }
        run()
        assertEquals(Triple(0L, true, 0L), connection.first())
        // An answer in between says that the server is there, and the time goes on.
        assertEquals(Triple(2_000L, false, 2_000L), connection[1])
        assertEquals(Triple(2_000L, true, 2_000L), connection[2])
        assertTrue(connection.any { (_, lost, since) -> lost && since >= 600_000 })
        assertEquals("the chunk went through", Triple(now, false, 0L), connection.last())
        assertTrue(connection.dropLast(1).drop(1).all { it.third > 0 })
    }

    @Test fun aConnectionThatIsLostAfterTheDigestDoesNotMakeThePhoneReadTheFileAgain() {
        server.offline = { it != "GET /health" && now < 100_000 }
        run()
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals("once for the digest and once to send", 2, opens)
        assertEquals(1, server.matchesCreated)
    }

    @Test fun anUploadWhoseOpeningAnswerIsLostGoesOnWithOneMatch() {
        server.loseAnswer = first(1) { it.endsWith("/uploads") }
        run()
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(1, server.matchesCreated)
    }

    @Test fun aServerThatComesUpLaterGetsTheUploadThatWaitedForIt() {
        server.offline = { now < 30_000 }
        assertEquals(VideoCheck.READY, run().status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(listOf(UploadPhase.CONNECTING, UploadPhase.HASHING, UploadPhase.SENDING, UploadPhase.VERIFYING), phases)
    }

    @Test fun aPauseEndsTheWaitAtOnceAndTheNextRunGoesOnFromThere() {
        server.offline = { server.stored.size() == (4 * mib).toInt() }
        var pausedAt = 0L
        assertThrows(UploadCancelled::class.java) { run(cancelled = { (now >= 60_000).also { if (it && pausedAt == 0L) pausedAt = now } }) }
        assertTrue("in the middle of a wait of a minute", now - 60_000 <= 250)
        assertEquals(4 * mib, sessions.last().sentBytes)

        server.offline = { false }
        assertEquals(VideoCheck.READY, run(sessions.last()).status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(3, server.chunksReceived)
    }

    @Test fun aRefusalAfterALostConnectionIsStillARefusal() {
        val saved = stoppedAfterOneChunk()
        now = 0
        server.offline = { now < 5_000 }
        server.notAMember = true
        val failure = assertThrows(UploadException::class.java) { run(saved) }
        assertEquals(UploadFailure.SERVER_REFUSED to "NOT_A_MEMBER", failure.failure to failure.serverCode)
        assertEquals("the refusal is not asked for twice", 7_000L, now)
    }

    @Test fun aFileThatGoesWhileTheConnectionIsLostEndsTheUpload() {
        server.offline = first(1) { it == chunk(4 * mib) }
        var gone = false
        onTime = { gone = true }
        val source = VideoBytes(data.size.toLong()) { if (gone) throw java.io.FileNotFoundException("gone") else ByteArrayInputStream(data) }
        val failure = assertThrows(UploadException::class.java) { run(source = source) }
        assertEquals(UploadFailure.SOURCE_UNREADABLE, failure.failure)
        assertEquals(2_000L, now)
    }

    @Test fun anAddressThePhoneCanNotReadEndsTheUploadAtOnce() {
        val failure = assertThrows(UploadException::class.java) { run(api = ApiClient("")) }
        assertEquals(UploadFailure.SERVER_UNREACHABLE, failure.failure)
        assertEquals(0L, now)
        assertTrue(connection.isEmpty())
    }

    // The last step: the server reads the whole file, which can take minutes.

    private val isComplete = { request: String -> request.endsWith("/complete") }

    @Test fun aCheckThatEndedWhileTheConnectionWasLostGivesItsResult() {
        server.loseAnswer = first(1, isComplete)
        assertEquals("video-1", run().videoId)
        assertEquals("the server checked the file once", 1, server.requests.count(isComplete))
        assertEquals(3, server.chunksReceived)
    }

    @Test fun aCheckThatStillRunsAfterALostConnectionIsWaitedFor() {
        // The phone loses the answer at the start of a check that takes four minutes.
        server.loseAnswer = first(1, isComplete)
        server.stillChecking = { now < 240_000 }
        assertEquals(VideoCheck.READY, run().status)
        assertTrue(now in 240_000L..245_000L)
        assertEquals("no byte goes out twice", 3, server.chunksReceived)
    }

    @Test fun aServerThatRestartsDuringTheCheckIsAskedForItAgain() {
        // The check began, the server went down for twenty seconds, and the new one lets go of the old check.
        server.stillChecking = { now == 0L }
        server.loseAnswer = first(1, isComplete)
        server.offline = { now in 1L until 20_000L }
        assertEquals(VideoCheck.READY, run().status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(3 to 1, server.chunksReceived to server.uploadsCreated)
        assertTrue(connection.any { it.second })
    }

    @Test fun aPauseEndsTheWaitForACheck() {
        server.stillChecking = { true }
        assertThrows(UploadCancelled::class.java) { run(cancelled = { now >= 10_000 }) }
        assertTrue(now <= 10_250)
    }

    // An answer with a 5xx: whose word is it?

    @Test fun aGatewayThatCanNotReachTheServerIsALostConnection() {
        listOf(502, 503, 504).forEach { status ->
            now = 0
            connection.clear()
            server.plainAnswer = { request -> status.takeIf { isChunk(request) && now < 600_000 } }
            assertEquals(VideoCheck.READY, run().status)
            assertTrue("$status", now >= 600_000 && connection.any { it.second })
        }
    }

    @Test fun aServerThatBreaksAtAStepIsAskedAFewTimesMoreAndNobodyCallsTheConnectionLost() {
        var broken = 3
        server.plainAnswer = { request -> 500.takeIf { request == chunk(4 * mib) && broken-- > 0 } }
        assertEquals(VideoCheck.READY, run().status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(2_000L + 5_000 + 15_000, now)
        assertTrue(connection.isEmpty())
    }

    @Test fun aServerThatKeepsBreakingAtTheCheckEndsTheRunInsteadOfReadingTheFileForEver() {
        server.plainAnswer = { request -> 500.takeIf { isComplete(request) } }
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED to "HTTP_500", failure.failure to failure.serverCode)
        assertEquals(4, server.requests.count(isComplete))
        assertEquals("the server keeps what it has", data.size.toLong(), sessions.last().sentBytes)
    }

    /** A 5xx with the API's envelope is a refusal like any other. */
    @Test fun anErrorTheApiNamesIsNotAskedForAgain() {
        server.failChunk = 2
        assertThrows(UploadException::class.java) { run() }
        assertEquals(0L, now)
        assertEquals(2, server.chunksReceived)
    }

    /** The server is busy or closes its doors and says so itself. A gateway's 503 has no envelope. */
    @Test fun aBusyServerThatNamesItsReasonIsARefusal() {
        server.refuseUpload = Triple(503, "SERVER_BUSY", JSONObject())
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED to "SERVER_BUSY", failure.failure to failure.serverCode)
        assertEquals(0L, now)
        assertTrue(connection.isEmpty())
    }

    // An answer that no route of this API gives: a captive portal or a gateway speaks while the server is out of reach.

    private fun page(status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "text/html").setBody("<html>Sign in to this network</html>")
    private val portals = mapOf(
        "a page" to { page() }, "an empty answer" to { MockResponse() }, "a 404 of its own" to { page(404) }, "a 511" to { page(511) },
        "a redirect" to { MockResponse().setResponseCode(302).setHeader("Location", "http://portal.example/login") },
    )

    @Test fun aPortalThatAnswersForTheServerIsALostConnectionAtEveryStep() {
        val steps = mapOf<String, (FakeServer, String) -> Boolean>(
            "the opening" to { _, request -> request != "GET /health" },
            "the second chunk and all that follows it" to { server, _ -> server.stored.size() == (4 * mib).toInt() },
            "the check" to { server, _ -> server.stored.size() == data.size },
        )
        portals.forEach { (name, answer) ->
            steps.forEach { (step, reached) ->
                now = 0
                connection.clear()
                FakeServer().use { behind ->
                    behind.foreignAnswer = { request -> if (now < 600_000 && reached(behind, request)) answer() else null }
                    assertEquals("$name at $step", VideoCheck.READY, run(api = ApiClient(behind.baseUrl)).status)
                    assertArrayEquals(data, behind.stored.toByteArray())
                    assertEquals("$name at $step: one match and one upload", 1 to 1, behind.matchesCreated to behind.uploadsCreated)
                    assertEquals("$name at $step: no byte goes twice", 3, behind.chunksReceived)
                    assertTrue("$name at $step", now >= 600_000 && connection.any { it.second })
                }
            }
        }
    }

    /** The match request reads nothing from its answer. An empty page there must not pass for a match the server has. */
    @Test fun aMatchThatOnlyAPortalHeardOfIsCreatedAgain() {
        var portal = 1
        server.foreignAnswer = { request -> if (request.startsWith("PUT /matches/") && portal-- > 0) MockResponse() else null }
        assertEquals(VideoCheck.READY, run().status)
        assertEquals(1, server.matchesCreated)
        assertEquals(2_000L, now)
    }

    /** The opening of the upload reads three fields of its answer. A stranger's answer there has none of them. */
    @Test fun anUploadThatOnlyAPortalOpenedIsOpenedAgain() = portals.forEach { (name, answer) ->
        now = 0
        FakeServer().use { behind ->
            var portal = 1
            behind.foreignAnswer = { request -> if (request.endsWith("/uploads") && portal-- > 0) answer() else null }
            assertEquals(name, VideoCheck.READY, run(api = ApiClient(behind.baseUrl)).status)
            assertEquals("$name: one match and one upload", 1 to 1, behind.matchesCreated to behind.uploadsCreated)
            assertEquals(name, 2_000L, now)
        }
    }

    /** The login of the network runs out right after the server answered. A saved upload has nothing to save before its next question. */
    @Test fun aPortalRightAfterTheFirstAnswerIsWaitedFor() {
        val saved = stoppedAfterOneChunk()
        portals.forEach { (name, answer) ->
            now = 0
            connection.clear()
            server.foreignAnswer = { request -> if (request != "GET /health" && now < 600_000) answer() else null }
            assertEquals(name, VideoCheck.READY, run(saved).status)
            assertTrue(name, now >= 600_000 && connection.any { it.second })
        }
    }

    /** Something at the address says yes to everything. The server names the size of the videos it takes, in every version, and this does not. */
    @Test fun aYesThatIsNotTheServersEndsTheRunBeforeTheFileIsRead() {
        val another = { MockResponse().setHeader("Content-Type", "application/json").setBody("{\"status\": \"ok\"}") }
        (portals + mapOf("a 204" to { MockResponse().setResponseCode(204) }, "another API" to another)).forEach { (name, answer) ->
            now = 0
            server.foreignAnswer = { answer() }
            // Whoever takes the answer for the server waits without an end.
            val failure = assertThrows(name, UploadException::class.java) { run(cancelled = { check(now < 3_600_000) { "$name passed for the server" }; false }) }
            assertEquals(name, UploadFailure.SERVER_UNREACHABLE, failure.failure)
            assertEquals("$name: the file stays unread", 0, opens)
            assertEquals("$name: three tries more", 2_000L + 5_000 + 15_000, now)
        }
    }

    /** A gateway with a size limit of its own refuses the same chunk every time. */
    @Test fun aChunkAGatewayFindsTooLargeEndsTheRun() {
        server.foreignAnswer = { request -> if (isChunk(request)) page(413) else null }
        val failure = assertThrows(UploadException::class.java) { run() }
        assertEquals(UploadFailure.SERVER_REFUSED to "HTTP_413", failure.failure to failure.serverCode)
        assertEquals(4, server.requests.count(isChunk))
    }

    /** The answer names JSON, so it may be this API in another version. More waiting would not make the app understand it. */
    @Test fun anAnswerInJsonThatTheAppCanNotReadIsAskedForAFewTimesMore() {
        var strange = 3
        val other = { MockResponse().setHeader("Content-Type", "application/json").setBody("{\"ok\": true}") }
        server.foreignAnswer = { request -> if (request == chunk(4 * mib) && strange-- > 0) other() else null }
        assertEquals(VideoCheck.READY, run().status)
        assertEquals(2_000L + 5_000 + 15_000, now)
        assertTrue(connection.isEmpty())

        listOf("GET /uploads/upload-1", "POST /uploads/upload-1/complete", "GET /videos/video-1").forEach { request ->
            now = 0
            val saved = sessions.last()
            val asked = server.requests.size
            server.status = if (request.startsWith("GET /videos")) "COMPLETED" else "UPLOADING"
            server.foreignAnswer = { if (it == request) other() else null }
            val failure = assertThrows(request, UploadException::class.java) { run(saved) }
            assertEquals(request, UploadFailure.SERVER_REFUSED to "UNEXPECTED_ANSWER", failure.failure to failure.serverCode)
            assertEquals(request, 4, server.requests.drop(asked).count { it == request })
        }
    }

    /** A server that lost bytes is asked again after ever longer waits, and the time without a step goes on. */
    @Test fun anOffsetTheServerMovedBackIsNoStepForward() {
        val tries = mutableListOf<Long>()
        server.offline = { request ->
            val gone = isChunk(request) && now < 20_000 && (tries.isNotEmpty() || server.stored.size() > 0)
            if (gone) {
                tries += now
                server.stored.reset()
            }
            gone
        }
        assertEquals(VideoCheck.READY, run().status)
        assertArrayEquals(data, server.stored.toByteArray())
        assertEquals(listOf(0L, 2_000L, 7_000L), tries)
        assertTrue("the wait counts from the first loss", connection.any { (_, lost, since) -> lost && since == 7_000L })
    }

    /** A line that is slow and still moves. The whole chunk takes longer than the time a standing one gets. */
    @Test fun aSlowBodyThatKeepsMovingArrives() {
        val size = 4 * 1024 * 1024
        java.net.ServerSocket().use { slow ->
            slow.receiveBufferSize = 4096
            slow.bind(java.net.InetSocketAddress("127.0.0.1", 0))
            thread {
                slow.accept().use { line ->
                    val input = line.getInputStream()
                    var head = ""
                    while (!head.endsWith("\r\n\r\n")) head += input.read().toChar()
                    var left = size
                    while (left > 0) {
                        left -= input.readNBytes(minOf(left, size / 40)).size
                        Thread.sleep(50)
                    }
                    val answer = "{\"nextOffset\": $size}"
                    line.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${answer.length}\r\n\r\n$answer".toByteArray()); flush() }
                }
            }
            val api = ApiClient("http://127.0.0.1:${slow.localPort}/v1", writeStallMs = 700)
            val started = System.nanoTime()
            assertEquals(size.toLong(), api.putChunk("upload-1", 0, ByteArray(size), size))
            assertTrue("the line was slow enough to tell", (System.nanoTime() - started) / 1_000_000 > 1_400)
        }
    }

    /** A router that lost its own line takes no byte and breaks no connection either. */
    @Test fun aBodyThatStandsStillIsALostConnection() {
        java.net.ServerSocket().use { deaf ->
            deaf.receiveBufferSize = 4096
            deaf.bind(java.net.InetSocketAddress("127.0.0.1", 0))
            val api = ApiClient("http://127.0.0.1:${deaf.localPort}/v1", writeStallMs = 300)
            val started = System.nanoTime()
            val error = assertThrows(java.io.IOException::class.java) { api.putChunk("upload-1", 0, ByteArray(4 * 1024 * 1024), 4 * 1024 * 1024) }
            assertTrue("$error", error !is ApiException && error !is RequestNotSent)
            assertTrue("long before TCP gives up", (System.nanoTime() - started) / 1_000_000 < 10_000)
        }
    }
}
