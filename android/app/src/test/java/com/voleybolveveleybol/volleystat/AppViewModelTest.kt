package com.voleybolveveleybol.volleystat

import android.app.Application
import android.content.pm.ProviderInfo
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.data.CopyMark
import com.voleybolveveleybol.volleystat.data.CopyResult
import com.voleybolveveleybol.volleystat.data.HalfFile
import com.voleybolveveleybol.volleystat.data.PhoneCopy
import com.voleybolveveleybol.volleystat.data.StandInGallery
import com.voleybolveveleybol.volleystat.data.StandInStorage
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchPart
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.SetPoint
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.status
import com.voleybolveveleybol.volleystat.ui.SlowGallery
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The view model against a scripted stand-in server: what it does with slow, lost and refused
 * answers. The analysis cases were defects an independent review found in version 0.4.0; the
 * removal cases keep the app from forgetting a match the server still holds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppViewModelTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val server = MockWebServer()
    /** "METHOD path" of every request, in the order the server saw them. */
    private val requests = CopyOnWriteArrayList<String>()
    private val script = ConcurrentHashMap<String, (RecordedRequest) -> MockResponse>()
    /** Answers for addresses that carry an id the phone chose itself. */
    private val patterns = CopyOnWriteArrayList<Pair<Regex, (RecordedRequest) -> MockResponse>>()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.requestUrl!!.encodedPath.removePrefix("/v1")}"
                requests += key
                val answer = script[key] ?: patterns.firstOrNull { it.first.matches(key) }?.second
                return answer?.invoke(request) ?: refuse(404, "NOT_FOUND")
            }
        }
        server.start()
    }

    @After fun stop() = server.shutdown()

    private fun on(request: String, answer: (RecordedRequest) -> MockResponse) { script[request] = answer }
    private fun onMatching(request: String, answer: (RecordedRequest) -> MockResponse) { patterns += Regex(request) to answer }
    private fun ok(json: JSONObject) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json.toString())
    private fun refuse(status: Int, code: String) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put("error", JSONObject().put("code", code).put("message", code).put("details", JSONObject())).toString())

    private fun job(id: String, video: String, state: String, open: Int = 2) = JSONObject().put("id", id).put("videoId", video).put("state", state)
        .put("analyzer", JSONObject().put("id", "demo").put("kind", "MOCK")).put("mock", true)
        .put("counts", JSONObject().put("rallies", 2).put("reviewOpen", open).put("reviewTotal", 2))

    private fun card(id: String, sequence: Int, answer: String? = null) = JSONObject().put("id", id).put("rallyId", "rally-$id").put("rallySequence", sequence)
        .put("questionType", "RALLY_WINNER").put("scope", "SCORE").put("clipStartMs", 1000).put("clipEndMs", 5000)
        .put("options", JSONArray(listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE")))
        .put("status", if (answer == null) "OPEN" else "ANSWERED").put("answer", answer ?: JSONObject.NULL).put("version", if (answer == null) 1 else 2)

    private fun deck(vararg cards: JSONObject) = JSONObject().put("cards", JSONArray(cards.toList()))
        .put("position", JSONObject().put("answered", cards.count { it.getString("status") != "OPEN" }).put("total", cards.size))

    private fun rally(id: String, sequence: Int, startMs: Long, endMs: Long, status: String = "PROPOSED") = JSONObject().put("id", id)
        .put("sequence", sequence).put("startMs", startMs).put("endMs", endMs).put("origin", "ANALYZER").put("status", status)
        .put("proposedWinner", "UNKNOWN").put("winner", JSONObject.NULL).put("scoreAfter", JSONObject.NULL)

    private fun rulesJson(rules: MatchRules) = JSONObject().put("setsToWin", rules.setsToWin).put("setTarget", rules.setTarget)
        .put("decidingSetTarget", rules.decidingSetTarget).put("winBy", 2).put("decidingSetNumber", rules.decidingSetNumber)

    private fun rallies(version: Int, vararg list: JSONObject, confirmed: Boolean = false, rules: MatchRules = MatchRules.FIVB) = JSONObject()
        .put("rallies", JSONArray(list.toList())).put("rallyListVersion", version).put("listConfirmed", confirmed)
        .put("videoDurationMs", 60_000).put("matches", JSONArray()).put("rules", rulesJson(rules))

    private fun unknownTeam() = JSONObject().apply {
        listOf("points", "attackPoints", "blockPoints", "aces", "opponentErrors").forEach { put(it, JSONObject().put("value", JSONObject.NULL).put("status", "UNKNOWN")) }
    }

    /** A report of nothing decided yet, with [rules] as the server sent them (or none). */
    private fun report(rules: JSONObject?) = JSONObject().put("matchId", "server-A").put("jobId", "J").put("revision", 1)
        .put("analyzer", JSONObject().put("id", "demo").put("version", "0.1").put("kind", "MOCK")).put("mock", true)
        .put("rallyList", JSONObject().put("confirmed", false).put("confirmedAt", JSONObject.NULL).put("corrections", 0))
        .put("verificationStatus", "DRAFT")
        .put("rallies", JSONObject().put("proposed", 2).put("total", 2).put("userCreated", 0).put("verified", 0).put("rejected", 0).put("unresolved", 0).put("open", 2))
        .put("ralliesMayBeMissing", true).putOpt("rules", rules)
        .put("score", JSONObject().put("status", "UNKNOWN").put("matches", JSONArray()).put("stoppedAtRally", 1).put("unplacedRallies", 2))
        .put("teams", JSONObject().put("home", unknownTeam()).put("away", unknownTeam())).put("players", JSONArray())
        .put("unattributed", JSONObject().put("home", JSONObject.NULL).put("away", JSONObject.NULL)).put("coverage", JSONArray())

    private fun corrected(job: JSONObject, vararg affected: JSONObject) = JSONObject().put("correctionId", "correction-1")
        .put("affected", JSONArray(affected.toList())).put("removed", JSONArray()).put("job", job).put("reportRevision", 5)

    /** A view model that follows job J of match A and has read its rally list, which the test can then change. */
    private fun withRallyList(job: JSONObject = job("J", "video-A", "NEEDS_REVIEW"), list: () -> JSONObject): AppViewModel {
        on("GET /videos/video-A/analyses/latest") { ok(job) }
        on("GET /analyses/J/rallies") { ok(list()) }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1), card("c2", 2), card("c3", 3))) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadRallies("A")
        await("the rally list") { vm.analysis.value.rallies != null }
        requests.clear()
        return vm
    }

    private fun video(path: String) = LocalVideo(path, VideoSource.CAMERA, File(path).name, 10, "video/mp4", null, null, null, null)

    /** A match whose file the server accepted as video-<id>. */
    private fun accepted(id: String) = MatchRecord(
        id, "Ev $id", "Misafir $id", 1L, video("/none/$id.mp4"),
        session = UploadSession("sha", "server-$id", "upload-$id", 10),
        check = VideoCheck("video-$id", VideoCheck.READY, null, null, null, null, null, null, emptyList()),
    )

    /** A view model of a phone where an account is signed in and holds [stored]. */
    private fun viewModel(stored: StoredState): AppViewModel {
        TestAccounts.seed(context, stored)
        return AppViewModel(context).also { it.baseUrlOverride = server.url("/v1").toString() }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for: $what" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /** Lets answers that are already on their way arrive. */
    private fun settle() = repeat(40) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(15)
    }

    @Test fun cardsThatArriveLateForAnotherMatchNeverReachTheOpenMatch() {
        val releaseA = CountDownLatch(1)
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /videos/video-B/analyses/latest") { ok(job("jB", "video-B", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") { releaseA.await(8, TimeUnit.SECONDS); ok(deck(card("A1", 1), card("A2", 2))) }
        on("GET /analyses/jB/review-cards") { ok(deck(card("B1", 1))) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"), accepted("B"))))

        vm.watchAnalysis("A", startIfMissing = false)
        await("the job of A") { vm.analysis.value.job?.id == "jA" }
        vm.loadReview()
        await("the request for the cards of A") { "GET /analyses/jA/review-cards" in requests }

        vm.watchAnalysis("B", startIfMissing = false)
        await("the job of B") { vm.analysis.value.job?.id == "jB" }
        vm.loadReview()
        await("the cards of B") { vm.analysis.value.deck != null }

        releaseA.countDown()
        settle()
        assertEquals("B", vm.analysis.value.matchId)
        assertEquals(listOf("B1"), vm.analysis.value.deck!!.cards.map { it.id })
    }

    private fun detailCard(id: String, rally: String, sequence: Int, type: String, answer: String? = null) = card(id, sequence, answer).put("rallyId", "rally-$rally")
        .put("questionType", type).put("scope", "DETAIL").put("options", JSONArray(if (type == "SCORER") listOf("JERSEY:7", "UNKNOWN_PLAYER") else listOf("ATTACK", "UNSURE")))

    @Test fun theAnswerAboutTheDetailQuestionsIsKeptForTheAccountAndAsksTheServerForTheirCards() {
        val scopes = CopyOnWriteArrayList<String?>()
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") { request ->
            val scope = request.requestUrl!!.queryParameter("scope").also { scopes += it }
            ok(if (scope == "ALL") deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION"), card("A2", 2)) else deck(card("A1", 1, "HOME"), card("A2", 2)))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        assertNull("nobody asked this account yet", vm.state.value.detailQuestions)
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        assertEquals("A2", vm.analysis.value.card!!.id)

        vm.setDetailQuestions(true)
        await("the cards with their details") { vm.analysis.value.deck!!.cards.size == 3 }
        assertEquals("the person stays on the card the question stood in front of", "A2", vm.analysis.value.card!!.id)
        assertEquals(listOf("SCORE", "ALL"), scopes.toList())

        // The next start of the app reads the answer and asks for the details from the first card on.
        val next = AppViewModel(context).also { it.baseUrlOverride = server.url("/v1").toString() }
        assertEquals(true, next.state.value.detailQuestions)
        next.watchAnalysis("A", startIfMissing = false)
        await("the job again") { next.analysis.value.job != null }
        next.loadReview()
        await("the cards again") { next.analysis.value.deck != null }
        assertEquals("A1t", next.analysis.value.card!!.id)
        assertEquals("ALL", scopes.last())
    }

    @Test fun withoutCardsTheSwitchAsksTheServerForNothing() {
        // The report carries the switch too, and there the review may never open.
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        requests.clear()
        vm.setDetailQuestions(true)
        settle()
        assertEquals(true, vm.state.value.detailQuestions)
        assertFalse(requests.any { it.endsWith("/review-cards") })
    }

    @Test fun cardsAskedForBeforeTheSwitchDoNotReplaceTheCardsAskedForAfterIt() {
        val slow = CountDownLatch(1)
        var reads = 0
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") { request ->
            // The second read asks for the winners alone and answers last.
            if (++reads == 2) slow.await(8, TimeUnit.SECONDS)
            ok(if (request.requestUrl!!.queryParameter("scope") == "ALL") deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION")) else deck(card("A1", 1, "HOME")))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.loadReview(keepCursor = true)
        await("the slow read") { reads == 2 }
        vm.setDetailQuestions(true)
        await("the cards with their details") { vm.analysis.value.deck!!.cards.size == 2 }
        slow.countDown()
        settle()
        assertEquals(listOf("A1", "A1t"), vm.analysis.value.deck!!.cards.map { it.id })
    }

    @Test fun theReviewOpensOnTheRallyThatStopsTheScoreWhetherItWasSkippedOrLeftUnsure() {
        var cards = deck(card("A1", 1, "NOT_A_RALLY"), card("A2", 2, "UNSURE"), card("A3", 3))
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") { ok(cards) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }

        // Without the stop the first open card comes up, which is rally 3. The score stops one rally earlier.
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        assertEquals("A3", vm.analysis.value.card!!.id)
        vm.loadReview(atScoreStop = true)
        await("the rally that stops the score") { vm.analysis.value.card?.id == "A2" }

        // Somebody answered it on another phone meanwhile. Nothing stops the score but rally 3 now.
        cards = deck(card("A1", 1, "NOT_A_RALLY"), card("A2", 2, "HOME"), card("A3", 3))
        vm.loadReview(atScoreStop = true)
        await("the rally that stops it now") { vm.analysis.value.card?.id == "A3" }
        cards = deck(card("A1", 1, "NOT_A_RALLY"), card("A2", 2, "HOME"), card("A3", 3, "AWAY"))
        vm.loadReview(atScoreStop = true)
        await("the end of the cards") { vm.analysis.value.card == null }
        assertEquals(3, vm.analysis.value.cursor)
    }

    /** A view model that follows job jA of match A and has read its cards. [cards] answers every read with its number, from 1 on. */
    private fun reviewing(cards: (read: Int, request: RecordedRequest) -> MockResponse): AppViewModel {
        val reads = AtomicInteger()
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") { cards(reads.incrementAndGet(), it) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadReview()
        await("the first cards") { vm.analysis.value.deck != null }
        return vm
    }

    private fun decided() = ok(JSONObject().put("job", job("jA", "video-A", "NEEDS_REVIEW", open = 1)))

    @Test fun cardsThatLeftTheServerBeforeADecisionDoNotBringTheOldQuestionBack() {
        // The choice of the detail questions reads the cards again while the first one can already be answered.
        listOf(200, 500).forEach { late ->
            val slow = CountDownLatch(1)
            val old = AtomicInteger()
            on("POST /review-cards/A1/decisions") { decided() }
            val vm = reviewing { read, _ ->
                when (read) {
                    1 -> ok(deck(card("A1", 1), card("A2", 2)))
                    2 -> {
                        old.incrementAndGet()
                        slow.await(8, TimeUnit.SECONDS)
                        if (late == 200) ok(deck(card("A1", 1), card("A2", 2))) else refuse(late, "INTERNAL")
                    }
                    else -> ok(deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION"), card("A2", 2)))
                }
            }
            vm.setDetailQuestions(true)
            await("the slow read") { old.get() == 1 }
            vm.answerReview("HOME")
            await("the question after it") { vm.analysis.value.card?.id == "A1t" }
            slow.countDown()
            settle()
            assertEquals("the old answer was a $late", "A1t", vm.analysis.value.card?.id)
            assertNull("nothing is wrong with the cards on the screen", vm.analysis.value.reviewProblem)
        }
    }

    @Test fun aReadFromBeforeADecisionThatFailsSaysNothingWhileTheCardsAfterItAreOnTheirWay() {
        val old = CountDownLatch(1)
        val afterTheAnswer = CountDownLatch(1)
        val reads = AtomicInteger()
        on("POST /review-cards/A1/decisions") { decided() }
        val vm = reviewing { read, _ ->
            reads.set(read)
            if (read == 2) old.await(8, TimeUnit.SECONDS)
            if (read == 3) afterTheAnswer.await(8, TimeUnit.SECONDS)
            when (read) {
                1 -> ok(deck(card("A1", 1), card("A2", 2)))
                2 -> refuse(500, "INTERNAL")
                else -> ok(deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION"), card("A2", 2)))
            }
        }
        vm.setDetailQuestions(true)
        await("the slow read") { reads.get() == 2 }
        vm.answerReview("HOME")
        await("the read after the answer") { reads.get() == 3 }
        old.countDown()
        settle()
        assertNull("the cards of now are still on their way", vm.analysis.value.reviewProblem)
        assertTrue(vm.analysis.value.readingCards)
        afterTheAnswer.countDown()
        await("the question after it") { vm.analysis.value.card?.id == "A1t" }
        assertNull(vm.analysis.value.reviewProblem)
    }

    @Test fun theCardsOfAnAnswerThatComeLateLeaveThePersonOnTheCardTheyWentTo() {
        val afterTheAnswer = CountDownLatch(1)
        val reads = AtomicInteger()
        on("POST /review-cards/A1/decisions") { decided() }
        val vm = reviewing { read, _ ->
            reads.set(read)
            if (read == 2) afterTheAnswer.await(8, TimeUnit.SECONDS)
            ok(if (read == 1) deck(card("A1", 1), card("A2", 2), card("A3", 3)) else deck(card("A1", 1, "HOME"), card("A2", 2), card("A3", 3)))
        }
        vm.answerReview("HOME")
        await("the read after the answer") { reads.get() == 2 }
        // The person goes back and opens the review on rally 3. Its cards come first.
        vm.loadReview(atRally = "rally-A3", screen = "second")
        await("rally 3") { vm.analysis.value.card?.id == "A3" }
        assertTrue("the answer is still on its way", vm.analysis.value.saving)
        afterTheAnswer.countDown()
        await("the end of the answer") { !vm.analysis.value.saving }
        assertEquals("the question after rally 1 is not where the person is", "A3", vm.analysis.value.card?.id)
        assertNull(vm.analysis.value.reviewProblem)
    }

    @Test fun theEndOfAnAnswerDoesNotTakeAwayThatANewerReadFailed() {
        val afterTheAnswer = CountDownLatch(1)
        val reads = AtomicInteger()
        on("POST /review-cards/A1/decisions") { decided() }
        val vm = reviewing { read, _ ->
            reads.set(read)
            if (read == 2) afterTheAnswer.await(8, TimeUnit.SECONDS)
            when (read) {
                1 -> ok(deck(card("A1", 1), card("A2", 2)))
                2 -> ok(deck(card("A1", 1, "HOME"), card("A2", 2)))
                else -> refuse(503, "INTERNAL")
            }
        }
        vm.answerReview("HOME")
        await("the read after the answer") { reads.get() == 2 }
        vm.loadReview(keepCursor = true)
        await("the failure of the newer read") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
        afterTheAnswer.countDown()
        await("the end of the answer") { !vm.analysis.value.saving }
        assertEquals("the review goes on after the answered card", "A2", vm.analysis.value.card?.id)
        assertEquals("with cards that are older than the ones the server has", ReviewProblem.LOAD_FAILED, vm.analysis.value.reviewProblem)
        assertTrue(vm.analysis.value.cardReads.failed)
    }

    @Test fun theChoiceMadeBeforeTheFirstCardsCameStillBringsCards() {
        val first = CountDownLatch(1)
        val asked = CopyOnWriteArrayList<String?>()
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") {
            asked += it.requestUrl!!.queryParameter("scope")
            if (asked.size == 1) first.await(8, TimeUnit.SECONDS)
            ok(deck(card("A1", 1), card("A2", 2)))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadReview(atRally = "rally-A2")
        await("the first read") { asked.size == 1 }
        // The question what to ask is on the screen before the cards are.
        vm.setDetailQuestions(true)
        first.countDown()
        await("the cards") { vm.analysis.value.deck != null }
        assertEquals(listOf("SCORE", "ALL"), asked.toList())
        assertEquals("the review still goes to its rally", "A2", vm.analysis.value.card?.id)
    }

    @Test fun theCardsOfADecisionMadeWithTheOldChoiceLeaveTheScreenToTheReadAfterTheSwitch() {
        val afterTheAnswer = CountDownLatch(1)
        val afterTheSwitch = CountDownLatch(1)
        val asked = CopyOnWriteArrayList<String?>()
        on("POST /review-cards/A1/decisions") { decided() }
        val vm = reviewing { read, request ->
            asked += request.requestUrl!!.queryParameter("scope")
            if (read == 2) afterTheAnswer.await(8, TimeUnit.SECONDS)
            if (read == 3) afterTheSwitch.await(8, TimeUnit.SECONDS)
            when (read) {
                1 -> ok(deck(card("A1", 1), card("A2", 2)))
                2 -> ok(deck(card("A1", 1, "HOME"), card("A2", 2)))
                else -> ok(deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION"), card("A2", 2)))
            }
        }
        vm.answerReview("HOME")
        await("the read after the answer") { asked.size == 2 }
        vm.setDetailQuestions(true)
        await("the read after the switch") { asked.size == 3 }
        assertEquals(listOf("SCORE", "SCORE", "ALL"), asked.toList())
        afterTheAnswer.countDown()
        await("the end of the answer") { !vm.analysis.value.saving }
        settle()
        assertEquals("the winners alone would step over the type of rally 1", "A1", vm.analysis.value.card?.id)
        afterTheSwitch.countDown()
        await("the cards with their details") { vm.analysis.value.deck!!.cards.size == 3 }
        assertEquals("A1", vm.analysis.value.card?.id)
    }

    @Test fun anAnswerToACardThatIsNoLongerThereSaysSoAndShowsTheCardsOfNow() {
        // Another phone joined rally 1 with rally 2, so the card of the first one is gone.
        on("POST /review-cards/A1/decisions") { refuse(404, "CARD_NOT_FOUND") }
        val vm = reviewing { read, _ -> ok(if (read == 1) deck(card("A1", 1), card("A2", 2)) else deck(card("A2", 1))) }
        assertEquals("A1", vm.analysis.value.card?.id)
        vm.answerReview("HOME")
        await("the cards of now") { vm.analysis.value.deck!!.cards.size == 1 }
        assertEquals("A2", vm.analysis.value.card?.id)
        assertFalse(vm.analysis.value.saving)
        assertEquals("the person hears why another card stands there", ReviewProblem.CARD_GONE, vm.analysis.value.reviewProblem)
        vm.moveReview(1)
        assertNull("it was said about one answer", vm.analysis.value.reviewProblem)
    }

    @Test fun aCardThatChangedElsewhereIsReadAgainAndTheScreenStillSaysSo() {
        on("POST /review-cards/A1/decisions") { refuse(409, "REVIEW_STALE_VERSION") }
        val vm = reviewing { read, _ -> ok(if (read == 1) deck(card("A1", 1), card("A2", 2)) else deck(card("A1", 1, "AWAY"), card("A2", 2))) }
        vm.answerReview("HOME")
        await("the card of now") { vm.analysis.value.card?.answer == "AWAY" }
        assertEquals("A1", vm.analysis.value.card?.id)
        assertEquals(ReviewProblem.STALE, vm.analysis.value.reviewProblem)
    }

    @Test fun aReviewThatCouldNotReadItsCardsStillGoesToTheRallyItWasOpenedFor() {
        listOf(true, false).forEach { scoreStop ->
            var down = false
            val vm = reviewing { _, _ -> if (down) refuse(503, "INTERNAL") else ok(deck(card("A1", 1, "HOME"), card("A2", 2, "UNSURE"), card("A3", 3))) }
            assertEquals("the cards of an earlier visit are in memory", "A3", vm.analysis.value.card?.id)

            down = true
            if (scoreStop) vm.loadReview(atScoreStop = true) else vm.loadReview(atRally = "rally-A2")
            await("the failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
            assertEquals("A3", vm.analysis.value.card?.id)
            vm.retryReview("A")
            settle()
            down = false
            vm.retryReview("A")
            await("the rally it was opened for, by the score $scoreStop") { vm.analysis.value.card?.id == "A2" }

            // From here on the person decides where to go. A later failure and its retry change nothing about that.
            vm.moveReview(1)
            down = true
            vm.loadReview(keepCursor = true)
            await("the next failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
            down = false
            vm.retryReview("A")
            await("the cards") { vm.analysis.value.reviewProblem == null && !vm.analysis.value.readingCards }
            assertEquals("A3", vm.analysis.value.card?.id)
        }
    }

    @Test fun aPersonWhoWentOnFromTheOldCardsIsNotTakenBackByTheRetry() {
        var down = false
        on("POST /review-cards/A3/decisions") { decided() }
        listOf<(AppViewModel) -> Unit>({ it.moveReview(-1); it.moveReview(1) }, { it.answerReview("HOME") }).forEachIndexed { way, goOn ->
            down = false
            val vm = reviewing { _, _ -> if (down) refuse(503, "INTERNAL") else ok(deck(card("A1", 1, "HOME"), card("A2", 2, "UNSURE"), card("A3", 3))) }
            down = true
            vm.loadReview(atScoreStop = true)
            await("the failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
            goOn(vm)
            await("the end of it") { !vm.analysis.value.saving }
            down = false
            vm.retryReview("A")
            await("the cards") { vm.analysis.value.reviewProblem == null && !vm.analysis.value.readingCards }
            assertEquals("way $way", "A3", vm.analysis.value.card?.id)
        }
    }

    @Test fun cardsThatDidNotComeStayAFailureOfEveryCardUntilTheyCome() {
        var down = false
        val vm = reviewing { _, request ->
            if (down) refuse(503, "INTERNAL")
            else ok(if (request.requestUrl!!.queryParameter("scope") == "ALL") deck(card("A1", 1, "HOME"), detailCard("A1t", "A1", 1, "TERMINAL_ACTION")) else deck(card("A1", 1, "HOME")))
        }
        assertNull("past the last card", vm.analysis.value.card)
        down = true
        vm.setDetailQuestions(true)
        assertTrue("the cards on the screen are older than the choice", vm.analysis.value.readingCards)
        await("the failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
        assertFalse(vm.analysis.value.readingCards)
        vm.moveReview(-1)
        vm.moveReview(1)
        assertEquals("the end does not come back as if everything was decided", ReviewProblem.LOAD_FAILED, vm.analysis.value.reviewProblem)

        down = false
        vm.retryReview("A")
        assertTrue(vm.analysis.value.readingCards)
        await("the cards with their details") { vm.analysis.value.deck!!.cards.size == 2 }
        assertNull(vm.analysis.value.reviewProblem)
        assertFalse(vm.analysis.value.readingCards)
        assertEquals("past the last card stays there", 2, vm.analysis.value.cursor)
    }

    @Test fun aStoredDecisionWhoseCardReloadFailedIsNotReportedAsUnsavedAndTheSameTapReusesItsKey() {
        val keys = CopyOnWriteArrayList<String>()
        var cardLoads = 0
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/jA/review-cards") {
            when (++cardLoads) {
                1 -> ok(deck(card("A1", 1), card("A2", 2)))
                2 -> refuse(500, "INTERNAL")
                else -> ok(deck(card("A1", 1, answer = "HOME"), card("A2", 2)))
            }
        }
        on("POST /review-cards/A1/decisions") { request ->
            keys += JSONObject(request.body.readUtf8()).getString("idempotencyKey")
            ok(JSONObject().put("job", job("jA", "video-A", "NEEDS_REVIEW", open = 1)))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }

        vm.answerReview("HOME")
        await("the first answer") { !vm.analysis.value.saving }
        // The server stored the decision. Only the reload of the cards failed.
        assertEquals(ReviewProblem.LOAD_FAILED, vm.analysis.value.reviewProblem)
        assertEquals(1, vm.analysis.value.job!!.reviewOpen)
        assertEquals(0, vm.analysis.value.cursor)

        vm.answerReview("HOME")
        await("the second answer") { !vm.analysis.value.saving }
        assertEquals(2, keys.size)
        assertEquals("the retry of the same decision must carry the same key", keys[0], keys[1])
        assertNull(vm.analysis.value.reviewProblem)
        assertEquals(1, vm.analysis.value.cursor)
    }

    @Test fun retryAfterALostConnectionAsksForTheJobAgainAndStartsNoNewAnalysis() {
        var reachable = false
        on("GET /videos/video-A/analyses/latest") { if (reachable) ok(job("jA", "video-A", "NEEDS_REVIEW")) else refuse(500, "INTERNAL") }
        on("POST /videos/video-A/analyses") { ok(job("jNew", "video-A", "QUEUED")) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A")
        await("the failed first read") { vm.analysis.value.jobLoad == JobLoad.UNREACHABLE }

        reachable = true
        vm.restartAnalysis("A")
        await("the job") { vm.analysis.value.jobLoad == JobLoad.READY }
        // A new job here would have replaced the one the user is reviewing.
        assertEquals("jA", vm.analysis.value.job!!.id)
        assertFalse(requests.any { it.startsWith("POST /videos/video-A/analyses") })
    }

    @Test fun restartOfAFailedJobSaysSoWhenTheServerHasNoAnalyzer() {
        on("GET /videos/video-A/analyses/latest") { ok(job("jA", "video-A", "FAILED").put("failure", JSONObject().put("code", "ANALYZER_ERROR"))) }
        on("POST /videos/video-A/analyses") { refuse(503, "MODEL_NOT_CONFIGURED") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A")
        await("the failed job") { vm.analysis.value.job?.state == "FAILED" }

        vm.restartAnalysis("A")
        await("the answer to the restart") { vm.analysis.value.jobLoad == JobLoad.NO_ANALYZER }
        assertNull(vm.analysis.value.job)
        assertEquals(1, requests.count { it == "POST /videos/video-A/analyses" })
    }

    @Test fun aVideoTheServerNoLongerHoldsEndsTheWatchWithoutANewRequest() {
        on("GET /videos/video-A/analyses/latest") { refuse(404, "VIDEO_NOT_FOUND") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A")
        await("the server's answer") { vm.analysis.value.jobLoad == JobLoad.VIDEO_MISSING }
        settle()
        assertEquals(listOf("GET /videos/video-A/analyses/latest"), requests.toList())
    }

    @Test fun aVideoWithoutAJobIsNotMistakenForAMissingVideo() {
        on("GET /videos/video-A/analyses/latest") { refuse(404, "ANALYSIS_NOT_FOUND") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the server's answer") { vm.analysis.value.jobLoad == JobLoad.NO_JOB }
    }

    @Test fun aRecordingTheDraftOrAnUnfinishedUploadReadsFromIsNotDeleted() {
        val folder = TestAccounts.space(context).recordings.apply { mkdirs() }
        val ofDraft = File(folder, "kayit-1.mp4").apply { writeBytes(ByteArray(10)) }
        val ofUpload = File(folder, "kayit-2.mp4").apply { writeBytes(ByteArray(10)) }
        val free = File(folder, "kayit-3.mp4").apply { writeBytes(ByteArray(10)) }
        val uploading = MatchRecord("U", "Ev", "Misafir", 1L, video(ofUpload.path), session = UploadSession("sha", "server-U", "upload-U", 4))
        val vm = viewModel(StoredState(matches = listOf(uploading), draft = Draft(homeTeam = "Ev", awayTeam = "Misafir", video = video(ofDraft.path))))

        listOf(ofDraft, ofUpload, free).forEach { vm.deleteRecording(it.path) }
        assertTrue(ofDraft.exists())
        assertTrue(ofUpload.exists())
        assertFalse(free.exists())
        assertEquals(setOf("kayit-1.mp4", "kayit-2.mp4"), vm.state.value.recordings.map { it.name }.toSet())

        vm.discardDraft()
        vm.deleteRecording(ofDraft.path)
        assertFalse(ofDraft.exists())
    }

    private fun logout(vm: AppViewModel) {
        on("POST /auth/logout") { MockResponse().setResponseCode(204) }
        vm.logout()
        await("the logout") { vm.state.value.account.user == null && !vm.state.value.account.busy }
    }

    /** The account of [TestAccounts.SESSION] comes back. */
    private fun login(vm: AppViewModel) {
        val id = TestAccounts.SESSION.userId
        on("POST /auth/login") {
            ok(
                JSONObject().put("user", JSONObject().put("id", id).put("username", id).put("displayName", id).put("passwordTemporary", false))
                    .put("session", JSONObject().put("token", "token-2").put("expiresAt", "2099-01-01T00:00:00Z")).put("deviceToken", "device-2")
            )
        }
        vm.login(id, "bir iki uc dort")
        await("the login") { vm.state.value.account.user?.id == id && !vm.state.value.account.busy }
    }

    private val videoBytes = ByteArray(5_000) { (it % 251).toByte() }

    private fun digest(of: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(of).joinToString("") { "%02x".format(it) }

    /** A match whose video of [videoBytes] the server holds and has accepted. */
    private fun played(location: String, source: VideoSource) = accepted("A").copy(
        video = LocalVideo(location, source, "mac.mp4", videoBytes.size.toLong(), "video/mp4", null, null, null, null),
        session = UploadSession(digest(videoBytes), "server-A", "upload-A", videoBytes.size.toLong()),
    )

    private fun recording(name: String = "kayit-1.mp4") = File(TestAccounts.space(context).recordings.apply { mkdirs() }, name).apply { writeBytes(videoBytes) }

    @Test fun aRecordingOnThisPhoneIsWhatThePlayersReadUntilOneOfThemFails() {
        val file = recording()
        val vm = viewModel(StoredState(matches = listOf(played(file.path, VideoSource.CAMERA))))
        assertFalse("nobody has looked yet", "A" in vm.state.value.phoneCopies)

        vm.findPhoneCopy("A")
        assertEquals(android.net.Uri.fromFile(file).toString(), vm.state.value.phoneCopies["A"])

        vm.phoneCopyFailed("A")
        assertNull(vm.state.value.phoneCopies["A"])
        vm.findPhoneCopy("A")
        assertNull("the next screen does not try the same file again", vm.state.value.phoneCopies["A"])
    }

    @Test fun aNewSessionTriesThePhonesCopyAgain() {
        val file = recording()
        val vm = viewModel(StoredState(matches = listOf(played(file.path, VideoSource.CAMERA))))
        vm.phoneCopyFailed("A")
        logout(vm)
        login(vm)
        vm.findPhoneCopy("A")
        assertEquals(Uri.fromFile(file).toString(), vm.state.value.phoneCopies["A"])
    }

    @Test fun aRecordingDeletedInProfilLeavesThePlayersToTheServer() {
        val file = recording()
        val vm = viewModel(StoredState(matches = listOf(played(file.path, VideoSource.CAMERA))))
        vm.findPhoneCopy("A")
        vm.deleteRecording(file.path)
        vm.findPhoneCopy("A")
        assertTrue("A" in vm.state.value.phoneCopies)
        assertNull(vm.state.value.phoneCopies["A"])
    }

    private fun File.playable() = apply {
        ShadowMediaMetadataRetriever.addMetadata(DataSource.toDataSource(path), MediaMetadataRetriever.METADATA_KEY_DURATION, "2400000")
        ShadowMediaMetadataRetriever.addFrame(DataSource.toDataSource(path), 1_000_000, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))
    }

    /** What the phone says of a file it can not read. It takes until the latch opens to find that out. */
    private class SlowToFail : RuntimeException() {
        @Volatile var gate: CountDownLatch? = null
        override fun fillInStackTrace(): Throwable = apply { gate?.await(20, TimeUnit.SECONDS) }
    }

    @Test fun aRecordingNoMatchUsesGoesIntoTheSetupWithTheMarkOfItsEnd() {
        val free = recording("kayit-1.mp4").playable()
        val ofMatch = recording("kayit-2.mp4").playable()
        val damaged = recording("kayit-3.mp4")
        val vm = viewModel(StoredState(matches = listOf(played(ofMatch.path, VideoSource.CAMERA)), draft = Draft(homeTeam = "Ev"), earlyEnds = mapOf(free.name to EarlyEnd.SPACE)))
        vm.readRecordingLengths()
        await("the lengths") { vm.state.value.recordingLengths.size == 3 }
        assertEquals(mapOf(free.path to 2_400_000L, ofMatch.path to 2_400_000L, damaged.path to null), vm.state.value.recordingLengths)

        vm.useRecording(ofMatch.path)
        assertFalse("the file belongs to a match", vm.state.value.readingVideo)
        vm.useRecording(damaged.path)
        await("the end of the reading") { !vm.state.value.readingVideo }
        assertNull("nothing plays this file", vm.state.value.draft.video)

        vm.useRecording(free.path)
        await("the video of the setup") { vm.state.value.draft.video != null }
        val video = vm.state.value.draft.video!!
        assertEquals(listOf<Any?>(free.path, VideoSource.CAMERA, 2_400_000L, EarlyEnd.SPACE), listOf(video.location, video.source, video.durationMs, video.earlyEnd))
        assertEquals("the setup keeps what the person typed", "Ev", vm.state.value.draft.homeTeam)
        assertEquals(RecordingUse.SETUP, vm.state.value.recordingUse(free.path))
    }

    @Test fun aRecordingThePhoneReadsForTheSetupStaysUntilTheReadEnds() {
        val file = recording()
        val slow = SlowToFail().apply { gate = CountDownLatch(1) }
        ShadowMediaMetadataRetriever.addException(DataSource.toDataSource(file.path), slow)
        val vm = viewModel(StoredState())
        vm.useRecording(file.path)
        assertTrue(vm.state.value.readingVideo)
        assertTrue("Profil offers no deletion of it", vm.state.value.recordingInUse(vm.state.value.recordings.single()))
        vm.deleteRecording(file.path)
        assertTrue("the phone still reads the file", file.exists())

        slow.gate!!.countDown()
        await("the end of the reading") { !vm.state.value.readingVideo }
        vm.deleteRecording(file.path)
        assertFalse("nothing holds a recording the setup did not take", file.exists())
    }

    @Test fun aRecordingOfAnOlderVersionTheSetupWaitedForKeepsTheMarkOfItsEnd() {
        // Version 0.10.1 kept the mark on the setup alone. The app ended before that recording reached its setup.
        val cut = recording("kayit-1.mp4").playable()
        val other = recording("kayit-2.mp4").playable()
        val vm = viewModel(StoredState(draft = Draft(homeTeam = "Ev", pendingCapturePath = cut.path, pendingEarlyEnd = EarlyEnd.SPACE)))
        await("the recording") { vm.state.value.draft.video?.earlyEnd == EarlyEnd.SPACE }
        vm.useRecording(other.path)
        await("the other recording") { vm.state.value.draft.video?.location == other.path }
        assertEquals("Profil still says how the first one ended", mapOf(cut.name to EarlyEnd.SPACE), vm.state.value.earlyEnds)
    }

    @Test fun aRecordingRemembersHowItEndedUntilItIsDeleted() {
        val vm = viewModel(StoredState())
        val cut = vm.prepareCapture().apply { writeBytes(videoBytes) }
        assertEquals("a process that dies now leaves the mark", EarlyEnd.UNKNOWN, TestAccounts.space(context).store.load().earlyEnds[cut.name])
        vm.onCaptureFinished(EarlyEnd.SPACE)
        await("the first recording") { vm.state.value.draft.video != null }
        assertEquals(mapOf(cut.name to EarlyEnd.SPACE), vm.state.value.earlyEnds)

        Thread.sleep(2)  // the file is named after the clock
        val whole = vm.prepareCapture().apply { writeBytes(videoBytes) }
        vm.onCaptureFinished()
        await("the second recording") { vm.state.value.draft.video?.location == whole.path }
        assertEquals(mapOf(cut.name to EarlyEnd.SPACE), vm.state.value.earlyEnds)

        vm.deleteRecording(cut.path)
        assertEquals(emptyMap<String, EarlyEnd>(), TestAccounts.space(context).store.load().earlyEnds)
    }

    private fun pictures() = TestAccounts.space(context).thumbnails.listFiles().orEmpty().map { it.path }

    /** A setup whose video is [file], with the picture the app took from it. */
    private fun setupWith(file: File): Draft {
        val picture = File(TestAccounts.space(context).thumbnails.apply { mkdirs() }, "kare.jpg").apply { writeBytes(ByteArray(4)) }
        return Draft(homeTeam = "Ev", video = video(file.path).copy(thumbnailPath = picture.path))
    }

    @Test fun aDeletedSetupTakesItsPictureAlongAndLeavesTheRecording() {
        Robolectric.buildContentProvider(SlowGallery::class.java).create(ProviderInfo().apply { authority = "slow.gallery"; grantUriPermissions = true })
        val held = CountDownLatch(1).also { SlowGallery.held = it }
        try {
            val picked = Uri.parse("content://slow.gallery/1")
            ShadowMediaMetadataRetriever.addFrame(context, picked, 1_000_000, Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))
            val file = recording().playable()
            val vm = viewModel(StoredState(draft = setupWith(file)))
            // The phone still reads another video for this setup.
            val asked = SlowGallery.asked
            vm.onVideoPicked(picked)
            await("the read") { SlowGallery.asked > asked }
            assertTrue(vm.state.value.readingVideo)
            vm.discardDraft()
            assertEquals("the picture of the setup", emptyList<String>(), pictures())
            held.countDown()
            settle()
            assertFalse("a late read starts no new setup", vm.state.value.draft.started)
            assertFalse(vm.state.value.readingVideo)
            assertEquals("the picture of the late read", emptyList<String>(), pictures())
            assertEquals(listOf(file.name), vm.state.value.recordings.map { it.name })
            assertEquals(RecordingUse.FREE, vm.state.value.recordingUse(file.path))
        } finally {
            SlowGallery.held = null
        }
    }

    @Test fun aVideoThatTakesThePlaceOfAnotherInTheSetupTakesItsPictureAway() {
        val file = recording().playable()
        val other = recording("kayit-2.mp4").playable()
        val vm = viewModel(StoredState(draft = setupWith(file)))
        vm.useRecording(other.path)
        await("the other recording") { vm.state.value.draft.video?.location == other.path }
        await("the end of the old picture") { pictures() == listOf(vm.state.value.draft.video!!.thumbnailPath) }
        vm.discardDraft()
        assertEquals(emptyList<String>(), pictures())
        assertEquals(setOf(file.name, other.name), vm.state.value.recordings.map { it.name }.toSet())
    }

    @Test fun aReadThatFailsLeavesTheVideoOfTheSetupAndItsPicture() {
        val file = recording().playable()
        val damaged = recording("kayit-2.mp4")
        val setup = setupWith(file)
        val vm = viewModel(StoredState(draft = setup))
        vm.useRecording(damaged.path)
        await("the end of the reading") { !vm.state.value.readingVideo }
        assertEquals(setup.video, vm.state.value.draft.video)
        assertEquals(listOf(setup.video!!.thumbnailPath), pictures())
    }

    @Test fun aDeletedSetupTakesTheEmptyFileOfARecordingThatNeverBeganAlong() {
        val vm = viewModel(StoredState())
        val empty = vm.prepareCapture().apply { createNewFile() }
        vm.discardDraft()
        assertFalse(empty.exists())

        Thread.sleep(2)  // the file is named after the clock
        val begun = vm.prepareCapture().apply { writeBytes(videoBytes) }
        vm.discardDraft()
        assertTrue("what was filmed stays in Profil", begun.exists())
    }

    private fun copyMark() = CopyMark(TestAccounts.space(context).copyMark)
    private fun storage() = StandInStorage.open(File(context.cacheDir, "Download-${System.nanoTime()}"))
    private fun ended(vm: AppViewModel): CopyResult {
        await("the end of the copy") { vm.state.value.recordingCopy?.running == false }
        return vm.state.value.recordingCopy!!.result!!
    }

    @Test fun aCopyReachesTheNamedFileAndHoldsTheRecordingMeanwhile() {
        val file = recording()
        val storage = storage().apply { gate = CountDownLatch(1) }
        val vm = viewModel(StoredState())
        val place = storage.named("mac.mp4")
        vm.saveCopy(file.path, place)
        await("the first byte") { storage.writes == 1 }
        assertTrue(vm.state.value.recordingCopy!!.running)
        assertEquals("a killed app finds what it left", CopyMark.Running(place, "kayit-1.mp4", opened = false), copyMark().read())
        assertEquals("and may still take it away", listOf(place), context.contentResolver.persistedUriPermissions.map { it.uri })
        vm.deleteRecording(file.path)
        assertTrue("the copy still reads the file", file.exists())
        // One copy at a time. The file the dialog made for the second one does not stay behind empty.
        vm.saveCopy(file.path, storage.named("ikinci.mp4"))
        await("the end of the empty file") { !File(storage.folder, "ikinci.mp4").exists() }

        storage.lookGate = CountDownLatch(1)
        storage.gate!!.countDown()
        await("the last byte") { File(storage.folder, "mac.mp4").length() == file.length() }
        assertEquals("from here on the file is the app's own", true, copyMark().read()?.opened)
        storage.lookGate!!.countDown()
        assertEquals(CopyResult(CopyEnd.DONE), ended(vm))
        assertTrue(videoBytes.contentEquals(File(storage.folder, "mac.mp4").readBytes()))
        assertNull(copyMark().read())
        assertEquals("the app never looks at the copy again", 0, context.contentResolver.persistedUriPermissions.size)
        vm.deleteRecording(file.path)
        assertFalse(file.exists())
    }

    @Test fun aCopyThePersonStopsLeavesNoFile() {
        val file = recording()
        val storage = storage().apply { gate = CountDownLatch(1) }
        val vm = viewModel(StoredState())
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        await("the first byte") { storage.writes == 1 }
        vm.stopCopy()
        storage.gate!!.countDown()
        assertEquals(CopyResult(CopyEnd.STOPPED, HalfFile.GONE), ended(vm))
        assertFalse(File(storage.folder, "mac.mp4").exists())
        assertNull(copyMark().read())

        storage.gate = null
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        assertEquals("the stop was for the first copy", CopyResult(CopyEnd.DONE), ended(vm))
    }

    @Test fun theNextStartTakesAwayTheHalfFileOfAKilledApp() {
        val storage = storage()
        recording()
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), "kayit-1.mp4", opened = true))
        val half = File(storage.folder, "mac.mp4").apply { writeBytes(ByteArray(100)) }
        val vm = viewModel(StoredState())
        assertEquals(CopyResult(CopyEnd.INTERRUPTED, HalfFile.GONE), ended(vm))
        assertEquals("kayit-1.mp4", vm.state.value.recordingCopy!!.name)
        assertFalse(half.exists())
        assertNull(copyMark().read())
        assertNull("the start after that has nothing to say", viewModel(TestAccounts.space(context).store.load()).state.value.recordingCopy)
    }

    @Test fun aKilledAppLeavesAnOlderFileItsCopyHadNotOpened() {
        val storage = storage()
        val older = File(storage.folder, "gecen-hafta.mp4").apply { writeBytes(ByteArray(1_234)) }
        copyMark().set(CopyMark.Running(storage.named("gecen-hafta.mp4"), "kayit-1.mp4"))
        assertEquals(CopyResult(CopyEnd.INTERRUPTED), ended(viewModel(StoredState())))
        assertEquals("the person chose this name for the copy, and no byte of the copy came", 1_234L, older.length())
        assertNull(copyMark().read())

        // The empty file the dialog made is nobody's.
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), "kayit-1.mp4"))
        assertEquals(CopyResult(CopyEnd.INTERRUPTED), ended(viewModel(StoredState())))
        assertFalse(File(storage.folder, "mac.mp4").exists())
    }

    @Test fun aCopyThatWasWholeWhenTheAppWasKilledCountsAsDone() {
        val storage = storage()
        val file = recording()
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), file.name, opened = true))
        val copy = File(storage.folder, "mac.mp4").apply { writeBytes(videoBytes) }
        assertEquals(CopyResult(CopyEnd.DONE), ended(viewModel(StoredState())))
        assertTrue(videoBytes.contentEquals(copy.readBytes()))
        assertNull(copyMark().read())

        // Without the recording nothing says how long a whole copy is.
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), "kayit-7.mp4", opened = true))
        assertEquals(CopyResult(CopyEnd.INTERRUPTED, HalfFile.GONE), ended(viewModel(StoredState())))
        assertFalse(copy.exists())

        // Nor is an empty document as long as a recording that is not there.
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), "kayit-7.mp4", opened = true))
        assertEquals(0L, copy.length())
        assertEquals(CopyResult(CopyEnd.INTERRUPTED, HalfFile.GONE), ended(viewModel(StoredState())))
        assertFalse(copy.exists())
    }

    @Test fun aSessionThatComesBackWhileItsCopyStillEndsHearsOfNoClosedApp() {
        val file = recording()
        val storage = storage().apply { gate = CountDownLatch(1) }
        val vm = viewModel(StoredState())
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        await("the first byte") { storage.writes == 1 }
        logout(vm)
        login(vm)
        storage.gate!!.countDown()
        await("the end of the half file") { !File(storage.folder, "mac.mp4").exists() }
        await("the end of the mark") { copyMark().read() == null }
        settle()
        assertNull("the person ended the session, and the app was open all the time", vm.state.value.recordingCopy)

        storage.gate = null
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        assertEquals("the next copy can run", CopyResult(CopyEnd.DONE), ended(vm))
    }

    @Test fun aCopyThatHasToMakeWayForTheEndOfAnEarlierOneIsAnsweredWithAWord() {
        val file = recording()
        val storage = storage().apply { gate = CountDownLatch(1) }
        val vm = viewModel(StoredState())
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        await("the first byte") { storage.writes == 1 }
        logout(vm)
        login(vm)
        // The storage still holds the first copy, which no screen shows any more, so the button is there to be tapped.
        assertNull(vm.state.value.recordingCopy)
        vm.saveCopy(file.path, storage.named("ikinci.mp4"))
        assertEquals("kayit-1.mp4", vm.state.value.recordingCopy?.name)
        assertEquals(CopyResult(CopyEnd.FAILED), ended(vm))
        await("the end of the empty file") { !File(storage.folder, "ikinci.mp4").exists() }

        storage.gate!!.countDown()
        await("the end of the half file") { !File(storage.folder, "mac.mp4").exists() }
        await("the end of the mark") { copyMark().read() == null }
        settle()
        assertEquals("the end of the first copy says nothing about the second", CopyResult(CopyEnd.FAILED), vm.state.value.recordingCopy?.result)
        storage.gate = null
        vm.saveCopy(file.path, storage.named("ikinci.mp4"))
        assertEquals("the next try works", CopyResult(CopyEnd.DONE), ended(vm))
    }

    @Test fun aWholeCopyOfAClosedAppDoesNotAnswerForTheTapThatCameAfterIt() {
        val storage = storage()
        val file = recording()
        // The app was closed at the last step of a copy, and the storage answers slowly after the next start.
        copyMark().set(CopyMark.Running(storage.named("mac.mp4"), file.name, opened = true))
        val first = File(storage.folder, "mac.mp4").apply { writeBytes(videoBytes) }
        storage.written += "mac.mp4"
        storage.lookGate = CountDownLatch(1)
        val vm = viewModel(StoredState())
        vm.saveCopy(file.path, storage.named("ikinci.mp4"))
        assertEquals(CopyResult(CopyEnd.FAILED), ended(vm))
        await("the end of the empty file") { !File(storage.folder, "ikinci.mp4").exists() }

        assertNotNull("the storage still holds the look at the first copy", copyMark().read())
        storage.lookGate!!.countDown()
        await("the end of the mark") { copyMark().read() == null }
        settle()
        assertEquals("nothing lies at the place the person named last", CopyResult(CopyEnd.FAILED), vm.state.value.recordingCopy?.result)
        assertTrue("the first copy is whole and stays", videoBytes.contentEquals(first.readBytes()))
        vm.saveCopy(file.path, storage.named("ikinci.mp4"))
        assertEquals("the next try works", CopyResult(CopyEnd.DONE), ended(vm))
    }

    @Test fun aPlaceNamedAfterTheSessionEndedKeepsNoEmptyFile() {
        val file = recording()
        val storage = storage()
        val vm = viewModel(StoredState())
        logout(vm)
        // The save dialog was still open.
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        await("the end of the empty file") { !File(storage.folder, "mac.mp4").exists() }
        assertNull(vm.state.value.recordingCopy)
        assertEquals(0, storage.writes)
    }

    @Test fun theEndOfTheSessionEndsTheCopyAndTakesItsFileAway() {
        val file = recording()
        val storage = storage().apply { gate = CountDownLatch(1) }
        val vm = viewModel(StoredState())
        vm.saveCopy(file.path, storage.named("mac.mp4"))
        await("the first byte") { storage.writes == 1 }
        logout(vm)
        assertNull(vm.state.value.recordingCopy)
        storage.gate!!.countDown()
        await("the end of the half file") { !File(storage.folder, "mac.mp4").exists() }
        await("the end of the mark") { copyMark().read() == null }
        settle()
        assertNull("the next account hears nothing of it", vm.state.value.recordingCopy)
    }

    @Test fun aGalleryVideoIsReadOnceBeforeThePlayersMayHaveIt() {
        val gallery = StandInGallery.open()
        gallery.file = recording("gallery.mp4")
        gallery.gate = CountDownLatch(1)
        val vm = viewModel(StoredState(matches = listOf(played(StandInGallery.PICKED, VideoSource.GALLERY))))
        vm.findPhoneCopy("A")
        assertTrue("the players start with the server meanwhile", "A" in vm.state.value.phoneCopies)
        assertNull(vm.state.value.phoneCopies["A"])

        gallery.gate!!.countDown()
        await("the proof") { vm.state.value.phoneCopies["A"] == StandInGallery.PICKED }

        // The next screen asks again. The proof stands, and the permission is looked at.
        val looks = gallery.opened
        vm.findPhoneCopy("A")
        settle()
        assertEquals(StandInGallery.PICKED, vm.state.value.phoneCopies["A"])
        assertEquals("the whole match is not read again", looks + 1, gallery.opened)
        gallery.permitted = false
        vm.findPhoneCopy("A")
        await("the end of the permission") { vm.state.value.phoneCopies["A"] == null }
    }

    @Test fun aGalleryVideoThatChangedPlaysFromTheServerWhileThePhoneReadsItAgain() {
        val gallery = StandInGallery.open()
        val file = recording("gallery.mp4").also { it.setLastModified(1_700_000_000_000) }
        gallery.file = file
        val vm = viewModel(StoredState(matches = listOf(played(StandInGallery.PICKED, VideoSource.GALLERY))))
        vm.phoneCopy = PhoneCopy(context.contentResolver, changedAt = { file.lastModified() / 1000 })
        vm.findPhoneCopy("A")
        await("the proof") { vm.state.value.phoneCopies["A"] == StandInGallery.PICKED }

        // Holds the phone up at its look at the file, and then a second time where it opens the file to read it.
        fun lookAgain(): CountDownLatch {
            val look = CountDownLatch(1)
            val looks = gallery.opened
            gallery.gate = look
            vm.findPhoneCopy("A")
            await("the look at the file") { gallery.opened == looks + 1 }
            assertEquals("a clip that plays goes on while the phone only looks", StandInGallery.PICKED, vm.state.value.phoneCopies["A"])
            return CountDownLatch(1).also { gallery.gate = it; look.countDown() }
        }
        val unchanged = gallery.opened + 1
        lookAgain()
        settle()
        assertEquals("the file is the one from before", unchanged, gallery.opened)
        assertEquals(StandInGallery.PICKED, vm.state.value.phoneCopies["A"])

        // Another app writes another video of the same length into the file.
        file.writeBytes(videoBytes.copyOf().also { it[4_999] = 1 })
        file.setLastModified(1_700_000_100_000)
        val changed = gallery.opened + 2
        val read = lookAgain()
        await("the second read") { gallery.opened == changed }
        settle()
        assertTrue("A" in vm.state.value.phoneCopies)
        assertNull("nothing says yet that this is the server's video", vm.state.value.phoneCopies["A"])
        read.countDown()
        settle()
        assertNull("it is not", vm.state.value.phoneCopies["A"])
    }

    @Test fun aProofThatArrivesAfterAPlayerFailedOnTheCopyDoesNotBringItBack() {
        val gallery = StandInGallery.open()
        gallery.file = recording("gallery.mp4")
        val vm = viewModel(StoredState(matches = listOf(played(StandInGallery.PICKED, VideoSource.GALLERY))))
        vm.findPhoneCopy("A")
        await("the proof") { vm.state.value.phoneCopies["A"] == StandInGallery.PICKED }
        // The next screen has the phone look at the file once more, and meanwhile its player fails on it.
        gallery.gate = CountDownLatch(1)
        vm.findPhoneCopy("A")
        vm.phoneCopyFailed("A")
        gallery.gate!!.countDown()
        settle()
        assertNull(vm.state.value.phoneCopies["A"])
    }

    @Test fun theLookAtAGalleryVideoEndsWithTheSession() {
        val gallery = StandInGallery.open()
        gallery.file = recording("gallery.mp4")
        gallery.gate = CountDownLatch(1)
        val vm = viewModel(StoredState(matches = listOf(played(StandInGallery.PICKED, VideoSource.GALLERY))))
        vm.findPhoneCopy("A")
        await("the look at the file") { gallery.opened == 1 }
        logout(vm)
        gallery.gate!!.countDown()
        settle()
        assertEquals("the next account hears nothing of the video", emptyMap<String, String?>(), vm.state.value.phoneCopies)
    }

    @Test fun anotherVideoOfTheSameLengthIsNeverShownInThePlaceOfTheServers() {
        val gallery = StandInGallery.open()
        gallery.file = recording("gallery.mp4").apply { writeBytes(videoBytes.copyOf().also { it[4_999] = 1 }) }
        val vm = viewModel(StoredState(matches = listOf(played(StandInGallery.PICKED, VideoSource.GALLERY))))
        vm.findPhoneCopy("A")
        await("the look at the file") { gallery.opened > 0 }
        settle()
        assertNull(vm.state.value.phoneCopies["A"])

        val looks = gallery.opened
        vm.findPhoneCopy("A")
        settle()
        assertEquals("a file that failed the comparison is not read again", looks, gallery.opened)
    }

    @Test fun aMatchTheServerHasNotAcceptedHasNoCopyToPlay() {
        val file = recording()
        val open = played(file.path, VideoSource.CAMERA)
        val vm = viewModel(StoredState(matches = listOf(open.copy(check = null), open.copy(localId = "Q", check = open.check!!.copy(status = VideoCheck.QUARANTINED)))))
        listOf("A", "Q").forEach { id ->
            vm.findPhoneCopy(id)
            assertNull(id, vm.state.value.phoneCopies[id])
        }
    }

    @Test fun removingAMatchDeletesTheWholeMatchOnTheServerAndForgetsItOnlyThen() {
        on("DELETE /matches/server-A") { MockResponse().setResponseCode(204) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"), accepted("B"))))
        var done = false
        vm.removeMatch("A") { done = true }
        await("the removal") { done }
        // One request covers the video, the analyses, the decisions and the match record itself.
        assertEquals(listOf("DELETE /matches/server-A"), requests.toList())
        assertEquals(listOf("B"), vm.state.value.matches.map { it.localId })
        assertNull(vm.state.value.removalProblem)
    }

    @Test fun removingAMatchWithAnUnfinishedUploadAlsoDeletesTheWholeMatch() {
        on("DELETE /matches/server-U") { MockResponse().setResponseCode(204) }
        val uploading = MatchRecord("U", "Ev", "Misafir", 1L, video("/none/U.mp4"), session = UploadSession("sha", "server-U", "upload-U", 4))
        val vm = viewModel(StoredState(matches = listOf(uploading)))
        var done = false
        vm.removeMatch("U") { done = true }
        await("the removal") { done }
        assertEquals(listOf("DELETE /matches/server-U"), requests.toList())
        assertTrue(vm.state.value.matches.isEmpty())
    }

    @Test fun aMatchTheServerAlreadyForgotIsRemovedFromThePhone() {
        on("DELETE /matches/server-A") { refuse(404, "MATCH_NOT_FOUND") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        var done = false
        vm.removeMatch("A") { done = true }
        await("the removal") { done }
        assertTrue(vm.state.value.matches.isEmpty())
        // The answer that counts is the one of the match route, not any 404 the server happens to give.
        assertEquals(listOf("DELETE /matches/server-A"), requests.toList())
    }

    @Test fun aMatchThatNeverReachedTheServerIsRemovedWithoutARequest() {
        val vm = viewModel(StoredState(matches = listOf(MatchRecord("L", "Ev", "Misafir", 1L, video("/none/L.mp4")))))
        var done = false
        vm.removeMatch("L") { done = true }
        await("the removal") { done }
        assertTrue(vm.state.value.matches.isEmpty())
        assertTrue(requests.isEmpty())
    }

    @Test fun aMatchTheServerDidNotDeleteStaysOnThePhoneAndTheAppSaysWhy() {
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        val html = { MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html>another service</html>") }
        // None of these answers is the match route saying "deleted": a server that is still verifying
        // the upload, an older server without the route, an address that answers 404 to everything,
        // and another service on the port that answers 200 with a page or with nothing at all.
        val answers = listOf(
            { refuse(409, "UPLOAD_FINALIZING") } to RemovalFailure.VERIFYING,
            { refuse(405, "METHOD_NOT_ALLOWED") } to RemovalFailure.REFUSED,
            { refuse(404, "NOT_FOUND") } to RemovalFailure.REFUSED,
            html to RemovalFailure.REFUSED,
            { MockResponse().setResponseCode(200) } to RemovalFailure.REFUSED,
        )
        answers.forEach { (answer, failure) ->
            on("DELETE /matches/server-A") { answer() }
            vm.removeMatch("A") { fail("the app forgot a match the server still holds") }
            await("the refusal") { vm.state.value.removalProblem != null }
            assertEquals(RemovalProblem("A", failure), vm.state.value.removalProblem)
            assertEquals(listOf("A"), vm.state.value.matches.map { it.localId })
            vm.clearRemovalFailure()
        }
        assertEquals(List(answers.size) { "DELETE /matches/server-A" }, requests.toList())
    }

    @Test fun aMatchStaysOnThePhoneWhenTheServerCanNotBeReached() {
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.baseUrlOverride = "http://127.0.0.1:1/v1"  // nothing listens there
        vm.removeMatch("A") { fail("the app forgot a match the server still holds") }
        await("the failure") { vm.state.value.removalProblem != null }
        // The app can not know what the server did, so it does not say that the records are still there.
        assertEquals(RemovalProblem("A", RemovalFailure.UNCONFIRMED), vm.state.value.removalProblem)
        assertEquals(listOf("A"), vm.state.value.matches.map { it.localId })
    }

    @Test fun removingAMatchWhileItsUploadRunsStopsTheUploadAndThenDeletesTheMatchThePhoneCreated() {
        val file = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-9.mp4").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        val chunkArrived = CountDownLatch(1)
        val answerChunk = CountDownLatch(1)
        on("GET /health") { ok(JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", 1_000_000)) }
        onMatching("PUT /matches/[0-9a-f-]{36}") { MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody("{}") }
        onMatching("POST /matches/[0-9a-f-]{36}/uploads") { ok(JSONObject().put("uploadId", "upload-1").put("nextOffset", 0).put("chunkSizeBytes", 4 * 1024 * 1024)) }
        on("PUT /uploads/upload-1/chunks") {
            chunkArrived.countDown()
            answerChunk.await(10, TimeUnit.SECONDS)
            ok(JSONObject().put("nextOffset", 10))
        }
        onMatching("DELETE /matches/[0-9a-f-]{36}") { MockResponse().setResponseCode(204) }
        val vm = viewModel(StoredState(matches = listOf(MatchRecord("U", "Ev", "Misafir", 1L, video(file.path)))))

        vm.resumeUpload("U")
        await("the first chunk on its way") { chunkArrived.count == 0L }
        var done = false
        vm.removeMatch("U") { done = true }
        settle()
        assertFalse("the app deleted while the upload was still sending", requests.any { it.startsWith("DELETE") })
        answerChunk.countDown()
        await("the removal") { done }

        val created = requests.single { it.startsWith("PUT /matches/") }.removePrefix("PUT /matches/")
        assertEquals("DELETE /matches/$created", requests.last())
        assertFalse(requests.any { it.endsWith("/complete") })
        assertTrue(vm.state.value.matches.isEmpty())
    }

    @Test fun aCorrectionNamesTheListOnScreenAndThenTheListAndTheCardsAreReadAgain() {
        var version = 3
        val sent = CopyOnWriteArrayList<JSONObject>()
        // The server sends the list in match order, as the real one does.
        val vm = withRallyList {
            if (version == 3) rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000))
            else rallies(version, rally("r1", 1, 2_000, 9_000), rally("r-new", 2, 10_000, 13_000), rally("r2", 3, 15_000, 24_000))
        }
        on("POST /analyses/J/rallies") { request ->
            sent += JSONObject(request.body.readUtf8())
            version = 4
            MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody(corrected(job("J", "video-A", "NEEDS_REVIEW", open = 3), rally("r-new", 2, 10_000, 13_000)).toString())
        }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1, "HOME"), card("c-new", 2).put("rallyId", "r-new"), card("c2", 3))) }

        var done = false
        vm.addRally(10_000, 13_000) { done = true }
        await("the correction") { done }

        assertEquals(listOf(3, 10_000, 13_000), sent.single().let { listOf(it.getInt("expectedListVersion"), it.getInt("startMs"), it.getInt("endMs")) })
        assertEquals(listOf("POST /analyses/J/rallies", "GET /analyses/J/rallies", "GET /analyses/J/review-cards"), requests.toList())
        val ui = vm.analysis.value
        assertEquals(4, ui.rallies!!.version)
        assertEquals(listOf("r1", "r-new", "r2"), ui.rallies!!.rallies.map { it.id })
        assertFalse(ui.correcting)
        assertNull(ui.correctionProblem)
        // The rally that was just made asks its question first.
        assertEquals("c-new", ui.card!!.id)
        assertEquals(3, ui.job!!.reviewOpen)
    }

    @Test fun aRefusedCorrectionNamesItsCauseAndShowsTheListTheServerHolds() {
        var version = 3
        val vm = withRallyList { rallies(version, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        val overlap = MockResponse().setResponseCode(409).setHeader("Content-Type", "application/json").setBody(
            JSONObject().put("error", JSONObject().put("code", "RALLY_OVERLAP").put("message", "x").put("details", JSONObject().put("rallyId", "r2"))).toString())
        val refusals = listOf(
            { overlap } to CorrectionProblem.OVERLAP,
            { refuse(409, "RALLY_LIST_STALE") } to CorrectionProblem.STALE,
            { refuse(422, "INVALID_INTERVAL") } to CorrectionProblem.OUTSIDE,
            { refuse(422, "SPLIT_POINT_OUTSIDE") } to CorrectionProblem.OUTSIDE,
            { refuse(409, "LIST_NOT_READY") } to CorrectionProblem.NOT_READY,
            { refuse(409, "MOCK_LIST_NOT_CONFIRMABLE") } to CorrectionProblem.DEMO,
            { refuse(409, "JOB_NOT_REVIEWABLE") } to CorrectionProblem.REFUSED,
        )
        refusals.forEach { (answer, problem) ->
            on("POST /rallies/r1/move") { answer() }
            version++  // somebody else's change: the reload after the refusal must bring it to the screen
            vm.moveRally("r1", 2_000, 16_000) { fail("the app treated a refused correction as done") }
            await("the refusal") { vm.analysis.value.correctionProblem != null }
            assertEquals(problem, vm.analysis.value.correctionProblem)
            assertEquals(if (problem == CorrectionProblem.OVERLAP) 2 else null, vm.analysis.value.overlapsRally)
            assertEquals(version, vm.analysis.value.rallies!!.version)
            assertFalse(vm.analysis.value.correcting)
            vm.clearCorrectionProblem()
        }
        // A refusal is never followed by a second attempt, and the cards are not read again for it.
        assertEquals(refusals.size, requests.count { it == "POST /rallies/r1/move" })
        assertFalse(requests.any { it.endsWith("/review-cards") })
    }

    @Test fun aCorrectionWhoseAnswerWasLostIsFoundOnTheListAndIsNotSentAgain() {
        var version = 3
        val vm = withRallyList {
            if (version == 3) rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000))
            else rallies(version, rally("r1", 1, 2_000, 9_000), rally("r-cut", 2, 15_000, 20_000), rally("r2", 3, 20_000, 24_000))
        }
        on("POST /rallies/r2/split") {
            version = 4  // the server applied the split; only its answer never arrives
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        var done = false
        vm.splitRally("r2", 20_000) { done = true }
        await("the correction") { done }
        assertNull(vm.analysis.value.correctionProblem)
        assertEquals(4, vm.analysis.value.rallies!!.version)
        assertEquals(1, requests.count { it == "POST /rallies/r2/split" })
    }

    @Test fun aListThatMovedOnForAnotherReasonIsNotTakenForAnAppliedCorrection() {
        var version = 3
        val vm = withRallyList { rallies(version, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        on("POST /rallies/r2/split") {
            // The split never reached the list. A winner decision that was still on its way moved the version on.
            version = 4
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        vm.splitRally("r2", 20_000) { fail("the rally is still in one piece, so nothing was done") }
        await("the failure") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
        assertEquals("the screen still shows what the server holds", 4, vm.analysis.value.rallies!!.version)
    }

    @Test fun everyKindOfCorrectionIsRecognisedOnTheListWhenItsAnswerWasLost() {
        fun user(json: JSONObject) = json.put("origin", "USER")
        val before = listOf(rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000))
        val lost = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        // What the server holds after each correction, and the call that asked for it.
        val cases = listOf<Triple<String, List<JSONObject>, (AppViewModel, () -> Unit) -> Unit>>(
            Triple("POST /analyses/J/rallies", listOf(before[0], user(rally("r-new", 2, 10_000, 13_000)), rally("r2", 3, 15_000, 24_000))) { vm, done -> vm.addRally(10_000, 13_000, onDone = done) },
            Triple("POST /rallies/r2/move", listOf(before[0], rally("r2", 2, 15_000, 26_000))) { vm, done -> vm.moveRally("r2", 15_000, 26_000, onDone = done) },
            Triple("POST /rallies/r2/merge-previous", listOf(rally("r2", 1, 2_000, 24_000))) { vm, done -> vm.mergeWithPrevious("r2", onDone = done) },
        )
        cases.forEach { (request, after, call) ->
            var applied = false
            val vm = withRallyList { if (applied) rallies(4, *after.toTypedArray()) else rallies(3, *before.toTypedArray()) }
            on(request) { applied = true; lost() }
            var done = false
            call(vm) { done = true }
            await("$request to be found on the list") { done }
            assertNull(request, vm.analysis.value.correctionProblem)
            assertEquals(request, 1, requests.count { it == request })
        }
    }

    @Test fun aConfirmationWhoseAnswerWasLostIsFoundOnTheList() {
        var confirmed = false
        val vm = withRallyList { rallies(7, rally("r1", 1, 2_000, 9_000, "VERIFIED"), confirmed = confirmed) }
        on("POST /analyses/J/rally-list/confirm") {
            confirmed = true  // a confirmation does not move the list version, so only the list itself can tell
            MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
        }
        var done = false
        vm.confirmRallyList { done = true }
        await("the confirmation") { done }
        assertNull(vm.analysis.value.correctionProblem)
        assertTrue(vm.analysis.value.rallies!!.confirmed)
    }

    @Test fun aListThatIsNewerThanTheJobTheAppKnowsIsStillTheListToWorkOn() {
        var version = 3
        val vm = withRallyList(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 3)) { rallies(version, rally("r1", 1, 2_000, 9_000)) }
        // A winner decision whose answer was lost: the server moved on, the job in memory did not.
        version = 4
        vm.loadRallies("A")
        await("the list of now") { vm.analysis.value.rallies!!.version == 4 }
        assertEquals(3, vm.analysis.value.job!!.rallyListVersion)
        assertEquals("a screen that waited for the job to catch up would wait for ever", 4, vm.analysis.value.currentRallies!!.version)
    }

    @Test fun anOlderListThatArrivesLateDoesNotReplaceANewerOne() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        val calls = java.util.concurrent.atomic.AtomicInteger()
        on("GET /analyses/J/rallies") {
            // The first read is slow and still shows version 4. The second one is fast and shows version 5.
            if (calls.incrementAndGet() == 1) ok(rallies(4, rally("r1", 1, 2_000, 9_000))).setBodyDelay(600, java.util.concurrent.TimeUnit.MILLISECONDS)
            else ok(rallies(5, rally("r1", 1, 2_000, 9_000)))
        }
        vm.loadRallies("A")
        vm.loadRallies("A")
        await("the newer list") { vm.analysis.value.rallies!!.version == 5 }
        // Long enough for the slow answer to arrive and be looked at.
        repeat(2) { settle() }
        assertEquals(5, vm.analysis.value.rallies!!.version)
    }

    @Test fun aCorrectionWhoseAnswerTheAppCanNotReadIsJudgedByTheListAndDoesNotStopTheApp() {
        var version = 3
        val vm = withRallyList {
            if (version == 3) rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000))
            // The user made the new rally, and the list says so.
            else rallies(version, rally("r1", 1, 2_000, 9_000), rally("r-new", 2, 10_000, 13_000).put("origin", "USER"), rally("r2", 3, 15_000, 24_000))
        }
        on("POST /analyses/J/rallies") {
            version = 4
            // The server added the rally, and its answer names a score without the match: the app can not read it.
            val unreadable = rally("r-new", 2, 10_000, 13_000).put("scoreAfter", JSONObject().put("set", 1).put("home", 1).put("away", 0))
            MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody(corrected(job("J", "video-A", "NEEDS_REVIEW", open = 3), unreadable).toString())
        }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1, "HOME"), card("c-new", 2).put("rallyId", "r-new"), card("c2", 3))) }
        var done = false
        vm.addRally(10_000, 13_000) { done = true }
        await("the correction") { done }
        // The list the app read after the request holds the new rally, so the correction was made.
        assertEquals(listOf("r1", "r-new", "r2"), vm.analysis.value.rallies!!.rallies.map { it.id })
        assertNull(vm.analysis.value.correctionProblem)
        assertFalse(vm.analysis.value.correcting)
    }

    @Test fun aCorrectionThatNeverReachedTheServerSaysSoAndIsNotCalledDone() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        on("POST /rallies/r2/merge-previous") { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        vm.mergeWithPrevious("r2") { fail("the list did not change, so nothing was done") }
        await("the failure") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
        assertEquals(3, vm.analysis.value.rallies!!.version)
        assertEquals(1, requests.count { it == "POST /rallies/r2/merge-previous" })
    }

    @Test fun aSecondTapIsNotSentWhileTheFirstCorrectionIsOnItsWay() {
        var version = 3
        val vm = withRallyList { rallies(version, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        on("POST /analyses/J/rallies") {
            version = 4
            MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBodyDelay(400, java.util.concurrent.TimeUnit.MILLISECONDS)
                .setBody(corrected(job("J", "video-A", "NEEDS_REVIEW", open = 3), rally("r-new", 2, 10_000, 13_000)).toString())
        }

        var done = 0
        vm.addRally(10_000, 13_000) { done++ }
        // The button is still on screen for a moment. A second tap must not add the rally twice.
        vm.addRally(10_000, 13_000) { done++ }
        assertTrue(vm.analysis.value.correcting)
        await("the correction") { done > 0 && !vm.analysis.value.correcting }

        assertEquals(1, done)
        assertEquals(1, requests.count { it == "POST /analyses/J/rallies" })
    }

    @Test fun confirmingTheListNamesTheVersionTheUserSaw() {
        var confirmed = false
        val sent = CopyOnWriteArrayList<JSONObject>()
        val vm = withRallyList { rallies(7, rally("r1", 1, 2_000, 9_000, "VERIFIED"), confirmed = confirmed) }
        on("POST /analyses/J/rally-list/confirm") { request ->
            sent += JSONObject(request.body.readUtf8())
            confirmed = true
            ok(JSONObject().put("job", job("J", "video-A", "COMPLETE", open = 0).put("rallyListVersion", 7).put("listConfirmed", true)).put("reportRevision", 9))
        }
        var done = false
        vm.confirmRallyList { done = true }
        await("the confirmation") { done }
        assertEquals(7, sent.single().getInt("expectedListVersion"))
        assertTrue(vm.analysis.value.rallies!!.confirmed)
        assertTrue(vm.analysis.value.job!!.listConfirmed)
    }

    /** A view model that follows job J of match A and has read these cards. */
    private fun withCards(cards: () -> JSONObject): AppViewModel {
        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/J/review-cards") { ok(cards()) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        return vm
    }

    @Test fun theReviewOpensOnTheQuestionOfTheRallyItWasSentTo() {
        val vm = withCards { deck(card("c1", 1, "HOME"), card("c2", 2, "UNSURE"), card("c3", 3)) }

        vm.loadReview(atRally = "rally-c2")
        await("the cards") { vm.analysis.value.deck != null }
        // "Not sure" is an answer, so the first open card is another one. The review still opens where it was sent.
        assertEquals("c2", vm.analysis.value.card!!.id)

        // A rally that has left the list: the review falls back to the first card that needs an answer.
        vm.loadReview(atRally = "gone")
        await("the fallback") { vm.analysis.value.card?.id == "c3" }
    }

    @Test fun aReloadKeepsTheCardOnScreenWhereverTheNewCardsPutIt() {
        var cards = deck(card("c1", 1, "HOME"), card("c2", 2), card("c3", 3))
        val vm = withCards { cards }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.moveReview(1)
        assertEquals("c3", vm.analysis.value.card!!.id)

        // A rally was added before it, so the card on screen is now the fourth and not the third.
        cards = deck(card("c-new", 1), card("c1", 2, "HOME"), card("c2", 3), card("c3", 4))
        vm.loadReview(keepCursor = true)
        await("the new cards") { vm.analysis.value.deck!!.cards.size == 4 }
        assertEquals("c3", vm.analysis.value.card!!.id)

        // Its rally was merged away. The card that happens to stand at the old place belongs to another rally and
        // is answered, so the review does not show it: it goes to the first card that still needs an answer.
        cards = deck(card("c-new", 1, "HOME"), card("c1", 2, "HOME"), card("c2", 3, "AWAY"), card("c4", 4, "HOME"), card("c5", 5))
        vm.loadReview(keepCursor = true)
        await("the deck without the card") { vm.analysis.value.deck!!.cards.none { it.id == "c3" } }
        assertEquals("c5", vm.analysis.value.card!!.id)
    }

    @Test fun aDetailCardThatLeavesTheDeckGivesWayToTheWinnerQuestionOfItsOwnRally() {
        fun detail(id: String, rally: String, sequence: Int) = card(id, sequence, "ATTACK").put("rallyId", rally).put("questionType", "TERMINAL_ACTION").put("scope", "DETAIL")
        var cards = deck(card("c1", 1, "HOME"), card("c2", 2, "HOME"), detail("d2", "rally-c2", 2), card("c3", 3))
        val vm = withCards { cards }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.moveReview(-1)
        assertEquals("d2", vm.analysis.value.card!!.id)

        // The user turns the detail questions off while one of them is on screen.
        cards = deck(card("c1", 1, "HOME"), card("c2", 2, "HOME"), card("c3", 3))
        vm.loadReview(keepCursor = true)
        await("the deck without detail cards") { vm.analysis.value.deck!!.cards.size == 3 }
        assertEquals("the same rally stays on screen", "c2", vm.analysis.value.card!!.id)
    }

    @Test fun pastTheLastCardAReloadStaysPastTheLastCard() {
        var cards = deck(card("c1", 1, "HOME"), card("c2", 2, "AWAY"))
        val vm = withCards { cards }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        assertNull("every card is answered", vm.analysis.value.card)

        // A rally was added. The end of the review does not turn into whichever card now stands at the old place.
        cards = deck(card("c1", 1, "HOME"), card("c-new", 2), card("c2", 3, "AWAY"))
        vm.loadReview(keepCursor = true)
        await("the longer deck") { vm.analysis.value.deck!!.cards.size == 3 }
        assertNull(vm.analysis.value.card)
    }

    @Test fun afterACorrectionTheReviewStaysOnTheCorrectedRallyEvenWhenItHasNothingToAsk() {
        var version = 3
        val vm = withRallyList { rallies(version, rally("rally-c1", 1, 2_000, 9_000), rally("rally-c2", 2, 15_000, 24_000), rally("rally-c3", 3, 30_000, 41_000)) }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1), card("c2", 2, "HOME"), card("c3", 3))) }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        assertEquals("c1", vm.analysis.value.card!!.id)
        on("POST /rallies/rally-c2/move") {
            version = 4
            ok(corrected(job("J", "video-A", "NEEDS_REVIEW"), rally("rally-c2", 2, 14_000, 24_000)))
        }

        var done = false
        vm.moveRally("rally-c2", 14_000, 24_000) { done = true }
        await("the correction") { done }

        // A moved start reopens no question. The review shows the rally the user corrected, not the first open card.
        assertEquals("c2", vm.analysis.value.card!!.id)
    }

    @Test fun aCorrectionMadeFromTheOldCardsGoesOnWithoutTheRallyTheReviewWasOpenedFor() {
        // The review was opened for rally 2, its first read failed, and the person corrects rally 3 from the card that was still there.
        listOf(true, false).forEach { cardsComeAfterIt ->
            val vm = withRallyList { rallies(3, rally("rally-c1", 1, 2_000, 9_000), rally("rally-c2", 2, 15_000, 24_000), rally("rally-c3", 3, 30_000, 41_000)) }
            var down = false
            on("GET /analyses/J/review-cards") { if (down) refuse(503, "INTERNAL") else ok(deck(card("c1", 1, "HOME"), card("c2", 2, "UNSURE"), card("c3", 3))) }
            on("POST /rallies/rally-c3/move") { down = !cardsComeAfterIt; ok(corrected(job("J", "video-A", "NEEDS_REVIEW"), rally("rally-c3", 3, 30_000, 38_000))) }
            vm.loadReview()
            await("the cards") { vm.analysis.value.card?.id == "c3" }
            down = true
            vm.loadReview(atRally = "rally-c2", screen = "second")
            await("the failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
            assertEquals(ReviewGoal("second", atRally = "rally-c2"), vm.analysis.value.reviewGoal)
            var done = false
            vm.moveRally("rally-c3", 30_000, 38_000, "editor") { done = true }
            await("the correction") { done }
            assertNull("cards after the correction: $cardsComeAfterIt", vm.analysis.value.reviewGoal)
            assertEquals("the review counts as opened, though its first cards never came", "second", vm.analysis.value.reviewOpenedOn)

            down = false
            vm.retryReview("A")
            await("the cards of now") { !vm.analysis.value.cardReads.failed && !vm.analysis.value.readingCards && vm.analysis.value.reviewProblem == null }
            assertEquals("cards after the correction: $cardsComeAfterIt", "c3", vm.analysis.value.card?.id)
        }
    }

    @Test fun cardsThatLeftTheServerBeforeACorrectionDoNotTakeThePlaceOfTheOnesAfterIt() {
        val vm = withRallyList { rallies(3, rally("rally-c1", 1, 2_000, 9_000), rally("rally-c2", 2, 15_000, 24_000)) }
        val slow = CountDownLatch(1)
        val reads = AtomicInteger()
        on("GET /analyses/J/review-cards") {
            when (reads.incrementAndGet()) {
                1 -> ok(deck(card("c1", 1), card("c2", 2)))
                2 -> { slow.await(8, TimeUnit.SECONDS); ok(deck(card("c1", 1), card("c2", 2))) }
                else -> ok(deck(card("c1", 1), card("c2", 2), card("c-new", 3)))
            }
        }
        on("POST /rallies/rally-c2/split") { ok(corrected(job("J", "video-A", "NEEDS_REVIEW"), rally("rally-c2", 2, 15_000, 20_000))) }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.loadReview(keepCursor = true)
        await("the slow read") { reads.get() == 2 }
        var done = false
        vm.splitRally("rally-c2", 20_000) { done = true }
        await("the correction") { done }
        assertEquals("c2", vm.analysis.value.card!!.id)
        slow.countDown()
        settle()
        assertEquals("the two halves of the rally stay two questions", listOf("c1", "c2", "c-new"), vm.analysis.value.deck!!.cards.map { it.id })
        assertFalse(vm.analysis.value.readingCards)
    }

    @Test fun theCardsOfACorrectionMadeWithTheOldChoiceLeaveTheScreenToTheReadAfterTheSwitch() {
        val vm = withRallyList { rallies(3, rally("rally-c1", 1, 2_000, 9_000), rally("rally-c2", 2, 15_000, 24_000)) }
        val afterTheCorrection = CountDownLatch(1)
        val reads = AtomicInteger()
        on("GET /analyses/J/review-cards") {
            when (reads.incrementAndGet()) {
                1 -> ok(deck(card("c1", 1, "HOME"), card("c2", 2)))
                2 -> { afterTheCorrection.await(8, TimeUnit.SECONDS); ok(deck(card("c1", 1, "HOME"), card("c2", 2))) }
                else -> ok(deck(card("c1", 1, "HOME"), detailCard("c1t", "c1", 1, "TERMINAL_ACTION"), card("c2", 2)))
            }
        }
        on("POST /rallies/rally-c2/split") { ok(corrected(job("J", "video-A", "NEEDS_REVIEW"), rally("rally-c2", 2, 15_000, 20_000))) }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        var done = false
        vm.splitRally("rally-c2", 20_000) { done = true }
        await("the read after the correction") { reads.get() == 2 }
        vm.setDetailQuestions(true)
        await("the detail questions") { vm.analysis.value.deck!!.cards.size == 3 }
        afterTheCorrection.countDown()
        await("the correction") { done }
        assertEquals(listOf("c1", "c1t", "c2"), vm.analysis.value.deck!!.cards.map { it.id })
        assertEquals("c2", vm.analysis.value.card!!.id)
        assertFalse(vm.analysis.value.readingCards)
    }

    @Test fun theGoalOfAReviewThatWasLeftBeforeItsCardsCameDoesNotMoveTheReviewBelowIt() {
        var down = false
        val vm = reviewing { _, _ -> if (down) refuse(503, "INTERNAL") else ok(deck(card("A1", 1, "HOME"), card("A2", 2, "UNSURE"), card("A3", 3))) }
        assertEquals("A3", vm.analysis.value.card?.id)
        // From the rally list the person opened rally 2 in a second review, which got no cards, and went back to the first one.
        down = true
        vm.loadReview(atRally = "rally-A2", screen = "second")
        await("the failure") { vm.analysis.value.reviewProblem == ReviewProblem.LOAD_FAILED }
        assertNull(vm.analysis.value.reviewOpenedOn)
        down = false
        vm.loadReview(keepCursor = true, screen = "first")
        await("the cards") { vm.analysis.value.reviewProblem == null && !vm.analysis.value.readingCards }
        assertEquals("A3", vm.analysis.value.card?.id)

        // The second review again, this time with its cards: it has shown its rally, and says so to its screen.
        vm.loadReview(atRally = "rally-A2", screen = "second")
        await("its rally") { vm.analysis.value.card?.id == "A2" }
        assertEquals("second", vm.analysis.value.reviewOpenedOn)
    }

    @Test fun confirmingTheListLeavesTheReviewOnTheCardItShowed() {
        val vm = withRallyList { rallies(7, rally("rally-c1", 1, 2_000, 9_000, "VERIFIED"), rally("rally-c2", 2, 15_000, 24_000, "VERIFIED")) }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1, "HOME"), card("c2", 2, "AWAY"))) }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.moveReview(-1)
        assertEquals("c2", vm.analysis.value.card!!.id)
        on("POST /analyses/J/rally-list/confirm") { ok(JSONObject().put("job", job("J", "video-A", "COMPLETE", open = 0).put("rallyListVersion", 7).put("listConfirmed", true)).put("reportRevision", 9)) }

        var done = false
        vm.confirmRallyList { done = true }
        await("the confirmation") { done }

        assertEquals("c2", vm.analysis.value.card!!.id)
    }

    @Test fun aWinnerDecisionMakesTheListInMemoryOldUntilItIsReadAgain() {
        var version = 3
        val vm = withRallyList(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 3)) { rallies(version, rally("rally-c1", 1, 2_000, 9_000)) }
        assertEquals(3, vm.analysis.value.currentRallies!!.version)
        on("POST /review-cards/c1/decisions") {
            version = 4
            ok(JSONObject().put("job", job("J", "video-A", "NEEDS_REVIEW", open = 1).put("rallyListVersion", 4)).put("reportRevision", 2))
        }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }

        vm.answerReview("HOME")
        await("the decision") { vm.analysis.value.job!!.rallyListVersion == 4 && !vm.analysis.value.saving }

        // The server would refuse a correction of version 3, so no screen may offer one on it.
        assertEquals(3, vm.analysis.value.rallies!!.version)
        assertNull(vm.analysis.value.currentRallies)
        vm.loadRallies("A")
        await("the list of now") { vm.analysis.value.rallies!!.version == 4 }
        assertEquals(4, vm.analysis.value.currentRallies!!.version)
    }

    @Test fun askingForTheListAgainStartsWithTheJobWhenThereIsNone() {
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        on("GET /analyses/J/rallies") { ok(rallies(1, rally("r1", 1, 2_000, 9_000))) }

        // The first read of the job failed: without a job there is no list to ask for.
        vm.retryRallies("A")
        await("the question for the job") { requests.contains("GET /videos/video-A/analyses/latest") }
        assertFalse(requests.any { it.endsWith("/rallies") })

        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        vm.retryRallies("A")
        await("the job") { vm.analysis.value.job != null }
        vm.retryRallies("A")
        await("the list") { vm.analysis.value.rallies != null }
        assertEquals(RalliesLoad.READY, vm.analysis.value.ralliesLoad)
    }

    @Test fun aListThatCanNotBeReadSaysSoAndKeepsTheListItHad() {
        var reachable = true
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("GET /analyses/J/rallies") { if (reachable) ok(rallies(4, rally("r1", 1, 2_000, 9_000))) else MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }

        reachable = false
        vm.loadRallies("A")
        await("the failed read") { vm.analysis.value.ralliesLoad == RalliesLoad.UNREACHABLE }
        assertEquals(3, vm.analysis.value.rallies!!.version)

        reachable = true
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.rallies!!.version == 4 }
        assertEquals(RalliesLoad.READY, vm.analysis.value.ralliesLoad)
    }

    private val lost = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }

    @Test fun aCorrectionThatIsTriedAgainAfterItsFirstAttemptGotThroughIsDoneAndNotAskedForOnceMore() {
        var merged = false
        var listReadable = true
        val vm = withRallyList {
            if (merged) rallies(4, rally("r2", 1, 2_000, 24_000), rally("r3", 2, 30_000, 41_000))
            else rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000), rally("r3", 3, 30_000, 41_000))
        }
        val list = script.getValue("GET /analyses/J/rallies")
        on("GET /analyses/J/rallies") { request -> if (listReadable) list(request) else lost() }
        on("POST /rallies/r2/merge-previous") {
            if (merged) refuse(409, "RALLY_LIST_STALE") else { merged = true; lost() }
        }

        // The server applies the merge. Neither its answer nor the list that is read next arrives.
        listReadable = false
        vm.mergeWithPrevious("r2") { fail("the app does not know yet whether the merge got through") }
        await("the failure") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
        assertEquals(RalliesLoad.UNREACHABLE, vm.analysis.value.ralliesLoad)

        // The user taps again. The server says the list has moved on, and the list shows why: the merge is there.
        // Asking the user to merge once more would take away the rally before, which is another rally now.
        listReadable = true
        var done = false
        vm.mergeWithPrevious("r2") { done = true }
        await("the second attempt") { done }
        assertNull(vm.analysis.value.correctionProblem)
        assertEquals(listOf("r2", "r3"), vm.analysis.value.rallies!!.rallies.map { it.id })
        assertEquals(2, requests.count { it == "POST /rallies/r2/merge-previous" })
    }

    @Test fun aRefusalWhoseListCouldNotBeReadDoesNotClaimThatTheListWasRead() {
        var listReadable = true
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        val list = script.getValue("GET /analyses/J/rallies")
        on("GET /analyses/J/rallies") { request -> if (listReadable) list(request) else lost() }
        on("POST /rallies/r1/move") { refuse(409, "RALLY_LIST_STALE") }

        listReadable = false
        vm.moveRally("r1", 2_000, 10_000) { fail("the server refused") }
        await("the refusal") { vm.analysis.value.correctionProblem != null }
        // "The app read the list again, redo the correction" would be false: there is no new list to redo it on.
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
        assertEquals(RalliesLoad.UNREACHABLE, vm.analysis.value.ralliesLoad)
        assertEquals(3, vm.analysis.value.rallies!!.version)
    }

    @Test fun anAppliedCorrectionWhoseListCouldNotBeReadLeavesNoOlderListOnScreen() {
        var listReadable = true
        val vm = withRallyList(job("J", "video-A", "COMPLETE", open = 0).put("rallyListVersion", 7)) { rallies(7, rally("r1", 1, 2_000, 9_000, "VERIFIED")) }
        val list = script.getValue("GET /analyses/J/rallies")
        on("GET /analyses/J/rallies") { request -> if (listReadable) list(request) else lost() }
        on("POST /analyses/J/rally-list/confirm") {
            ok(JSONObject().put("job", job("J", "video-A", "COMPLETE", open = 0).put("rallyListVersion", 7).put("listConfirmed", true)).put("reportRevision", 9))
        }

        listReadable = false
        var done = false
        vm.confirmRallyList { done = true }
        await("the confirmation") { done }
        // The list in memory says "not confirmed", and a confirmation moves no version, so nothing else would mark it as old.
        assertTrue(vm.analysis.value.job!!.listConfirmed)
        assertNull(vm.analysis.value.currentRallies)
        assertEquals(RalliesLoad.UNREACHABLE, vm.analysis.value.ralliesLoad)
    }

    @Test fun aSplitThatIsFoundOnTheListBringsUpTheQuestionOfTheNewPart() {
        var cut = false
        val vm = withRallyList {
            if (cut) rallies(4, rally("rally-c1", 1, 2_000, 9_000), rally("rally-new", 2, 15_000, 20_000).put("origin", "USER"), rally("rally-c2", 3, 20_000, 24_000))
            else rallies(3, rally("rally-c1", 1, 2_000, 9_000), rally("rally-c2", 2, 15_000, 24_000))
        }
        on("GET /analyses/J/review-cards") {
            if (cut) ok(deck(card("c1", 1, "HOME"), card("c-new", 2).put("rallyId", "rally-new"), card("c2", 3, "HOME")))
            else ok(deck(card("c1", 1, "HOME"), card("c2", 2, "HOME")))
        }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }
        vm.moveReview(-1)
        assertEquals("c2", vm.analysis.value.card!!.id)
        on("POST /rallies/rally-c2/split") { cut = true; lost() }

        var done = false
        vm.splitRally("rally-c2", 20_000) { done = true }
        await("the split") { done }
        // The answer was lost, so the app learned of the new part from the list. Its question still comes up first.
        assertEquals("c-new", vm.analysis.value.card!!.id)
    }

    @Test fun theJobAndTheListOfACorrectionReachTheScreenTogether() {
        var version = 3
        val held = java.util.concurrent.CountDownLatch(1)
        val vm = withRallyList(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 3)) {
            if (version == 3) rallies(3, rally("r1", 1, 2_000, 9_000)) else rallies(4, rally("r1", 1, 2_000, 10_000))
        }
        val list = script.getValue("GET /analyses/J/rallies")
        on("GET /analyses/J/rallies") { request -> held.await(15, java.util.concurrent.TimeUnit.SECONDS); list(request) }
        on("POST /rallies/r1/move") {
            version = 4
            ok(corrected(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 4), rally("r1", 1, 2_000, 10_000)))
        }

        var done = false
        vm.moveRally("r1", 2_000, 10_000) { done = true }
        await("the answer of the server") { requests.contains("GET /analyses/J/rallies") }
        settle()
        // The answer is in and the list is still being read. A job that ran ahead of its list would make the editor
        // show "loading" in place of the video until the list arrives.
        assertTrue(vm.analysis.value.correcting)
        assertEquals(3, vm.analysis.value.currentRallies!!.version)
        held.countDown()
        await("the correction") { done }
        assertEquals(listOf(4, 4), listOf(vm.analysis.value.job!!.rallyListVersion, vm.analysis.value.currentRallies!!.version))
    }

    @Test fun aNewJobOfTheSameMatchStartsWithoutTheCardsAndTheListOfTheOldOne() {
        var latest = job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 12)
        on("GET /videos/video-A/analyses/latest") { ok(latest) }
        on("GET /analyses/J/rallies") { ok(rallies(12, rally("old", 1, 2_000, 9_000))) }
        on("GET /analyses/J/review-cards") { ok(deck(card("c1", 1), card("c2", 2))) }
        on("GET /analyses/J2/rallies") { ok(rallies(0, rally("new", 1, 5_000, 8_000))) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadRallies("A")
        vm.loadReview()
        await("the list and the cards") { vm.analysis.value.rallies != null && vm.analysis.value.deck != null }

        // The video was analysed again. Nothing the user saw of the first job describes the second one.
        latest = job("J2", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 0)
        vm.watchAnalysis("A", startIfMissing = false)
        await("the new job") { vm.analysis.value.job?.id == "J2" }
        assertNull(vm.analysis.value.rallies)
        assertNull(vm.analysis.value.deck)

        // The list of the new job starts at version 0. The old list, at version 12, must not win over it.
        vm.loadRallies("A")
        await("the list of the new job") { vm.analysis.value.rallies != null }
        assertEquals(listOf("new"), vm.analysis.value.rallies!!.rallies.map { it.id })
    }

    @Test fun aVideoTheServerNoLongerHoldsTakesItsListAndItsCardsOffTheScreen() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rally("r2", 2, 15_000, 24_000)) }
        vm.loadReview()
        await("the cards") { vm.analysis.value.deck != null }

        // Somebody deleted the video on the server, and its job went with it. A list without a job can not be
        // corrected: a tap on it would do nothing and say nothing.
        on("GET /videos/video-A/analyses/latest") { refuse(404, "VIDEO_NOT_FOUND") }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the refusal") { vm.analysis.value.jobLoad == JobLoad.VIDEO_MISSING }
        assertNull(vm.analysis.value.job)
        assertNull(vm.analysis.value.rallies)
        assertNull(vm.analysis.value.deck)
    }

    @Test fun aCorrectionThatIsOnItsWayWhenTheMatchGetsAnotherJobDoesNotHoldUpTheNewJob() {
        val held = java.util.concurrent.CountDownLatch(1)
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("POST /rallies/r1/move") {
            held.await(15, java.util.concurrent.TimeUnit.SECONDS)
            ok(corrected(job("J", "video-A", "NEEDS_REVIEW"), rally("r1", 1, 2_000, 10_000)))
        }
        on("GET /analyses/J2/rallies") { ok(rallies(0, rally("n1", 1, 5_000, 8_000))) }
        on("GET /analyses/J2/review-cards") { ok(deck(card("d1", 1))) }
        on("POST /rallies/n1/move") { ok(corrected(job("J2", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 1), rally("n1", 1, 5_000, 9_000))) }

        var oldDone = false
        vm.moveRally("r1", 2_000, 10_000) { oldDone = true }
        await("the first correction at the server") { requests.contains("POST /rallies/r1/move") }
        assertTrue(vm.analysis.value.correcting)

        // The video was analysed again while that answer was still on its way.
        on("GET /videos/video-A/analyses/latest") { ok(job("J2", "video-A", "NEEDS_REVIEW")) }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the new job") { vm.analysis.value.job?.id == "J2" }
        assertFalse("the new job waits for no correction of the old one", vm.analysis.value.correcting)

        // The late answer belongs to the old job: it changes nothing on screen and closes no editor.
        held.countDown()
        settle()
        assertFalse(oldDone)
        assertEquals("J2", vm.analysis.value.job!!.id)
        assertNull(vm.analysis.value.rallies)

        vm.loadRallies("A")
        await("the list of the new job") { vm.analysis.value.rallies != null }
        var newDone = false
        vm.moveRally("n1", 5_000, 9_000) { newDone = true }
        await("the correction of the new job") { newDone }
        assertEquals(1, requests.count { it == "POST /rallies/n1/move" })
    }

    /** A server that takes the request and never answers it. */
    private val silent = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.NO_RESPONSE) }

    @Test fun aCorrectionKeepsTheScreenOnlyForItsShortWaitWhenTheCardsDoNotArrive() {
        var version = 3
        val vm = withRallyList { if (version == 3) rallies(3, rally("r1", 1, 2_000, 9_000)) else rallies(4, rally("r1", 1, 2_000, 10_000)) }
        vm.correctionTimeoutMs = 400
        on("POST /rallies/r1/move") {
            version = 4
            ok(corrected(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 4), rally("r1", 1, 2_000, 10_000)))
        }
        on("GET /analyses/J/review-cards") { silent() }

        var done = false
        vm.moveRally("r1", 2_000, 10_000) { done = true }
        // The screen that sent the correction holds the user until this is over. The cards are the last thing it reads.
        await("the correction") { done }
        assertFalse(vm.analysis.value.correcting)
        assertEquals(4, vm.analysis.value.rallies!!.version)
    }

    @Test fun aCorrectionWhoseAnswerDoesNotComeGivesUpAfterItsShortWait() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        vm.correctionTimeoutMs = 400
        on("POST /rallies/r1/move") { silent() }
        vm.moveRally("r1", 2_000, 10_000) { fail("the list does not show the move") }
        await("the outcome") { vm.analysis.value.correctionProblem != null }
        assertFalse(vm.analysis.value.correcting)
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
    }

    @Test fun aCorrectionWhoseListDoesNotComeGivesUpAfterItsShortWait() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        vm.correctionTimeoutMs = 400
        on("POST /rallies/r1/move") { ok(corrected(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 4), rally("r1", 1, 2_000, 10_000))) }
        on("GET /analyses/J/rallies") { silent() }
        var done = false
        vm.moveRally("r1", 2_000, 10_000) { done = true }
        await("the outcome") { done }
        assertFalse(vm.analysis.value.correcting)
        assertEquals(RalliesLoad.UNREACHABLE, vm.analysis.value.ralliesLoad)
    }

    @Test fun anAnswerThatIsNotAListOfThisVersionIsToldApartFromNoAnswer() {
        var answer: () -> MockResponse = { ok(JSONObject().put("rallies", JSONArray())) }
        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/J/rallies") { answer() }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }

        // A server from before the corrections sends the rallies and nothing else. Asking again changes nothing.
        vm.loadRallies("A")
        await("the answer") { vm.analysis.value.ralliesLoad != RalliesLoad.LOADING }
        assertEquals(RalliesLoad.OUTDATED, vm.analysis.value.ralliesLoad)
        assertNull(vm.analysis.value.rallies)

        // No answer and a refusal are worth another try.
        listOf(lost, { refuse(500, "INTERNAL_ERROR") }).forEach { failure ->
            answer = failure
            vm.loadRallies("A")
            await("the failure") { vm.analysis.value.ralliesLoad != RalliesLoad.LOADING }
            assertEquals(RalliesLoad.UNREACHABLE, vm.analysis.value.ralliesLoad)
        }
    }

    // ----- The match rule (ADR-0115) -----

    private fun draftWithRule(rules: MatchRules): StoredState {
        val file = File(context.filesDir, "draft.mp4").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        return StoredState(draft = Draft(homeTeam = "Ev", awayTeam = "Misafir", video = video(file.path), rules = rules))
    }

    private fun rulesOf(body: JSONObject) = listOf(body.getInt("setsToWin"), body.getInt("setTarget"), body.getInt("decidingSetTarget"))

    @Test fun theRuleChosenOnTheDraftTravelsWithTheMatchToTheServer() {
        val bodies = CopyOnWriteArrayList<JSONObject>()
        on("GET /health") { ok(JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", 4L * 1024 * 1024 * 1024)) }
        onMatching("PUT /matches/[0-9a-f-]+") { request -> bodies += JSONObject(request.body.readUtf8()); ok(JSONObject()) }
        val vm = viewModel(draftWithRule(MatchRules(2, 21, 15)))
        val id = vm.startUpload()!!
        assertEquals(MatchRules(2, 21, 15), vm.state.value.matches.single { it.localId == id }.rules)
        await("the request that creates the match") { bodies.isNotEmpty() }
        assertEquals(listOf(2, 21, 15), rulesOf(bodies.first().getJSONObject("rules")))
    }

    @Test fun theDraftAfterAStartedMatchHasTheFivbRuleAgain() {
        // Only a started match empties the draft. A setup the user leaves stays, and Home offers it (MatchRulesTest).
        val vm = viewModel(draftWithRule(MatchRules(2, 21, 15)))
        vm.startUpload()
        assertEquals(MatchRules.FIVB, vm.state.value.draft.rules)
    }

    @Test fun theRallyListBringsTheRuleItsSetsWereCountedWith() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rules = MatchRules(2, 21, 15)) }
        assertEquals(MatchRules(2, 21, 15), vm.analysis.value.rallies!!.rules)
    }

    @Test fun aRallyListNamesTheMatchOfEachCountedRally() {
        val vm = withRallyList {
            rallies(3, rally("r1", 31, 2_000, 9_000, status = "VERIFIED").put("scoreAfter", JSONObject().put("match", 2).put("set", 1).put("home", 1).put("away", 0)))
        }
        assertEquals(SetPoint(1, 1, 0, match = 2), vm.analysis.value.rallies!!.rallies.single().scoreAfter)
    }

    @Test fun aRallyListWhoseScoresNameNoMatchIsTheAnswerOfAnOlderServer() {
        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        // Server 0.6 counts one match per video, so the score after a rally names no match.
        on("GET /analyses/J/rallies") {
            ok(rallies(3, rally("r1", 1, 2_000, 9_000, status = "VERIFIED").put("scoreAfter", JSONObject().put("set", 1).put("home", 1).put("away", 0))))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadRallies("A")
        await("the answer") { vm.analysis.value.ralliesLoad != RalliesLoad.LOADING }
        assertEquals(RalliesLoad.OUTDATED, vm.analysis.value.ralliesLoad)
        assertNull(vm.analysis.value.rallies)
    }

    @Test fun aRallyListWithoutARuleIsTheAnswerOfAnOlderServer() {
        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        // Server 0.5 sends the sets of the list and no rule: it counts every match with the FIVB rule.
        on("GET /analyses/J/rallies") { ok(rallies(3, rally("r1", 1, 2_000, 9_000)).apply { remove("rules") }) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadRallies("A")
        await("the answer") { vm.analysis.value.ralliesLoad != RalliesLoad.LOADING }
        assertEquals(RalliesLoad.OUTDATED, vm.analysis.value.ralliesLoad)
        assertNull(vm.analysis.value.rallies)
    }

    private fun reportWith(rules: JSONObject?): MatchReport? {
        on("GET /matches/server-A/report") { ok(report(rules)) }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.loadReport("A")
        await("the report") { vm.analysis.value.reportLoad != ReportLoad.LOADING }
        assertEquals(ReportLoad.READY, vm.analysis.value.reportLoad)
        return vm.analysis.value.report
    }

    @Test fun aReportBringsTheRuleItWasCountedWith() {
        assertEquals(MatchRules(2, 21, 15), reportWith(rulesJson(MatchRules(2, 21, 15)))!!.rules)
    }

    @Test fun aReportOfAServerBeforeTheSplitIntoMatchesSaysTheServerIsOutdatedAndDoesNotStopTheApp() {
        // Server 0.6 sends the sets of one match and its sets won; server 0.5 also names its rule without setsToWin.
        val olderScore = JSONObject().put("status", "UNKNOWN").put("setsWon", JSONObject().put("home", JSONObject.NULL).put("away", JSONObject.NULL))
            .put("sets", JSONArray()).put("stoppedAtRally", 1)
        val fixed = JSONObject().put("setTarget", 25).put("decidingSetTarget", 15).put("winBy", 2).put("decidingSetNumber", 5)
        for (rules in listOf(rulesJson(MatchRules.FIVB), fixed)) {
            on("GET /matches/server-A/report") { ok(report(rules).put("score", olderScore)) }
            val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
            vm.loadReport("A")
            await("the answer") { vm.analysis.value.reportLoad != ReportLoad.LOADING }
            assertEquals(ReportLoad.OUTDATED, vm.analysis.value.reportLoad)
            assertNull(vm.analysis.value.report)
        }
    }

    @Test fun aReportOfSeveralMatchesBringsEachMatchWithItsOwnStatistics() {
        fun team(points: Int) = JSONObject().apply {
            put("points", JSONObject().put("value", points).put("status", "MEASURED"))
            listOf("attackPoints", "blockPoints", "aces", "opponentErrors").forEach { put(it, JSONObject().put("value", JSONObject.NULL).put("status", "UNKNOWN")) }
        }
        fun player(side: String, jersey: Int, points: Int) = JSONObject().put("side", side).put("jersey", jersey).put("points", points)
            .put("attackPoints", points).put("blockPoints", 0).put("aces", 0)
        val first = partJson(listOf(SetScore(1, 25, 20, true), SetScore(2, 25, 18, true)), kind = MatchPart.MATCH, winner = "HOME",
            teams = JSONObject().put("home", team(50)).put("away", team(38)), players = JSONArray(listOf(player("HOME", 7, 12))),
            unattributed = JSONObject().put("home", 38).put("away", 38)).put("firstRally", 1).put("lastRally", 90)
        val second = partJson(listOf(SetScore(1, 25, 24, false)), number = 2, kind = MatchPart.STOPPED,
            teams = JSONObject().put("home", team(25)).put("away", team(24)), players = JSONArray(listOf(player("AWAY", 9, 4))),
            unattributed = JSONObject().put("home", 25).put("away", 20)).put("firstRally", 92).put("lastRally", 140)
        on("GET /matches/server-A/report") {
            ok(report(rulesJson(MatchRules(2, 25, 15))).put("score", JSONObject().put("status", "PARTIAL").put("matches", JSONArray(listOf(first, second)))
                .put("stoppedAtRally", 141).put("unplacedRallies", 3)))
        }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.loadReport("A")
        await("the report") { vm.analysis.value.reportLoad != ReportLoad.LOADING }
        val report = vm.analysis.value.report!!
        assertEquals(141, report.scoreStoppedAtRally)
        assertEquals(3, report.unplacedRallies)
        val (match, stopped) = report.matches
        assertEquals(listOf(1, 2), report.matches.map { it.number })
        assertEquals(Triple(MatchPart.MATCH, "HOME", 2 to 0), Triple(match.kind, match.winner, match.setsWonHome to match.setsWonAway))
        assertEquals(Triple(MatchPart.STOPPED, null, 0 to 0), Triple(stopped.kind, stopped.winner, stopped.setsWonHome to stopped.setsWonAway))
        assertEquals(listOf(1 to 90, 92 to 140), report.matches.map { it.firstRally to it.lastRally })
        assertEquals(listOf(50 to 38, 25 to 24), report.matches.map { it.home!!.points.value to it.away!!.points.value })
        assertEquals(listOf(38 to 38, 25 to 20), report.matches.map { it.unattributedHome to it.unattributedAway })
        assertEquals(listOf(listOf(true to 7), listOf(false to 9)), report.matches.map { part -> part.players.map { it.home to it.jersey } })
        assertEquals(listOf(SetScore(1, 25, 24, false)), stopped.sets)
    }

    @Test fun aReportWithoutRulesStillLoads() {
        assertNull(reportWith(null)!!.rules)
        assertNull("a rule the app can not read is no rule, and the report still shows", reportWith(JSONObject().put("setTarget", "kısa"))!!.rules)
    }

    @Test fun changingTheRuleSendsTheWholeRuleAndShowsTheListCountedWithIt() {
        // The list on screen was counted with a rule that is not the FIVB rule.
        var rules = MatchRules(3, 21, 25)
        var version = 3
        val vm = withRallyList { rallies(version, rally("r1", 1, 2_000, 9_000), rules = rules) }
        val bodies = CopyOnWriteArrayList<JSONObject>()
        on("PUT /matches/server-A/rules") { request ->
            bodies += JSONObject(request.body.readUtf8())
            rules = MatchRules(2, 21, 15)
            version = 4
            ok(JSONObject().put("id", "server-A"))
        }
        var done = 0
        vm.changeMatchRules(MatchRules(2, 21, 15)) { done++ }
        await("the change") { done > 0 }
        settle()
        assertEquals("the screen closes once", 1, done)
        // The rule touches no card, so the cards are not read again: the user waits for the list only.
        assertEquals(listOf("PUT /matches/server-A/rules", "GET /analyses/J/rallies", "GET /videos/video-A/analyses/latest"), requests.toList())
        assertEquals(setOf("setsToWin", "setTarget", "decidingSetTarget", "expectedRules"), bodies.single().keys().asSequence().toSet())
        assertEquals(listOf(2, 21, 15), rulesOf(bodies.single()))
        // The request names the rule of the list on screen, whatever rule that is.
        assertEquals(listOf(3, 21, 25), rulesOf(bodies.single().getJSONObject("expectedRules")))
        val shown = vm.analysis.value
        assertEquals(MatchRules(2, 21, 15), shown.rallies!!.rules)
        assertEquals(4, shown.rallies!!.version)
        assertFalse(shown.correcting)
        assertNull(shown.correctionProblem)
    }

    @Test fun aRuleChangeWhoseAnswerWasLostIsFoundOnTheList() {
        var rules = MatchRules.FIVB
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rules = rules) }
        on("PUT /matches/server-A/rules") { rules = MatchRules(2, 21, 15); lost() }
        var done = false
        vm.changeMatchRules(MatchRules(2, 21, 15)) { done = true }
        await("the change") { done }
        assertNull(vm.analysis.value.correctionProblem)
        assertEquals(MatchRules(2, 21, 15), vm.analysis.value.rallies!!.rules)
        assertEquals("the app never sends the rule a second time by itself", 1, requests.count { it == "PUT /matches/server-A/rules" })
    }

    @Test fun aRuleChangeThatNeverReachedTheServerSaysSo() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("PUT /matches/server-A/rules") { lost() }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the list still names the old rule") }
        await("the outcome") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
        assertFalse(vm.analysis.value.correcting)
    }

    @Test fun aRefusedRuleChangeSaysSoAndKeepsTheList() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("PUT /matches/server-A/rules") { refuse(422, "VALIDATION_ERROR") }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the server refused") }
        await("the refusal") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.REFUSED, vm.analysis.value.correctionProblem)
        assertEquals(MatchRules.FIVB, vm.analysis.value.rallies!!.rules)
    }

    @Test fun aRuleChangeMadeOnARuleTheMatchNoLongerHasIsStaleAndTheListShowsTheRuleOfNow() {
        var rules = MatchRules.FIVB
        var version = 3
        val vm = withRallyList { rallies(version, rally("r1", 1, 2_000, 9_000), rules = rules) }
        // A change the app gave up on reached the server after all. The list on screen still names FIVB.
        rules = MatchRules(2, 25, 25)
        version = 4
        on("PUT /matches/server-A/rules") { refuse(409, "MATCH_RULES_STALE") }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the server refused the change") }
        await("the refusal") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.STALE, vm.analysis.value.correctionProblem)
        assertEquals("the app read the list again and shows the rule the server has", MatchRules(2, 25, 25), vm.analysis.value.rallies!!.rules)
        assertFalse(vm.analysis.value.correcting)
        assertEquals("the app never sends the rule a second time by itself", 1, requests.count { it == "PUT /matches/server-A/rules" })

        // The user saves again. The request now names the rule the app read with the list of now.
        val bodies = CopyOnWriteArrayList<JSONObject>()
        on("PUT /matches/server-A/rules") { request ->
            bodies += JSONObject(request.body.readUtf8())
            rules = MatchRules(2, 21, 15)
            version = 5
            ok(JSONObject().put("id", "server-A"))
        }
        var done = false
        vm.changeMatchRules(MatchRules(2, 21, 15)) { done = true }
        await("the second save") { done }
        assertEquals(listOf(2, 25, 25), rulesOf(bodies.single().getJSONObject("expectedRules")))
        assertEquals(MatchRules(2, 21, 15), vm.analysis.value.rallies!!.rules)
    }

    @Test fun aStaleRuleChangeWhoseListDoesNotArriveIsUnreachable() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("PUT /matches/server-A/rules") { refuse(409, "MATCH_RULES_STALE") }
        on("GET /analyses/J/rallies") { lost() }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the server refused the change") }
        await("the outcome") { vm.analysis.value.correctionProblem != null }
        // Without the list of now there is no rule to choose against, so the screen asks for the connection.
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
    }

    @Test fun anOlderServerWithoutTheRuleRouteRefusesTheChange() {
        // Nothing is scripted for the rule route: a server before 0.6 answers 404 there.
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the server has no such route") }
        await("the refusal") { vm.analysis.value.correctionProblem != null }
        assertEquals(CorrectionProblem.REFUSED, vm.analysis.value.correctionProblem)
    }

    @Test fun aRuleChangeIsNotSentWhileACorrectionIsOnItsWay() {
        val release = CountDownLatch(1)
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        on("POST /rallies/r1/move") {
            release.await(5, TimeUnit.SECONDS)
            ok(corrected(job("J", "video-A", "NEEDS_REVIEW").put("rallyListVersion", 4), rally("r1", 1, 2_000, 10_000)))
        }
        vm.moveRally("r1", 2_000, 10_000) {}
        await("the move on its way") { vm.analysis.value.correcting }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("one change at a time") }
        release.countDown()
        await("the move") { !vm.analysis.value.correcting }
        settle()
        assertEquals(0, requests.count { it == "PUT /matches/server-A/rules" })
    }

    @Test fun aCorrectionIsNotSentWhileARuleChangeIsOnItsWay() {
        val release = CountDownLatch(1)
        var rules = MatchRules.FIVB
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rules = rules) }
        on("PUT /matches/server-A/rules") {
            release.await(5, TimeUnit.SECONDS)
            rules = MatchRules(2, 21, 15)
            ok(JSONObject())
        }
        vm.changeMatchRules(MatchRules(2, 21, 15)) {}
        await("the rule on its way") { vm.analysis.value.correcting }
        vm.moveRally("r1", 2_000, 10_000) { fail("one change at a time") }
        release.countDown()
        await("the rule") { !vm.analysis.value.correcting }
        settle()
        assertEquals(0, requests.count { it == "POST /rallies/r1/move" })
    }

    @Test fun aRuleChangeWhoseAnswerDoesNotComeGivesUpAfterItsShortWait() {
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000)) }
        vm.correctionTimeoutMs = 400
        on("PUT /matches/server-A/rules") { silent() }
        vm.changeMatchRules(MatchRules(2, 21, 15)) { fail("the list does not show the rule") }
        await("the outcome") { vm.analysis.value.correctionProblem != null }
        assertFalse(vm.analysis.value.correcting)
        assertEquals(CorrectionProblem.UNREACHABLE, vm.analysis.value.correctionProblem)
    }

    @Test fun aRuleChangeAnswerWithoutABodyCountsAsApplied() {
        var rules = MatchRules.FIVB
        val vm = withRallyList { rallies(3, rally("r1", 1, 2_000, 9_000), rules = rules) }
        on("PUT /matches/server-A/rules") { rules = MatchRules(2, 21, 15); MockResponse().setResponseCode(200) }
        var done = false
        vm.changeMatchRules(MatchRules(2, 21, 15)) { done = true }
        await("the change") { done }
        assertNull(vm.analysis.value.correctionProblem)
    }

    // ----- Slice B3: the server shows a match only to the account that owns it, and refuses with its numbers -----

    private fun refuse(status: Int, code: String, details: JSONObject) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json")
        .setBody(JSONObject().put("error", JSONObject().put("code", code).put("message", code).put("details", details)).toString())

    private val gib = 1024L * 1024 * 1024

    /** removeMatch never reads 403 as deleted. The record stays and the screen says why. */
    @Test fun aMatchTheServerDoesNotShowIsNotForgottenByRemoveMatch() {
        on("DELETE /matches/server-A") { refuse(403, "NOT_A_MEMBER") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.removeMatch("A") { fail("the app forgot a match the server did not delete") }
        await("the refusal") { vm.state.value.removalProblem != null }
        assertEquals(RemovalProblem("A", RemovalFailure.NO_ACCESS), vm.state.value.removalProblem)
        assertEquals(listOf("A"), vm.state.value.matches.map { it.localId })
    }

    @Test fun removeFromPhoneSendsNothingToTheServerAndForgetsTheMatch() {
        val recording = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-7.mp4").apply { writeBytes(ByteArray(10)) }
        val match = accepted("A").copy(video = video(recording.path))
        val vm = viewModel(StoredState(matches = listOf(match, accepted("B"))))
        vm.removeFromPhone("A")
        await("the removal") { vm.state.value.matches.none { it.localId == "A" } }
        settle()
        assertTrue("the phone asked the server nothing", requests.isEmpty())
        assertEquals(listOf("B"), vm.state.value.matches.map { it.localId })
        assertTrue("the user's recording stays on the phone", recording.exists())
    }

    @Test fun removeFromPhoneStopsTheUploadOfThatMatchFirst() {
        val file = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-8.mp4").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        val chunkArrived = CountDownLatch(1)
        val answerChunk = CountDownLatch(1)
        on("GET /health") { ok(JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", 1_000_000)) }
        onMatching("PUT /matches/[0-9a-f-]{36}") { MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody("{}") }
        onMatching("POST /matches/[0-9a-f-]{36}/uploads") { ok(JSONObject().put("uploadId", "upload-1").put("nextOffset", 0).put("chunkSizeBytes", 4 * 1024 * 1024)) }
        on("PUT /uploads/upload-1/chunks") {
            chunkArrived.countDown()
            answerChunk.await(10, TimeUnit.SECONDS)
            ok(JSONObject().put("nextOffset", 10))
        }
        val vm = viewModel(StoredState(matches = listOf(MatchRecord("U", "Ev", "Misafir", 1L, video(file.path)))))
        vm.resumeUpload("U")
        await("the first chunk on its way") { chunkArrived.count == 0L }
        vm.removeFromPhone("U")
        settle()
        assertEquals("the record stays until the upload stopped", listOf("U"), vm.state.value.matches.map { it.localId })
        answerChunk.countDown()
        await("the removal") { vm.state.value.matches.isEmpty() }
        assertNull(vm.state.value.upload)
        assertFalse(requests.any { it.startsWith("DELETE") || it.endsWith("/complete") })
    }

    @Test fun notAMemberStopsWatchingTheJob() {
        on("GET /videos/video-A/analyses/latest") { refuse(403, "NOT_A_MEMBER") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.watchAnalysis("A")
        await("the server's answer") { vm.analysis.value.jobLoad == JobLoad.NO_ACCESS }
        // Asking again gets the same answer, so the app does not poll, and it starts no analysis of a match it can not see.
        Thread.sleep(300)
        settle()
        assertEquals(listOf("GET /videos/video-A/analyses/latest"), requests.toList())
        assertNull(vm.analysis.value.job)
    }

    @Test fun aReportOrRallyListOfAnotherAccountIsNoAccessAndNotUnreachable() {
        // The server showed the match and then stopped: the report and the list the app read before leave the screen too.
        var visible = true
        on("GET /matches/server-A/report") { if (visible) ok(report(null)) else refuse(403, "NOT_A_MEMBER") }
        on("GET /videos/video-A/analyses/latest") { ok(job("J", "video-A", "NEEDS_REVIEW")) }
        on("GET /analyses/J/rallies") { if (visible) ok(rallies(1, rally("r1", 1, 1_000, 5_000))) else refuse(403, "NOT_A_MEMBER") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"))))
        vm.loadReport("A")
        await("the report") { vm.analysis.value.reportLoad == ReportLoad.READY }
        visible = false
        vm.loadReport("A")
        await("the report's refusal") { vm.analysis.value.reportLoad == ReportLoad.NO_ACCESS }
        assertNull(vm.analysis.value.report)

        visible = true
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.ralliesLoad == RalliesLoad.READY }
        visible = false
        vm.loadRallies("A")
        await("the list's refusal") { vm.analysis.value.ralliesLoad == RalliesLoad.NO_ACCESS }
        assertNull(vm.analysis.value.rallies)
    }

    private fun stored() = TestAccounts.space(context).store.load().matches.associateBy { it.localId }

    /**
     * A 403 marks the match on the phone, so the lists stop showing the analysis state the phone
     * remembered before. The mark stays on disk until the server shows the match to this account again.
     */
    @Test fun aNotAMemberAnswerMarksTheMatchUntilTheServerShowsItAgain() {
        var visible = false
        on("GET /videos/video-A/analyses/latest") { if (visible) ok(job("J", "video-A", "COMPLETE", open = 0)) else refuse(403, "NOT_A_MEMBER") }
        val reported = accepted("A").copy(analysis = AnalysisSummary("J", AnalysisSummary.COMPLETE, mock = true, reviewOpen = 0, reviewTotal = 2))
        val vm = viewModel(StoredState(matches = listOf(reported)))
        assertEquals(MatchStatus.REPORT_READY, vm.state.value.matches.single().status)
        vm.watchAnalysis("A")
        await("the mark") { vm.state.value.matches.single().noAccess }
        assertEquals(MatchStatus.NO_ACCESS, vm.state.value.matches.single().status)
        assertTrue("the mark is on disk", stored().getValue("A").noAccess)

        visible = true
        vm.watchAnalysis("A")
        await("the server's next answer") { !vm.state.value.matches.single().noAccess }
        assertEquals(MatchStatus.REPORT_READY, vm.state.value.matches.single().status)
        assertFalse(stored().getValue("A").noAccess)
    }

    @Test fun everyNotAMemberAnswerMarksItsMatch() {
        on("GET /matches/server-A/report") { refuse(403, "NOT_A_MEMBER") }
        on("GET /videos/video-B/analyses/latest") { ok(job("JB", "video-B", "NEEDS_REVIEW")) }
        on("GET /analyses/JB/rallies") { refuse(403, "NOT_A_MEMBER") }
        on("DELETE /matches/server-C") { refuse(403, "NOT_A_MEMBER") }
        val vm = viewModel(StoredState(matches = listOf(accepted("A"), accepted("B"), accepted("C"))))
        vm.loadReport("A")
        await("the report's refusal") { vm.state.value.matches.first { it.localId == "A" }.noAccess }
        vm.watchAnalysis("B", startIfMissing = false)
        await("the job of B") { vm.analysis.value.job != null }
        vm.loadRallies("B")
        await("the list's refusal") { vm.state.value.matches.first { it.localId == "B" }.noAccess }
        vm.removeMatch("C") { fail("the app forgot a match the server did not delete") }
        await("the removal's refusal") { vm.state.value.matches.first { it.localId == "C" }.noAccess }
        assertEquals(setOf("A", "B", "C"), stored().values.filter { it.noAccess }.map { it.localId }.toSet())
    }

    @Test fun aNotAMemberAnswerToAnUploadMarksItsMatch() {
        uploadRefused { refuse(403, "NOT_A_MEMBER") }
        assertTrue(stored().getValue("U").noAccess)
    }

    /**
     * The operator bound the match to this account after the 403. The server opens the upload, so it shows the match
     * again, and the card stops saying otherwise while the upload runs, even when a later chunk is refused.
     */
    @Test fun anUploadTheServerOpensClearsTheMark() {
        requests.clear()
        val file = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-8.mp4").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        on("GET /health") { ok(JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", 1_000_000)) }
        onMatching("PUT /matches/[0-9a-f-]{36}") { MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody("{}") }
        onMatching("POST /matches/[0-9a-f-]{36}/uploads") {
            ok(JSONObject().put("uploadId", "upload-8").put("nextOffset", 0).put("chunkSizeBytes", 8_388_608))
        }
        onMatching("PUT /uploads/upload-8/chunks.*") { refuse(507, "STORAGE_FULL", JSONObject().put("floorBytes", 10 * gib)) }
        val marked = MatchRecord("U", "Ev", "Misafir", 1L, video(file.path), noAccess = true)
        val vm = viewModel(StoredState(matches = listOf(marked)))
        assertEquals(MatchStatus.NO_ACCESS, vm.state.value.matches.single().status)
        vm.resumeUpload("U")
        await("the refusal") { vm.state.value.upload?.failure != null }
        assertEquals(UploadRefusal.StorageFull(10 * gib), vm.state.value.upload!!.refusal)
        assertFalse("the server opened the upload of this match for this account", vm.state.value.matches.single().noAccess)
        assertEquals(MatchStatus.UPLOAD_PENDING, vm.state.value.matches.single().status)
        assertFalse(stored().getValue("U").noAccess)
    }

    /** Runs the upload of a fresh match against a server that refuses to open it with [answer], and returns what the screen gets. */
    private fun uploadRefused(answer: () -> MockResponse): UploadProgress {
        requests.clear()
        val file = File(TestAccounts.space(context).recordings.apply { mkdirs() }, "kayit-9.mp4").apply { writeBytes(ByteArray(10) { it.toByte() }) }
        on("GET /health") { ok(JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", 1_000_000)) }
        onMatching("PUT /matches/[0-9a-f-]{36}") { MockResponse().setResponseCode(201).setHeader("Content-Type", "application/json").setBody("{}") }
        patterns.removeAll { it.first.pattern.startsWith("POST") }
        onMatching("POST /matches/[0-9a-f-]{36}/uploads") { answer() }
        val vm = viewModel(StoredState(matches = listOf(MatchRecord("U", "Ev", "Misafir", 1L, video(file.path)))))
        vm.resumeUpload("U")
        await("the refusal") { vm.state.value.upload?.failure != null }
        return vm.state.value.upload!!.also {
            assertEquals(UploadFailure.SERVER_REFUSED, it.failure)
            assertFalse(it.running)
        }
    }

    @Test fun aQuotaRefusalBecomesItsOwnRefusalWithTheServersNumbers() {
        val personal = uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", 6 * gib).put("limitBytes", 8 * gib)) }
        assertEquals(UploadRefusal.PersonalQuota(6 * gib, 8 * gib), personal.refusal)
        // A number below 2^31 arrives as an Int: 1 GiB used of an account's 4 GiB.
        val small = uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", gib).put("limitBytes", 4 * gib)) }
        assertEquals(UploadRefusal.PersonalQuota(gib, 4 * gib), small.refusal)
        // The server names only its limit here, not how much the other accounts hold.
        val pool = uploadRefused {
            refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "SERVER").put("pool", "PERSONAL").put("limitBytes", 40 * gib))
        }
        assertEquals(UploadRefusal.ServerQuota(40 * gib), pool.refusal)
        val disk = uploadRefused { refuse(507, "STORAGE_FULL", JSONObject().put("floorBytes", 20 * gib)) }
        assertEquals(UploadRefusal.StorageFull(20 * gib), disk.refusal)
        val stranger = uploadRefused { refuse(403, "NOT_A_MEMBER") }
        assertEquals(UploadRefusal.NoAccess, stranger.refusal)
    }

    /** The app never writes a number the server did not send: without one the screen keeps the general text (upload_error_refused). */
    @Test fun aRefusalWithoutNumbersFallsBackToTheGeneralText() {
        val answers = listOf(
            JSONObject().put("scope", "PERSONAL"),
            JSONObject().put("scope", "PERSONAL").put("usedBytes", 6 * gib),
            JSONObject().put("scope", "PERSONAL").put("usedBytes", "6 GiB").put("limitBytes", 8 * gib),
            JSONObject().put("scope", "PERSONAL").put("usedBytes", 6.5).put("limitBytes", 8 * gib),
            JSONObject().put("scope", "SERVER").put("pool", "PERSONAL"),
            JSONObject().put("scope", "SERVER").put("pool", "PERSONAL").put("limitBytes", JSONObject.NULL),
            JSONObject().put("scope", "SERVER").put("limitBytes", 40 * gib),
            JSONObject(),
        )
        answers.forEach { details ->
            assertNull(details.toString(), uploadRefused { refuse(409, "QUOTA_EXCEEDED", details) }.refusal)
        }
        assertNull(uploadRefused { refuse(507, "STORAGE_FULL", JSONObject()) }.refusal)
        assertNull(uploadRefused { refuse(507, "STORAGE_FULL", JSONObject().put("floorBytes", -1)) }.refusal)
        assertNull(uploadRefused { refuse(409, "UPLOAD_CLOSED") }.refusal)
    }

    /** A zero is no number to delete matches against: the account then has nothing the server counts. */
    @Test fun aPersonalQuotaRefusalWithZeroUsedBytesFallsBackToTheGeneralText() {
        val zero = uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", 0).put("limitBytes", 8 * gib)) }
        assertNull(zero.refusal)
        val noLimit = uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("usedBytes", 6 * gib).put("limitBytes", 0)) }
        assertNull(noLimit.refusal)
    }

    /**
     * Slice B4: every account opened without an operator code meets the one-unfinished-upload rule,
     * and the refusal has its own text (upload_one_unfinished). Its numbers name the space the account holds, not what
     * the next video would need, so the size text would mislead: the refusal carries none of them. Another reason of the
     * same scope is one this app has no text for, and a later scope (TEAM, OPEN_MATCH) has no text yet either.
     */
    @Test fun anUnfinishedUploadRefusalHasItsOwnText() {
        val unfinished = uploadRefused {
            refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("reason", "UNFINISHED_UPLOAD").put("usedBytes", gib).put("limitBytes", 4 * gib))
        }
        assertEquals(UploadRefusal.OneUnfinished, unfinished.refusal)
        // The rule needs no numbers: an answer without them names the same refusal.
        assertEquals(UploadRefusal.OneUnfinished, uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("reason", "UNFINISHED_UPLOAD")) }.refusal)
        assertNull(uploadRefused {
            refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "PERSONAL").put("reason", "SOMETHING_NEW").put("usedBytes", gib).put("limitBytes", 4 * gib))
        }.refusal)
        assertNull("the rule of another scope", uploadRefused {
            refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "OPEN_MATCH").put("reason", "UNFINISHED_UPLOAD").put("usedBytes", gib).put("limitBytes", 4 * gib))
        }.refusal)
        listOf("TEAM", "OPEN_MATCH").forEach { scope ->
            assertNull(scope, uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", scope).put("usedBytes", 6 * gib).put("limitBytes", 8 * gib)) }.refusal)
        }
        assertNull(uploadRefused { refuse(409, "QUOTA_EXCEEDED", JSONObject().put("scope", "SERVER").put("pool", "OPEN_MATCH").put("limitBytes", 60 * gib)) }.refusal)
    }

    // ----- The lists ask the server once when they open and on every resume -----

    // The stand-in has no list unless a test gives it one, as a server before 0.14: the round then asks about every match that waits.
    private val list = "GET /matches"
    private fun latest(id: String) = "GET /videos/video-$id/analyses/latest"
    private fun start(id: String) = "POST /videos/video-$id/analyses"
    private fun summary(id: String, state: String) = AnalysisSummary("j$id", state, mock = true, reviewOpen = 2, reviewTotal = 2)
    private fun stored(id: String, state: String?) = accepted(id).copy(analysis = state?.let { summary(id, it) })
    private fun AppViewModel.stateOf(id: String) = state.value.matches.single { it.localId == id }.status
    /** The route holds its answer until the latch this returns opens. */
    private fun holding(request: String, answer: () -> MockResponse) = CountDownLatch(1).also { latch -> on(request) { latch.await(8, TimeUnit.SECONDS); answer() } }

    @Test fun twoResumesAtOnceAskOnceAboutEveryMatchThatWaitsForTheServer() {
        val answer = holding(latest("A")) { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        on(latest("B")) { ok(job("jB", "video-B", "PROCESSING")) }
        on(latest("C")) { refuse(404, "ANALYSIS_NOT_FOUND") }
        on(start("C")) { ok(job("jC", "video-C", "QUEUED")) }
        val notUploaded = MatchRecord("U", "Ev", "Misafir", 1L, video("/none/u.mp4"))
        val done = listOf("COMPLETE", "FAILED", "NEEDS_REVIEW").map { stored(it, it) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"), stored("B", "QUEUED"), stored("C", null), notUploaded) + done))

        vm.refreshMatches()
        vm.refreshMatches()
        await("the first question") { requests.isNotEmpty() }
        vm.refreshMatches()
        answer.countDown()
        await("the last answer") { vm.stateOf("C") == MatchStatus.ANALYZING }
        assertEquals(MatchStatus.NEEDS_REVIEW, vm.stateOf("A"))
        assertEquals("PROCESSING", vm.state.value.matches.single { it.localId == "B" }.analysis!!.state)
        settle()
        assertEquals("a file without a job gets one, and a finished match is not asked about", listOf(list, latest("A"), latest("B"), latest("C"), start("C")), requests.toList())
        assertEquals("the phone keeps the new states", listOf("NEEDS_REVIEW", "PROCESSING", "QUEUED"), TestAccounts.space(context).store.load().matches.take(3).map { it.analysis!!.state })

        // Nothing asks by itself. The next resume does.
        on(latest("C")) { ok(job("jC", "video-C", "QUEUED")) }
        requests.clear()
        settle()
        assertTrue(requests.isEmpty())
        vm.refreshMatches()
        await("the next round") { latest("C") in requests }
        settle()
        assertEquals("A waits for the user now, and C has its job", listOf(list, latest("B"), latest("C")), requests.toList())
    }

    @Test fun aFailedLookAtTheServerChangesNothingAndSaysNothing() {
        on(latest("A")) { refuse(500, "INTERNAL") }
        on(latest("B")) { ok(JSONObject().put("unexpected", true)) }
        on(latest("C")) { refuse(404, "VIDEO_NOT_FOUND") }
        on(latest("D")) { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"), stored("B", "PROCESSING"), stored("C", null), stored("D", "QUEUED"), stored("E", "QUEUED"))))
        val before = vm.state.value
        vm.refreshMatches()
        await("the lost connection") { latest("D") in requests }
        settle()
        assertEquals("the app knows that it has read no list, and nothing else changed", before.copy(matchList = MatchList.FAILED), vm.state.value)
        assertFalse("without a connection the other matches wait for the next resume", latest("E") in requests)
        assertFalse(requests.any { it.startsWith("POST") })
    }

    @Test fun aServerWithoutAnAnalyzerSaysSoOnceForTheWholeRound() {
        listOf("A", "B").forEach { id ->
            on(latest(id)) { refuse(404, "ANALYSIS_NOT_FOUND") }
            on(start(id)) { refuse(503, "MODEL_NOT_CONFIGURED") }
        }
        val vm = viewModel(StoredState(matches = listOf(stored("A", null), stored("B", null))))
        vm.refreshMatches()
        await("the last question") { latest("B") in requests }
        settle()
        assertEquals(listOf(list, latest("A"), start("A"), latest("B")), requests.toList())
        assertEquals(listOf(MatchStatus.FILE_ACCEPTED, MatchStatus.FILE_ACCEPTED), listOf("A", "B").map { vm.stateOf(it) })
    }

    @Test fun aCancelledJobIsNotStartedAgainByTheLists() {
        on(latest("A")) { ok(job("jA", "video-A", "CANCELLED")) }
        on(latest("B")) { ok(job("jB", "video-B", "PROCESSING")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"), stored("B", "QUEUED"))))
        vm.refreshMatches()
        await("the answers") { vm.stateOf("A") == MatchStatus.ANALYSIS_FAILED && latest("B") in requests }
        settle()
        requests.clear()
        vm.refreshMatches()
        await("the next question") { requests.isNotEmpty() }
        settle()
        assertEquals("the user starts it again on the status screen, and nobody asks about it before", listOf(list, latest("B")), requests.toList())
    }

    @Test fun aLateAnswerDoesNotReplaceANewerState() {
        val answer = holding(latest("A")) { ok(job("jA", "video-A", "PROCESSING")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"))))
        vm.refreshMatches()
        await("the question") { latest("A") in requests }
        // The status screen has followed the job to its end meanwhile.
        vm.rememberAnalysis("A", summary("A", "COMPLETE"))
        answer.countDown()
        settle()
        assertEquals(MatchStatus.REPORT_READY, vm.stateOf("A"))
    }

    /** The server is on its way down or the line is bad. The next look at the lists does not wait for the last one for a whole minute. */
    @Test fun aServerThatNeverAnswersHoldsTheListsUpForAMomentOnly() {
        val answer = holding(latest("A")) { ok(job("jA", "video-A", "PROCESSING")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"), stored("B", "QUEUED"))))
        assertEquals("nobody waits for these answers", 15_000, vm.refreshTimeoutMs)
        vm.refreshTimeoutMs = 200
        try {
            vm.refreshMatches()
            await("the first question") { latest("A") in requests }
            // The JVM asks once more by itself when an answer does not come, so the count says when the first look ended.
            await("the second look") { vm.refreshMatches(); requests.count { it == latest("A") } >= 3 }
            assertFalse("without an answer the other matches wait", latest("B") in requests)
        } finally {
            answer.countDown()
        }
    }

    @Test fun aMatchRemovedDuringTheQuestionDoesNotComeBack() {
        val answer = holding(latest("A")) { ok(job("jA", "video-A", "PROCESSING")) }
        on(latest("B")) { ok(job("jB", "video-B", "PROCESSING")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"), stored("B", "QUEUED"), stored("C", "QUEUED"))))
        vm.refreshMatches()
        await("the question") { latest("A") in requests }
        vm.removeFromPhone("A")
        vm.removeFromPhone("C")
        settle()
        answer.countDown()
        await("the other match") { vm.state.value.matches.singleOrNull()?.analysis?.state == "PROCESSING" }
        settle()
        assertEquals(listOf("B"), vm.state.value.matches.map { it.localId })
        assertEquals(listOf("B"), TestAccounts.space(context).store.load().matches.map { it.localId })
        assertEquals("a match that is gone is not asked about", listOf(list, latest("A"), latest("B")), requests.toList())
    }

    @Test fun aMatchTheServerNoLongerShowsIsMarked() {
        on(latest("A")) { refuse(403, "NOT_A_MEMBER") }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"))))
        vm.refreshMatches()
        await("the mark") { vm.stateOf("A") == MatchStatus.NO_ACCESS }
    }

    /** The other account of this phone holds a match with the same id, so only the session tells the two apart. */
    @Test fun aLateAnswerOfTheAccountThatLeftReachesNoOtherAccount() {
        val answer = holding(latest("A")) { ok(job("jA", "video-A", "COMPLETE")) }
        on("POST /auth/logout") { MockResponse().setResponseCode(204) }
        on("POST /auth/login") {
            ok(
                JSONObject().put("user", JSONObject().put("id", "user-2").put("username", "ikinci").put("displayName", "İkinci").put("createdAt", "2026-11-17T10:00:00Z").put("passwordTemporary", false))
                    .put("session", JSONObject().put("token", "second-token").put("expiresAt", "2099-01-01T00:00:00Z")).put("deviceToken", "device-2"),
            )
        }
        TestAccounts.space(context, "user-2").store.save(StoredState(matches = listOf(stored("A", "QUEUED"))))
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"))))
        vm.refreshMatches()
        await("the question") { latest("A") in requests }
        vm.logout()
        await("the logout") { vm.state.value.account.user == null && !vm.state.value.account.busy }
        requests.clear()
        vm.refreshMatches()
        settle()
        assertTrue("signed out nothing goes out", requests.isEmpty())

        vm.login("ikinci", "bir iki uc dort")
        await("the second account") { vm.state.value.account.user?.id == "user-2" && !vm.state.value.account.busy }
        answer.countDown()
        settle()
        assertEquals(MatchStatus.ANALYZING, vm.stateOf("A"))
        assertEquals("QUEUED", TestAccounts.space(context).store.load().matches.single().analysis!!.state)

        // The round of the first account does not stand in the way of the second one's.
        on(latest("A")) { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        vm.refreshMatches()
        await("the second account's own answer") { vm.stateOf("A") == MatchStatus.NEEDS_REVIEW }
    }

    @Test fun theListsAndTheStatusScreenThatMissTheSameJobNameItWithOneKey() {
        val keys = CopyOnWriteArrayList<String?>()
        val bothAsked = CountDownLatch(2)
        on(latest("A")) { bothAsked.countDown(); bothAsked.await(8, TimeUnit.SECONDS); refuse(404, "ANALYSIS_NOT_FOUND") }
        on(start("A")) { request -> keys += request.getHeader("Idempotency-Key"); ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", null))))
        vm.refreshMatches()
        vm.watchAnalysis("A")
        await("both starts") { keys.size == 2 }
        assertEquals("the server keeps a key per video and answers both with one job", 1, keys.toSet().size)
    }

    // ----- The list of the account's matches (server 0.14, ADR-0126) -----

    private fun videoJson(id: String) = JSONObject().put("id", "video-$id").put("videoId", "video-$id").put("status", "READY").put("sizeBytes", 5_000)
        .put("quality", JSONObject().put("rejectCode", JSONObject.NULL).put("warnings", JSONArray()).put("media", JSONObject.NULL))

    /** Match server-[id] as the server's list names it: with its video when [state] or [sent] says so. */
    private fun entry(id: String, state: String? = null, sent: Boolean = state != null, uploadId: String? = null, confirmed: Boolean = false) = JSONObject()
        .put("id", "server-$id").put("homeTeamName", "Ev $id").put("awayTeamName", "Misafir $id").put("name", JSONObject.NULL).put("playedOn", JSONObject.NULL)
        .put("venue", JSONObject.NULL).put("kind", "TRAINING").put("rules", rulesJson(MatchRules.FIVB)).put("status", "PERSONAL").put("createdAt", "2026-12-29T10:00:00Z")
        .put("upload", if (uploadId == null) JSONObject.NULL else JSONObject().put("uploadId", uploadId).put("nextOffset", 4).put("sizeBytes", 10).put("status", "UPLOADING").put("videoId", JSONObject.NULL))
        .put("video", if (sent) videoJson(id) else JSONObject.NULL)
        .put("analysis", if (state == null) JSONObject.NULL else job("j$id", "video-$id", state).put("listConfirmed", confirmed))

    private fun matches(vararg entries: JSONObject) = ok(JSONObject().put("matches", JSONArray(entries.toList())))
    private fun find(id: String) = "GET /matches/server-$id"
    private fun AppViewModel.round() {
        refreshMatches()
        await("the end of the round") { state.value.matchList != MatchList.UNREAD }
        settle()
    }
    private val AppViewModel.ids get() = state.value.matches.map { it.localId }

    @Test fun aNewPhoneFillsItsListWithTheMatchesOfTheAccount() {
        on(list) { matches(entry("A", "COMPLETE", confirmed = true), entry("B", "PROCESSING"), entry("C", sent = true), entry("D", uploadId = "u-D"), entry("E")) }
        on(latest("C")) { refuse(404, "ANALYSIS_NOT_FOUND") }
        on(start("C")) { ok(job("jC", "video-C", "QUEUED")) }
        val vm = viewModel(StoredState())
        assertEquals("before the answer the app claims nothing", MatchList.UNREAD, vm.state.value.matchList)
        vm.round()
        await("the first job of C") { vm.stateOf("server-C") == MatchStatus.ANALYZING }
        assertEquals(
            listOf(MatchStatus.REPORT_READY, MatchStatus.ANALYZING, MatchStatus.ANALYZING, MatchStatus.UPLOAD_UNFINISHED, MatchStatus.NO_SERVER_VIDEO),
            listOf("A", "B", "C", "D", "E").map { vm.stateOf("server-$it") },
        )
        assertEquals("the list has the state of every job, and only the file without one is asked about", listOf(list, latest("C"), start("C")), requests.toList())
        assertEquals("the matches are there without a connection too", vm.state.value.matches, TestAccounts.space(context).store.load().matches)
    }

    @Test fun anAccountWithoutAMatchIsKnownToHaveNoneOnlyAfterTheAnswer() {
        val answer = CountDownLatch(1)
        on(list) { answer.await(8, TimeUnit.SECONDS); matches() }
        val vm = viewModel(StoredState())
        vm.refreshMatches()
        await("the question") { list in requests }
        assertEquals(MatchList.UNREAD, vm.state.value.matchList)
        answer.countDown()
        await("the answer") { vm.state.value.matchList == MatchList.READ }
        on(list) { refuse(500, "INTERNAL") }
        vm.round()
        assertEquals("the lists show the last state the server gave", MatchList.READ, vm.state.value.matchList)
    }

    @Test fun withoutAConnectionTheRoundEndsAtOnceAndTheNextOneTriesAgain() {
        on(list) { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "QUEUED"))))
        vm.round()
        assertEquals(MatchList.FAILED, vm.state.value.matchList)
        assertEquals("nobody asks about a match", setOf(list), requests.toSet())
        assertEquals("and nothing is lost", listOf("A"), vm.ids)

        val answer = CountDownLatch(1)
        on(list) { answer.await(8, TimeUnit.SECONDS); matches(entry("A", "NEEDS_REVIEW")) }
        vm.refreshMatches()
        await("the second question") { vm.state.value.matchList == MatchList.UNREAD }
        answer.countDown()
        await("its answer") { vm.stateOf("A") == MatchStatus.NEEDS_REVIEW }
        assertEquals(MatchList.READ, vm.state.value.matchList)
    }

    @Test fun aServerWithoutAListKeepsTheRoundOfToday() {
        on(list) { refuse(405, "METHOD_NOT_ALLOWED") }
        on(latest("A")) { ok(job("jA", "video-A", "COMPLETE")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "PROCESSING"))))
        vm.round()
        assertEquals(MatchList.FAILED, vm.state.value.matchList)
        assertEquals(MatchStatus.REPORT_READY, vm.stateOf("A"))
        assertEquals(listOf(list, latest("A")), requests.toList())
    }

    @Test fun aMatchRemovedDuringTheListQuestionDoesNotComeBack() {
        val answer = holding(list) { matches(entry("A", "COMPLETE"), entry("B", "COMPLETE")) }
        on("DELETE /matches/server-A") { MockResponse().setResponseCode(204) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "COMPLETE"))))
        vm.refreshMatches()
        await("the question") { list in requests }
        vm.removeMatch("A") {}
        await("the removal") { vm.ids.isEmpty() }
        answer.countDown()
        await("the answer") { vm.state.value.matchList == MatchList.READ }
        assertEquals(listOf("server-B"), vm.ids)
    }

    /** The app asks about it by name, because the list says only that it is not there. */
    @Test fun aMatchTheListLacksIsMarkedByWhatTheServerSaysAboutItAlone() {
        on(list) { matches() }
        on(find("A")) { refuse(403, "NOT_A_MEMBER") }
        on(find("B")) { refuse(404, "MATCH_NOT_FOUND") }
        on(find("C")) { refuse(500, "INTERNAL") }
        on(find("D")) { MockResponse().setResponseCode(404).setBody("<html>no such page</html>") }
        val vm = viewModel(StoredState(matches = listOf("A", "B", "C", "D").map { stored(it, "COMPLETE") }))
        vm.round()
        await("the last question") { find("D") in requests }
        settle()
        assertEquals(
            listOf(MatchStatus.NO_ACCESS, MatchStatus.GONE, MatchStatus.REPORT_READY, MatchStatus.REPORT_READY),
            listOf("A", "B", "C", "D").map { vm.stateOf(it) },
        )
        assertEquals("the marks are kept", listOf(true, true), TestAccounts.space(context).store.load().matches.take(2).map { it.noAccess || it.gone })

        // The next round does not ask again about a match that is gone, and a list that names it clears the mark.
        requests.clear()
        on(list) { matches(entry("A", "COMPLETE")) }
        vm.round()
        await("the last question") { find("D") in requests }
        settle()
        assertEquals(listOf(list, find("C"), find("D")), requests.toList())
        assertEquals(MatchStatus.REPORT_READY, vm.stateOf("A"))
    }

    /** The match's own screen read its job after the question left, so it knows more than the answer that comes late. */
    @Test fun aLateAnswerAboutOneMatchDoesNotMarkARecordThatChangedMeanwhile() {
        on(list) { matches() }
        val answer = holding(find("A")) { refuse(404, "MATCH_NOT_FOUND") }
        on(latest("A")) { ok(job("jA", "video-A", "NEEDS_REVIEW")) }
        val vm = viewModel(StoredState(matches = listOf(stored("A", "COMPLETE"))))
        vm.refreshMatches()
        await("the question") { find("A") in requests }
        vm.watchAnalysis("A")
        await("the job") { vm.stateOf("A") == MatchStatus.NEEDS_REVIEW }
        answer.countDown()
        settle()
        assertEquals(MatchStatus.NEEDS_REVIEW, vm.stateOf("A"))
        assertFalse(vm.state.value.matches.single().gone)
    }

    @Test fun aCopyLeavesTheListWithItsMatchButNotWhileItsScreenIsOpen() {
        on(list) { matches(entry("A", "COMPLETE"), entry("B", "COMPLETE")) }
        val vm = viewModel(StoredState())
        vm.round()
        assertEquals(listOf("server-A", "server-B"), vm.ids)

        // Another phone deletes both. The person reads the report of the first one here.
        on(list) { matches() }
        on(find("A")) { refuse(404, "MATCH_NOT_FOUND") }
        vm.openMatch = "server-A"
        vm.round()
        await("the mark") { vm.state.value.matches.singleOrNull()?.gone == true }
        assertEquals("the open screen says what happened", listOf("server-A"), vm.ids)
        vm.openMatch = null
        vm.round()
        assertEquals("back on the lists the match is gone", emptyList<String>(), vm.ids)
    }

    /** The first phone marks the match while the second one confirms its list. */
    @Test fun aListConfirmedElsewhereFinishesTheMarkingInTheListAndInTheSingleAnswer() {
        val marked = stored("A", "PROCESSING").copy(marking = Marking(atMs = 5_000))
        on(list) { matches(entry("A", "COMPLETE", confirmed = true)) }
        val vm = viewModel(StoredState(matches = listOf(marked)))
        vm.round()
        assertTrue(vm.state.value.matches.single().marking!!.finished)

        on(list) { refuse(405, "METHOD_NOT_ALLOWED") }
        on(latest("A")) { ok(job("jA", "video-A", "COMPLETE").put("listConfirmed", true)) }
        val older = viewModel(StoredState(matches = listOf(marked)))
        older.round()
        assertTrue(older.state.value.matches.single().marking!!.finished)
    }
}
