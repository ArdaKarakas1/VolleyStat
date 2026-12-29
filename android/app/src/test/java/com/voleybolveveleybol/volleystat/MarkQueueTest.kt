package com.voleybolveveleybol.volleystat

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.marksOpen
import com.voleybolveveleybol.volleystat.model.status
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val HOME = ReviewCard.HOME
private const val AWAY = ReviewCard.AWAY

/** How the marks of the marking screen reach the server: in their order, once each, and through every way a connection can fail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MarkQueueTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val server = MarkServer()

    @After fun stop() = server.close()

    private fun match(id: String = "A") = MatchRecord(
        id, "Ev", "Misafir", 1L, LocalVideo("/none/$id.mp4", VideoSource.CAMERA, "$id.mp4", 10, "video/mp4", null, null, null, null),
        session = UploadSession("sha", "server-1", "upload-1", 10),
        check = VideoCheck("video-1", VideoCheck.READY, null, null, null, null, 600_000, null, emptyList()),
    )

    /** The app on a phone that holds [stored], or, without it, on the phone as the last app left it. */
    private fun app(stored: StoredState? = StoredState(matches = listOf(match()))): AppViewModel {
        if (stored != null) TestAccounts.seed(context, stored)
        return AppViewModel(context).also { it.baseUrlOverride = server.url }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun await(what: String, seconds: Long = 10, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1_000
        while (!condition()) {
            check(System.currentTimeMillis() < end) { "timed out waiting for: $what; the server saw ${server.requests}" }
            idle()
            Thread.sleep(5)
        }
    }

    private fun settle() = repeat(30) {
        idle()
        Thread.sleep(10)
    }

    /** The phone waits [seconds] without anything happening on it. */
    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    private val AppViewModel.marking get() = state.value.matches.single().marking!!

    /** The marking screen as the app opens it. */
    private fun AppViewModel.open(): AppViewModel = apply {
        watchAnalysis("A", startIfMissing = false)
        await("the job") { analysis.value.job != null }
        openMarking("A")
        marksMayGo("A", marking = true)
        loadRallies("A")
        await("the list") { analysis.value.rallies != null }
        server.requests.clear()
    }

    /** Two taps: a rally from [start] to [end]. */
    private fun AppViewModel.rally(start: Long, end: Long, winner: String?) {
        checkNotNull(mark("A") { it.serve(start) }) { "no serve at $start" }
        checkNotNull(mark("A") { it.finish(end, winner) }) { "no end at $end" }
        sendMarks("A")
    }

    /** The person leaves the marking screen for the rally list. */
    private fun AppViewModel.leave() {
        marksMayGo("A")
        mark("A") { it.released() }
        marksRest("A", marking = true)
        sendMarks("A")
    }

    private val rallies get() = server.listed.map { Triple(it.start, it.end, it.winner) }

    @Test fun aRallyGoesInFourRequestsAndTheLastOneWaitsForThePerson() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        settle()
        assertEquals("the person can still take it back", emptyList<String>(), server.requests.toList())
        assertEquals(1, vm.marking.marks.size)

        vm.rally(40_000, 55_000, AWAY)
        await("the first rally") { vm.marking.marks.size == 1 }
        settle()
        assertEquals(
            listOf("POST /analyses/j1/rallies", "GET /analyses/j1/rallies", "GET /analyses/j1/review-cards", "POST /review-cards/card-r1/decisions"),
            server.requests.toList(),
        )
        assertEquals(listOf(Triple(10_000L, 22_000L, HOME)), rallies)
        assertEquals("the failed analysis now has a list", MatchStatus.REPORT_READY, vm.state.value.matches.single().status)
        assertTrue(vm.state.value.matches.single().analysis!!.byHand)

        vm.leave()
        await("the last rally") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(Triple(10_000L, 22_000L, HOME), Triple(40_000L, 55_000L, AWAY)), rallies)
        assertEquals("a decision's answer names the version, so no read is needed between two marks", listOf(0, 2), server.versions.toList())
        assertEquals(listOf(Span(10_000, 22_000), Span(40_000, 55_000)), vm.marking.listed)
        assertTrue("${server.unnamed}", server.unnamed.isEmpty())
        await("the list of now") { vm.analysis.value.run { !sendingMarks && !correcting && currentRallies?.rallies?.lastOrNull()?.scoreAfter != null } }
    }

    @Test fun aRallyWithoutAWinnerNeedsTwoRequests() {
        val vm = app().open()
        vm.rally(10_000, 22_000, null)
        vm.rally(40_000, 55_000, AWAY)
        await("the first rally") { vm.marking.marks.size == 1 }
        settle()
        assertEquals(listOf("POST /analyses/j1/rallies", "GET /analyses/j1/rallies"), server.requests.toList())
        assertEquals("the review asks for it", MatchStatus.NEEDS_REVIEW, vm.state.value.matches.single().status)
    }

    @Test fun aLostAnswerMakesNoSecondRallyAndNoSecondDecision() {
        listOf("POST /analyses/j1/rallies", "POST /review-cards/card-r1/decisions", "GET /analyses/j1/rallies", "GET /analyses/j1/review-cards").forEach { lost ->
            MarkServer().use { fresh ->
                TestAccounts.seed(context, StoredState(matches = listOf(match())))
                val vm = AppViewModel(context).also { it.baseUrlOverride = fresh.url }
                vm.watchAnalysis("A", startIfMissing = false)
                await("the job") { vm.analysis.value.job != null }
                vm.openMarking("A")
                vm.marksMayGo("A")
                var losses = 1
                fresh.loseAnswer = { it == lost && losses-- > 0 }
                vm.rally(10_000, 22_000, HOME)
                vm.mark("A") { it.released() }
                vm.sendMarks("A")
                // A GET whose connection breaks goes out a second time by itself, so the queue may never hear of it.
                await("the rally after a lost answer to $lost") { pass(1); vm.marking.marks.isEmpty() }
                assertEquals(lost, listOf(Triple(10_000L, 22_000L, HOME)), fresh.listed.map { Triple(it.start, it.end, it.winner) })
                assertEquals("$lost: ${fresh.requests}", 1, fresh.requests.count { it.endsWith("/decisions") })
                await("the job of now") { vm.analysis.value.job!!.rallyListVersion == fresh.version }
            }
        }
    }

    @Test fun withoutAConnectionTheMarksWaitAndThenGoInTheirOrder() {
        val vm = app().open()
        server.offline = { true }
        repeat(100) { vm.rally(5_000L * it, 5_000L * it + 3_000, if (it % 3 == 0) AWAY else HOME) }
        await("the first try") { vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        assertEquals("all but the last wait", 99, vm.marking.waiting)
        assertEquals("one request has left the phone, for the first of them", 1, vm.marking.marks.count { it.asked })
        repeat(6) { pass(600); settle() }
        assertEquals(99, vm.marking.waiting)
        assertFalse("nothing stands in the way of a correction while the marks wait", vm.analysis.value.correcting)

        server.offline = { false }
        vm.leave()
        await("all of them", seconds = 90) { pass(1); vm.marking.marks.isEmpty() }
        assertEquals(List(100) { Triple(5_000L * it, 5_000L * it + 3_000, if (it % 3 == 0) AWAY else HOME) }, rallies)
        assertNull(vm.analysis.value.markTrouble)
    }

    @Test fun theAppTriesAgainByItselfAfterTenThenThirtySeconds() {
        val vm = app().open()
        var tries = 0
        server.offline = { key -> (key == "POST /analyses/j1/rallies").also { if (it) tries++ } }
        vm.rally(10_000, 22_000, HOME)
        vm.rally(40_000, 55_000, AWAY)
        await("the first try") { vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        assertEquals(1, tries)
        pass(9); settle()
        assertEquals("not yet", 1, tries)
        pass(2)
        await("the second try") { tries == 2 && !vm.analysis.value.sendingMarks }
        pass(28); settle()
        assertEquals(2, tries)
        // A new mark is a reason to try at once.
        server.offline = { false }
        vm.rally(60_000, 70_000, HOME)
        await("both") { vm.marking.marks.size == 1 }
        assertEquals(listOf(HOME, AWAY), server.listed.map { it.winner })
    }

    @Test fun aListThatMovedOnElsewhereTakesTheMarkWithItsNewVersion() {
        val vm = app().open()
        server.put(100_000, 110_000, byUser = true, winner = HOME)
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the rally") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(0, 1), server.versions.toList())
        assertEquals(listOf(Triple(10_000L, 22_000L, AWAY), Triple(100_000L, 110_000L, HOME)), rallies)
        assertTrue("the list of now stands on the phone", Span(100_000, 110_000) in vm.marking.listed)
    }

    @Test fun aMarkInTheWayOfAListedRallyIsRefusedAndHoldsNoOtherUp() {
        val vm = app().open()
        server.put(20_000, 30_000)
        vm.rally(10_000, 22_000, AWAY)
        vm.rally(40_000, 55_000, HOME)
        vm.leave()
        await("the other rally") { vm.marking.waiting == 0 }
        val refused = vm.marking.refused.single()
        assertEquals("RALLY_OVERLAP", refused.refused)
        assertEquals(1, vm.marking.blockerOf(refused))
        assertEquals(listOf(Triple(20_000L, 30_000L, null), Triple(40_000L, 55_000L, HOME)), rallies)
        // It belongs to the marking screen, and no other screen reports a correction that nobody made there.
        assertNull(vm.analysis.value.correctionProblem)
        settle()
        assertEquals("it is not sent again", 2, server.requests.count { it == "POST /analyses/j1/rallies" } - 1)
        vm.mark("A") { it.deleteRefused(refused) }
        assertTrue(vm.marking.marks.isEmpty())
    }

    @Test fun aWinnerPickedInTheReviewMovesTheListOnForTheNextMark() {
        server.put(100_000, 110_000)
        val vm = app().open()
        vm.loadReview()
        await("the question") { vm.analysis.value.card != null }
        vm.answerReview(HOME)
        await("the answer") { !vm.analysis.value.saving && vm.analysis.value.job!!.rallyListVersion == 2 }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the rally") { vm.marking.marks.isEmpty() }
        assertEquals("the job names the version, and no request goes out with the one before it", listOf(2), server.versions.toList())
    }

    /** A decision can still be on its way when the cards are read again. With the same key the server takes it once. */
    @Test fun theNextTryOfADecisionCarriesItsKey() {
        val vm = app().open()
        var busy = 2
        server.refuse = { if (it.endsWith("/decisions") && busy-- > 0) Triple(503, "SERVER_BUSY", JSONObject()) else null }
        vm.rally(10_000, 22_000, HOME)
        vm.leave()
        await("the winner", seconds = 20) { pass(1); vm.marking.marks.isEmpty() }
        assertEquals(3, server.keys.size)
        assertEquals("one decision, one key", 1, server.keys.toSet().size)
        assertEquals(listOf(Triple(10_000L, 22_000L, HOME)), rallies)
    }

    /** The winner moved the list on, so the one on the phone is old. The screen that opens after marking shows the new one. */
    @Test fun theScreenAfterMarkingReadsTheListOfNow() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        vm.mark("A") { it.released() }
        vm.sendMarks("A")
        await("the rally") { vm.marking.marks.isEmpty() && !vm.analysis.value.sendingMarks }
        settle()
        assertNull("while the person marks, nothing is read for the screens below", vm.analysis.value.currentRallies)
        // The rally list comes into view before the marking screen is gone.
        vm.marksMayGo("A")
        vm.marksRest("A", marking = true)
        await("the list of now") { vm.analysis.value.currentRallies != null }
        assertEquals(1 to 0, vm.analysis.value.currentRallies!!.rallies.single().scoreAfter!!.run { home to away })
    }

    @Test fun aNewAnalysisOfTheVideoTakesTheMarks() {
        val vm = app().open()
        server.jobId = "j2"
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the rally on the new job") { vm.marking.marks.isEmpty() }
        assertEquals("j2", vm.analysis.value.job!!.id)
        assertEquals(listOf(Triple(10_000L, 22_000L, AWAY)), rallies)
    }

    @Test fun aServerThatTakesNoRallyNowGetsNoSecondRequestUntilTheJobChanges() {
        val vm = app().open()
        server.state = "PROCESSING"
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN && !vm.analysis.value.sendingMarks }
        repeat(5) { pass(120); settle() }
        assertEquals(1, server.versions.size)
        // No screen follows the job here. The queue looks for itself while the analysis runs.
        server.state = "FAILED"
        await("the rally") { pass(1); vm.marking.marks.isEmpty() }
        assertNull(vm.analysis.value.markTrouble)
        assertEquals(1, rallies.size)
    }

    /** A screen opens while an analysis runs and nothing else follows the job. The queue reads it once a turn, and no second time for itself. */
    @Test fun aRunningAnalysisIsReadOnceATurn() {
        val vm = app().open()
        server.state = "PROCESSING"
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN && !vm.analysis.value.sendingMarks }
        vm.marksRest("A")
        repeat(2) { pass(10); settle() }
        server.requests.clear()
        vm.marksMayGo("A")
        settle()
        repeat(3) { pass(10); settle() }
        // Once when the screen opens and once in each ten seconds after it. A slow answer can only make it fewer.
        assertEquals(setOf("GET /videos/video-1/analyses/latest"), server.requests.toSet())
        assertTrue("${server.requests.size} reads in half a minute", server.requests.size <= 4)
    }

    @Test fun aProcessThatDiesBetweenTheRequestAndItsAnswerMakesNoSecondRally() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        val reached = CountDownLatch(1)
        val died = CountDownLatch(1)
        // The server has the rally, and the phone dies before it hears of it.
        server.loseAnswer = { it == "POST /analyses/j1/rallies" }
        server.before = { if (it == "GET /analyses/j1/rallies") { reached.countDown(); died.await(10, TimeUnit.SECONDS) } }
        vm.mark("A") { it.released() }
        vm.sendMarks("A")
        await("the lost answer") { reached.count == 0L }
        assertTrue("the phone wrote it down before the request left", vm.marking.marks.single().asked)
        val stored = TestAccounts.space(context).store.load()
        server.before = {}
        server.loseAnswer = { false }

        // The next start finds the file as the dead process left it, and the first screen of the match sends the mark.
        val next = app(stored)
        next.marksMayGo("A")
        await("the rally") { next.marking.marks.isEmpty() }
        died.countDown()
        assertEquals(listOf(Triple(10_000L, 22_000L, HOME)), rallies)
    }

    @Test fun aMarkHeldForThePersonGoesAfterTheAppWasClosed() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        vm.mark("A") { it.serve(30_000) }
        settle()
        val next = app(TestAccounts.space(context).store.load())
        assertEquals("the serve is still open", 30_000L, next.marking.openServeMs)
        next.marksMayGo("A")
        await("the rally") { next.marking.marks.isEmpty() }
        assertEquals(30_000L, next.marking.openServeMs)
        assertEquals(1, rallies.size)
    }

    @Test fun theQueueRestsWhileNoScreenOfTheMatchIsOpenThatItMayRunOn() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        vm.rally(40_000, 55_000, AWAY)
        await("the first rally") { vm.marking.marks.size == 1 }
        // The range editor opens over the rally list: the list it shows is the one it corrects.
        vm.marksRest("A", marking = true)
        vm.mark("A") { it.released() }
        vm.sendMarks("A")
        settle()
        assertEquals(1, rallies.size)
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.currentRallies != null }
        vm.moveRally("r1", 9_000, 22_000, "editor")
        await("the correction") { vm.analysis.value.correctedOn == "editor" }
        assertEquals("it was not refused for a mark", listOf(Triple(9_000L, 22_000L, HOME)), rallies)
        vm.marksMayGo("A")
        await("the second rally") { vm.marking.marks.isEmpty() }
        assertEquals(2, rallies.size)
    }

    @Test fun aCorrectionThatIsOnItsWayComesBeforeTheMarks() {
        val vm = app().open()
        server.put(100_000, 110_000, winner = HOME)
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.rallies!!.rallies.isNotEmpty() }
        val hold = CountDownLatch(1)
        server.before = { if (it.endsWith("/move")) hold.await(10, TimeUnit.SECONDS) }
        vm.moveRally("r1", 99_000, 110_000, "editor")
        assertTrue(vm.analysis.value.ownCorrection)
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        settle()
        assertEquals(1, vm.marking.waiting)
        hold.countDown()
        await("both") { vm.marking.marks.isEmpty() }
        assertEquals("editor", vm.analysis.value.correctedOn)
        assertEquals(listOf(Triple(10_000L, 22_000L, AWAY), Triple(99_000L, 110_000L, HOME)), rallies)
    }

    @Test fun aCardThatChangedMeanwhileIsReadAgain() {
        val vm = app().open()
        var stale = 1
        server.refuse = { if (it.endsWith("/decisions") && stale-- > 0) Triple(409, "REVIEW_STALE_VERSION", JSONObject()) else null }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the winner") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(Triple(10_000L, 22_000L, AWAY)), rallies)

        // Somebody answered it on another phone first: their answer stands.
        server.before = { if (it == "GET /analyses/j1/review-cards") server.listed.firstOrNull { rally -> rally.start == 40_000L && rally.winner == null }?.winner = HOME }
        vm.rally(40_000, 55_000, AWAY)
        vm.mark("A") { it.released() }
        vm.sendMarks("A")
        await("the second mark") { vm.marking.marks.isEmpty() }
        assertEquals(HOME, server.listed.last().winner)
    }

    @Test fun aRefusedWinnerIsAskedInTheReview() {
        val vm = app().open()
        server.refuse = { if (it.endsWith("/decisions")) Triple(422, "VALIDATION_ERROR", JSONObject()) else null }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the interval") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(Triple(10_000L, 22_000L, null)), rallies)
        assertEquals(AnalysisSummary.NEEDS_REVIEW, vm.state.value.matches.single().analysis!!.state)
    }

    @Test fun aMatchTheServerNoLongerShowsKeepsItsMarks() {
        val vm = app().open()
        server.refuse = { if (it.startsWith("POST")) Triple(403, "NOT_A_MEMBER", JSONObject()) else null }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the refusal") { vm.state.value.matches.single().noAccess }
        settle()
        assertEquals(1, server.versions.size + server.requests.count { it.startsWith("POST") })
        assertEquals(1, vm.marking.waiting)
        assertFalse(vm.analysis.value.correcting || vm.analysis.value.sendingMarks)
    }

    /** Whichever request of a mark hears it first: the lists show the refusal, and nothing about the mark is lost. */
    @Test fun everyRequestOfTheMarksTellsThatTheServerNoLongerShowsTheMatch() {
        listOf("GET /analyses/j1/rallies", "GET /analyses/j1/review-cards", "POST /review-cards/card-r1/decisions").forEach { hidden ->
            MarkServer().use { fresh ->
                TestAccounts.seed(context, StoredState(matches = listOf(match())))
                val vm = AppViewModel(context).also { it.baseUrlOverride = fresh.url }
                vm.watchAnalysis("A", startIfMissing = false)
                await("the job") { vm.analysis.value.job != null }
                vm.openMarking("A")
                // The read of the list speaks only for a mark whose own answer was lost.
                val asked = hidden == "GET /analyses/j1/rallies"
                fresh.offline = { asked && it.startsWith("POST") }
                fresh.refuse = { if (it == hidden) Triple(403, "NOT_A_MEMBER", JSONObject()) else null }
                vm.marksMayGo("A")
                vm.rally(10_000, 22_000, HOME)
                vm.mark("A") { it.released() }
                vm.sendMarks("A")
                await("the refusal of $hidden") { pass(1); vm.state.value.matches.single().noAccess }
                val requests = fresh.requests.size
                repeat(3) { pass(120); settle() }
                assertEquals("$hidden: ${fresh.requests}", requests, fresh.requests.size)
                assertEquals(hidden, HOME, vm.marking.marks.single().winner)
                assertNull(hidden, vm.marking.marks.single().refused)
                assertFalse(vm.analysis.value.correcting || vm.analysis.value.sendingMarks)
            }
        }
    }

    /** A phone on which one rally waits. The match screen that is open lets the marks go. */
    private fun waiting(server: MarkServer): AppViewModel {
        TestAccounts.seed(context, StoredState(matches = listOf(match().copy(marking = Marking(jobId = "j1", durationMs = 600_000, marks = listOf(RallyMark(10_000, 22_000, HOME)))))))
        return AppViewModel(context).also { it.baseUrlOverride = server.url }
    }

    private fun quiet(server: MarkServer, what: String) {
        settle()
        val requests = server.requests.size
        repeat(3) { pass(120); settle() }
        assertEquals("$what: ${server.requests}", requests, server.requests.size)
    }

    /** Whatever the person looks at once the account has its access back, the marks go and no line speaks of a refusal any more. */
    @Test fun theMarksGoByThemselvesOnceTheServerShowsTheMatchAgain() {
        val ways = mapOf<String, (AppViewModel) -> Unit>(
            "the report" to { it.loadReport("A") },
            "the status" to { it.watchAnalysis("A", startIfMissing = false) },
            "any screen of the match, or the app itself" to { it.sendMarks("A") },
        )
        ways.forEach { (name, way) ->
            MarkServer().use { fresh ->
                fresh.put(40_000, 50_000, byUser = true, winner = AWAY)
                val vm = waiting(fresh)
                vm.watchAnalysis("A", startIfMissing = false)
                await("the job") { vm.analysis.value.job != null }
                fresh.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
                vm.marksMayGo("A")
                await("the refusal, $name") { vm.state.value.matches.single().noAccess }
                quiet(fresh, name)
                vm.analysis.value.run {
                    assertEquals("$name: every screen reads the refusal from the same place", JobLoad.NO_ACCESS, jobLoad)
                    assertNull("$name: the server takes rallies, only not from this account", markTrouble)
                    assertFalse(sendingMarks || correcting)
                }
                assertEquals(1, vm.marking.waiting)

                fresh.refuse = { null }
                way(vm)
                await("the rally, $name") { vm.marking.marks.isEmpty() }
                await("the job, $name") { vm.analysis.value.job?.rallyListVersion == fresh.version }
                assertFalse(name, vm.state.value.matches.single().noAccess)
                assertNull(name, vm.analysis.value.markTrouble)
                assertNull(name, vm.analysis.value.marksBarred)
            }
        }
    }

    /** What a queue finds in memory can have ended since. It asks once, and once more when a screen opens or the person comes back. */
    @Test fun aQueueThatIsStoppedAsksOnceWithEveryScreenThatOpens() {
        val gone = MarkServer()
        val states = mapOf<String, Triple<(MarkServer) -> Unit, (MarkServer) -> Unit, (AnalysisUi) -> Boolean>>(
            "no access" to Triple({ it.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) } }, { it.refuse = { null } }, { it.jobLoad == JobLoad.NO_ACCESS }),
            "no video" to Triple({ it.refuse = gone::gone }, { it.refuse = { null } }, { it.marksBarred == MarkTrouble.VIDEO_GONE }),
            "a cancelled analysis" to Triple({ it.state = "CANCELLED" }, { it.state = "FAILED" }, { it.marksBarred == MarkTrouble.NOT_TAKEN }),
        )
        states.forEach { (name, state) ->
            val (stop, go, known) = state
            MarkServer().use { fresh ->
                stop(fresh)
                val vm = waiting(fresh)
                vm.watchAnalysis("A", startIfMissing = false)
                await("the word of the server, $name") { known(vm.analysis.value) }
                settle()
                fresh.requests.clear()
                vm.marksMayGo("A")
                quiet(fresh, name)
                assertEquals("$name: the queue that starts asks for itself", listOf("GET /videos/video-1/analyses/latest"), fresh.requests.toList())
                assertTrue(name, known(vm.analysis.value))
                assertFalse(name, vm.analysis.value.sendingMarks)

                // Another screen of the match opens, and the first one closes behind it.
                vm.marksMayGo("A")
                vm.marksRest("A")
                quiet(fresh, name)
                assertEquals("$name: ${fresh.requests}", 2, fresh.requests.size)

                go(fresh)
                vm.sendMarks("A")
                await("the rally, $name") { vm.marking.marks.isEmpty() }
                assertNull(name, vm.analysis.value.markTrouble)
                assertNull(name, vm.analysis.value.marksBarred)
            }
        }
        gone.close()
    }

    /** Another screen reads a new analysis of the video. The queue hears of it there and asks nothing of its own. */
    @Test fun aNewAnalysisThatAnotherScreenReadsLetsTheMarksGo() {
        server.state = "CANCELLED"
        val vm = waiting(server)
        vm.watchAnalysis("A", startIfMissing = false)
        vm.marksMayGo("A")
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN }
        quiet(server, "a cancelled analysis")
        server.jobId = "j2"
        server.state = "FAILED"
        server.requests.clear()
        vm.watchAnalysis("A", startIfMissing = false)
        await("the rally") { vm.marking.marks.isEmpty() }
        assertEquals("the read of the screen", 1, server.requests.takeWhile { it != "POST /analyses/j2/rallies" }.size)
    }

    /** The file of the video comes back. The analysis is the same one in the same state, and only its word about new rallies has changed. */
    @Test fun aServerThatTakesRalliesAgainGetsTheMarksWithTheNextLookAtTheAnalysis() {
        server.fileThere = false
        val vm = waiting(server)
        vm.watchAnalysis("A", startIfMissing = false)
        vm.marksMayGo("A")
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN }
        quiet(server, "a video without its file")
        server.fileThere = true
        vm.watchAnalysis("A", startIfMissing = false)
        await("the rally") { vm.marking.marks.isEmpty() }
        assertNull(vm.analysis.value.markTrouble)
    }

    /** A screen that opens reads the match for itself, and the queue asks once. The read of the one is no reason to ask for the other. */
    @Test fun theStatusOfAHiddenMatchReadsItOnceForItselfAndOnceForTheMarks() {
        val vm = waiting(server)
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the refusal") { vm.analysis.value.jobLoad == JobLoad.NO_ACCESS }
        vm.marksMayGo("A")
        quiet(server, "the first screen")
        server.requests.clear()
        vm.watchAnalysis("A", startIfMissing = false)
        vm.marksMayGo("A")
        quiet(server, "the status")
        assertEquals(List(2) { "GET /videos/video-1/analyses/latest" }, server.requests.toList())
    }

    /** The report asks for itself and the queue for the job. Whichever refusal comes first, the return to the app asks the server again. */
    @Test fun theReturnToAReportWithoutAccessAsksAgainWhicheverRefusalCameFirst() {
        val report = "GET /matches/server-1/report"
        val job = "GET /videos/video-1/analyses/latest"
        listOf(report to job, job to report).forEach { (first, last) ->
            MarkServer().use { fresh ->
                val hold = CountDownLatch(1)
                fresh.before = { if (it == last) hold.await(10, TimeUnit.SECONDS) }
                fresh.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
                val vm = waiting(fresh)
                vm.loadReport("A")
                vm.marksMayGo("A")
                await("the refusal of $first") { vm.state.value.matches.single().noAccess }
                hold.countDown()
                await("both refusals") { vm.analysis.value.run { jobLoad == JobLoad.NO_ACCESS && reportLoad == ReportLoad.NO_ACCESS } }
                settle()
                fresh.refuse = { null }
                vm.sendMarks("A")
                await("the marks after a refusal of $first") { vm.marking.marks.isEmpty() }
            }
        }
    }

    /** The person comes back while the refusal of the job is still on its way. That answer is older than the return. */
    @Test fun aReturnThatOvertakesTheRefusalOfTheJobIsNotLost() {
        val decided = CountDownLatch(1)
        val hold = CountDownLatch(1)
        var refusals = 1
        server.refuse = {
            when {
                it == "GET /matches/server-1/report" -> Triple(403, "NOT_A_MEMBER", JSONObject())
                it == "GET /videos/video-1/analyses/latest" && refusals-- > 0 -> {
                    decided.countDown()
                    hold.await(10, TimeUnit.SECONDS)
                    Triple(403, "NOT_A_MEMBER", JSONObject())
                }
                else -> null
            }
        }
        val vm = waiting(server)
        vm.loadReport("A")
        await("the refusal of the report") { vm.state.value.matches.single().noAccess }
        vm.marksMayGo("A")
        await("the refusal that is on its way") { decided.count == 0L }
        settle()
        vm.sendMarks("A")
        settle()
        hold.countDown()
        await("the marks") { vm.marking.marks.isEmpty() }
    }

    /** The question of a stopped queue can get lost like any other. It is asked again without a tap, until the server has answered it. */
    @Test fun aStoppedQueueWhoseQuestionGetsLostAsksAgain() {
        val vm = waiting(server)
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the refusal") { vm.analysis.value.jobLoad == JobLoad.NO_ACCESS }
        server.offline = { true }
        vm.marksMayGo("A")
        await("the lost question") { vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        assertFalse(vm.analysis.value.sendingMarks)
        server.offline = { false }
        server.refuse = { null }
        await("the rally") { pass(1); vm.marking.marks.isEmpty() }
        assertNull(vm.analysis.value.markTrouble)
        assertFalse(vm.state.value.matches.single().noAccess)
    }

    /** The person comes back while the answer to an earlier question is on its way. That answer is older than their return, so the queue asks again. */
    @Test fun aReturnWhileAnOldRefusalIsOnItsWayIsNotLost() {
        val vm = waiting(server)
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the refusal") { vm.analysis.value.jobLoad == JobLoad.NO_ACCESS }
        settle()
        val decided = CountDownLatch(1)
        val arrives = CountDownLatch(1)
        // The server has made its answer, and the line is slow.
        server.loseAnswer = { decided.countDown(); arrives.await(10, TimeUnit.SECONDS); false }
        vm.marksMayGo("A")
        await("the question") { decided.count == 0L }
        server.loseAnswer = { false }
        server.refuse = { null }
        vm.sendMarks("A")
        arrives.countDown()
        await("the rally") { vm.marking.marks.isEmpty() }
        assertFalse(vm.state.value.matches.single().noAccess)
    }

    /** A line about the connection does not stay on the screen when the answer that comes at last is a refusal. */
    @Test fun aRefusalOfTheAccountTakesTheLineAboutTheConnectionAway() {
        val vm = waiting(server)
        vm.watchAnalysis("A", startIfMissing = false)
        await("the job") { vm.analysis.value.job != null }
        server.offline = { true }
        vm.marksMayGo("A")
        await("the lost request") { vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        server.offline = { false }
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        await("the refusal") { pass(1); vm.state.value.matches.single().noAccess }
        settle()
        assertNull(vm.analysis.value.markTrouble)
    }

    /** The marks that a stopped queue held back can leave the phone another way: the person deletes them, or takes them back. */
    @Test fun withoutAMarkThatWaitsNoReasonStands() {
        val vm = app().open()
        server.refuse = { if (it == "POST /analyses/j1/rallies") Triple(409, "VIDEO_FILE_MISSING", JSONObject()) else null }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN && !vm.analysis.value.sendingMarks }
        vm.mark("A") { it.copy(marks = emptyList()) }
        vm.sendMarks("A")
        await("the end of the queue") { vm.analysis.value.markTrouble == null }
    }

    /** An end of the session is no word about a mark. The marks wait in the account's folder for its next login. */
    @Test fun anEndedSessionCostsNoMarkAndNoWinner() {
        listOf("POST /analyses/j1/rallies", "POST /review-cards/card-r1/decisions").forEach { refused ->
            listOf("AUTH_REQUIRED", "LOGIN_FAILED").forEach { code ->
                MarkServer().use { fresh ->
                    TestAccounts.seed(context, StoredState(matches = listOf(match())))
                    val vm = AppViewModel(context).also { it.baseUrlOverride = fresh.url }
                    vm.watchAnalysis("A", startIfMissing = false)
                    await("the job") { vm.analysis.value.job != null }
                    vm.openMarking("A")
                    fresh.refuse = { if (it == refused) Triple(401, code, JSONObject()) else null }
                    vm.marksMayGo("A")
                    vm.rally(10_000, 22_000, HOME)
                    vm.mark("A") { it.released() }
                    vm.sendMarks("A")
                    await("the answer to $refused") { refused in fresh.requests }
                    settle()
                    val kept = TestAccounts.space(context).store.load().matches.single()
                    assertEquals("$refused $code", HOME, kept.marking!!.marks.single().winner)
                    assertNull("$refused $code", kept.marking!!.marks.single().refused)
                    assertFalse("the match is still the account's", kept.noAccess)
                }
            }
        }
    }

    @Test fun aVideoTheServerNoLongerHasEndsTheTriesAndSaysSo() {
        // The answer to the mark itself, and to the read that looks for a mark whose answer was lost.
        listOf(false, true).forEach { asked ->
            MarkServer().use { fresh ->
                TestAccounts.seed(context, StoredState(matches = listOf(match())))
                val vm = AppViewModel(context).also { it.baseUrlOverride = fresh.url }
                vm.watchAnalysis("A", startIfMissing = false)
                await("the job") { vm.analysis.value.job != null }
                vm.openMarking("A")
                vm.marksMayGo("A")
                fresh.offline = { asked }
                fresh.refuse = fresh::gone
                vm.rally(10_000, 22_000, HOME)
                vm.mark("A") { it.released() }
                vm.sendMarks("A")
                if (asked) {
                    await("the lost request") { vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
                    fresh.offline = { false }
                }
                // Time passes only where the queue waits for its next try. The word itself is on the screen at once.
                await("the word of the server, asked=$asked") { if (asked) pass(1); vm.analysis.value.markTrouble == MarkTrouble.VIDEO_GONE }
                assertEquals(JobLoad.VIDEO_MISSING, vm.analysis.value.jobLoad)
                assertNull("a job without its video is none", vm.analysis.value.job)
                val requests = fresh.requests.size
                repeat(4) { pass(120); settle() }
                assertEquals("asking again gets the same answer: ${fresh.requests}", requests, fresh.requests.size)
                assertEquals(1, vm.marking.waiting)
                assertFalse(vm.analysis.value.correcting || vm.analysis.value.sendingMarks)

                // The operator puts the video back, and the person opens the status screen.
                fresh.refuse = { null }
                vm.watchAnalysis("A", startIfMissing = false)
                await("the rally") { vm.marking.marks.isEmpty() }
                assertNull(vm.analysis.value.markTrouble)
            }
        }
    }

    /** The job answers and its video does not: the mark waits, and nobody made a mistake with it. */
    @Test fun aVideoWithoutItsFileTakesNoMarkAndRefusesNone() {
        val vm = app().open()
        server.refuse = { if (it == "POST /analyses/j1/rallies") Triple(409, "VIDEO_FILE_MISSING", JSONObject()) else null }
        vm.rally(10_000, 22_000, AWAY)
        vm.leave()
        await("the refusal") { vm.analysis.value.markTrouble == MarkTrouble.NOT_TAKEN && !vm.analysis.value.sendingMarks }
        assertEquals(1, vm.marking.waiting)
        assertTrue(vm.marking.refused.isEmpty())
        repeat(3) { pass(120); settle() }
        assertEquals("the rally is not asked for again", 1, server.requests.count { it.startsWith("POST") })
    }

    @Test fun aBusyServerAndAPageOfAnotherServerAreNoWordAboutTheMark() {
        val answers = listOf<(MarkServer, String) -> Unit>(
            { server, request -> var once = 1; server.refuse = { if (it == request && once-- > 0) Triple(429, "RATE_LIMITED", JSONObject()) else null } },
            { server, request -> var once = 1; server.refuse = { if (it == request && once-- > 0) Triple(408, "REQUEST_TIMEOUT", JSONObject()) else null } },
            { server, request -> var once = 1; server.page = { if (it == request && once-- > 0) 403 else null } },
        )
        listOf("POST /analyses/j1/rallies", "POST /review-cards/card-r1/decisions").forEach { request ->
            answers.forEachIndexed { index, answer ->
                MarkServer().use { fresh ->
                    TestAccounts.seed(context, StoredState(matches = listOf(match())))
                    val vm = AppViewModel(context).also { it.baseUrlOverride = fresh.url }
                    vm.watchAnalysis("A", startIfMissing = false)
                    await("the job") { vm.analysis.value.job != null }
                    vm.openMarking("A")
                    vm.marksMayGo("A")
                    answer(fresh, request)
                    vm.rally(10_000, 22_000, HOME)
                    vm.mark("A") { it.released() }
                    vm.sendMarks("A")
                    await("the mark after answer $index to $request") { pass(1); vm.marking.marks.isEmpty() }
                    assertEquals("answer $index to $request", listOf(Triple(10_000L, 22_000L, HOME)), fresh.listed.map { Triple(it.start, it.end, it.winner) })
                }
            }
        }
    }

    /** ADR-0114: a rally whose end moved asks for its winner again. The answer that still waits here was given for the old end. */
    @Test fun aWinnerThatWaitsIsNotGivenToARallyWhoseEndThePersonHasChanged() {
        val vm = app().open()
        var lost = true
        server.offline = { lost && it.endsWith("/decisions") }
        vm.rally(10_000, 22_000, HOME)
        vm.rally(40_000, 55_000, AWAY)
        vm.leave()
        await("the interval without its winner") { vm.marking.marks.first().rallyId != null && vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        // The range editor: the queue rests, and the person moves the end.
        vm.marksRest("A")
        settle()
        assertFalse(vm.analysis.value.correcting)
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.currentRallies != null }
        vm.moveRally("r1", 10_000, 31_000, "editor")
        await("the correction") { vm.analysis.value.correctedOn == "editor" }
        lost = false
        vm.marksMayGo("A")
        await("the other mark") { vm.marking.marks.isEmpty() }
        assertEquals("the review asks who won the first one", listOf(Triple(10_000L, 31_000L, null), Triple(40_000L, 55_000L, AWAY)), rallies)
    }

    /** A rally whose start alone moved is still the one the person saw end. */
    @Test fun aWinnerThatWaitsStaysWithARallyWhoseStartThePersonHasChanged() {
        val vm = app().open()
        var lost = true
        server.offline = { lost && it.endsWith("/decisions") }
        vm.rally(10_000, 22_000, HOME)
        vm.leave()
        await("the interval without its winner") { vm.marking.marks.first().rallyId != null && vm.analysis.value.markTrouble == MarkTrouble.RETRYING }
        vm.marksRest("A")
        settle()
        assertFalse(vm.analysis.value.correcting)
        vm.loadRallies("A")
        await("the list") { vm.analysis.value.currentRallies != null }
        vm.moveRally("r1", 9_000, 22_000, "editor")
        await("the correction") { vm.analysis.value.correctedOn == "editor" }
        lost = false
        vm.marksMayGo("A")
        await("the winner") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(Triple(9_000L, 22_000L, HOME)), rallies)
    }

    /** The next login must not send what is left of a queue that belongs to another account. */
    @Test fun aLogoutEndsTheQueueWhereItStands() {
        val vm = app().open()
        val reached = CountDownLatch(1)
        val hold = CountDownLatch(1)
        server.before = { if (it == "POST /analyses/j1/rallies") { reached.countDown(); hold.await(10, TimeUnit.SECONDS) } }
        vm.rally(10_000, 22_000, HOME)
        vm.leave()
        await("the request") { reached.count == 0L }
        vm.logout(evenWithoutAnswer = true)
        await("the logout") { vm.state.value.matches.isEmpty() }
        hold.countDown()
        await("the mark on the server") { server.listed.size == 1 }
        settle()
        assertEquals("nothing went out after it: ${server.requests}", "POST /analyses/j1/rallies", server.requests.last { it.contains("j1") })
        assertTrue("the next login finds it", TestAccounts.space(context).store.load().matches.single().marking!!.marks.single().asked)
    }

    /** One queue at a time: the one of a match that is no longer open does not go on beside the one of the match that is. */
    /** A queue that stands ends when the app moves to another match, whatever that match looks like. A later call starts one that reads its own match. */
    @Test fun aStoppedQueueEndsWithItsMatch() {
        val other = match("B").copy(check = VideoCheck("video-2", VideoCheck.READY, null, null, null, null, 600_000, null, emptyList()))
        val waits = match().copy(marking = Marking(jobId = "j1", durationMs = 600_000, marks = listOf(RallyMark(10_000, 22_000, HOME))))
        val vm = app(StoredState(matches = listOf(waits, other)))
        server.refuse = { Triple(403, "NOT_A_MEMBER", JSONObject()) }
        vm.watchAnalysis("A", startIfMissing = false)
        await("the refusal") { vm.analysis.value.jobLoad == JobLoad.NO_ACCESS }
        vm.marksMayGo("A")
        quiet(server, "the first match")
        vm.watchAnalysis("B", startIfMissing = false)
        await("the refusal of the other") { vm.analysis.value.run { matchId == "B" && jobLoad == JobLoad.NO_ACCESS } }
        settle()
        server.refuse = { null }
        vm.sendMarks("A")
        await("the rally") { vm.state.value.matches.first { it.localId == "A" }.marking!!.marks.isEmpty() }
    }

    @Test fun theQueueOfAnotherMatchTakesThePlaceOfTheOneThatRuns() {
        val other = match("B").copy(check = VideoCheck("video-2", VideoCheck.READY, null, null, null, null, 600_000, null, emptyList()))
        val vm = app(StoredState(matches = listOf(match(), other))).also { it.watchAnalysis("A", startIfMissing = false) }
        await("the job") { vm.analysis.value.job != null }
        vm.openMarking("A")
        vm.marksMayGo("A")
        val reached = CountDownLatch(1)
        val hold = CountDownLatch(1)
        server.before = { if (it == "POST /analyses/j1/rallies") { reached.countDown(); hold.await(10, TimeUnit.SECONDS) } }
        fun marking() = vm.state.value.matches.first { it.localId == "A" }.marking!!
        vm.rally(10_000, 22_000, HOME)
        vm.mark("A") { it.released() }
        vm.sendMarks("A")
        await("the request") { reached.count == 0L }
        vm.watchAnalysis("B", startIfMissing = false)
        vm.marksMayGo("B")
        hold.countDown()
        await("the mark on the server") { server.listed.size == 1 }
        settle()
        assertEquals("${server.requests}", 0, server.requests.count { it == "GET /analyses/j1/rallies" })

        // Back on the first match its queue finds the rally and asks for no second one.
        vm.marksRest("B")
        vm.marksRest("A")
        vm.watchAnalysis("A", startIfMissing = false)
        vm.marksMayGo("A")
        await("the winner") { marking().marks.isEmpty() }
        assertEquals(listOf(Triple(10_000L, 22_000L, HOME)), rallies)
    }

    /** The place of a rally is taken from the moment the server has it, whether the list with it came or not. */
    @Test fun aRallyWhoseListDidNotComeStillTakesItsPlace() {
        val vm = app().open()
        server.offline = { it == "GET /analyses/j1/rallies" }
        vm.rally(10_000, 22_000, null)
        vm.leave()
        await("the rally") { vm.marking.marks.isEmpty() }
        assertEquals(listOf(Span(10_000, 22_000)), vm.marking.listed)
        assertNull("no second mark on top of it", vm.mark("A") { it.serve(15_000) })
    }

    /** A phone that rebuilt the screen never told the app that the person left it. */
    @Test fun theScreenThatOpensAgainLetsTheLastMarkGo() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        settle()
        assertEquals(0, vm.marking.waiting)
        vm.openMarking("A")
        assertEquals(1, vm.marking.waiting)
    }

    /** A pause of the list far behind an open serve would show a rally that nobody can end there. */
    @Test fun aPauseOfTheListDoesNotLeadAwayFromAnOpenServe() {
        val vm = app().open()
        vm.mark("A") { it.serve(12_000) }
        vm.mark("A") { it.copy(atMs = 15_000) }
        vm.openMarking("A", atMs = 90_000)
        assertEquals(12_000L to 12_000L, vm.marking.openServeMs to vm.marking.atMs)
        vm.mark("A") { it.copy(atMs = 15_000) }
        vm.openMarking("A")
        assertEquals("without a pause the person comes back to where they stopped", 15_000L, vm.marking.atMs)
    }

    /** What a person adds to a list they have confirmed is a correction. It does not turn the whole match into an unfinished one. */
    @Test fun aConfirmedListIsNoUnfinishedMarkingAnyMore() {
        val vm = app().open()
        vm.rally(10_000, 22_000, HOME)
        vm.leave()
        await("the rally") { vm.marking.marks.isEmpty() && vm.analysis.value.run { !sendingMarks && !correcting && currentRallies != null } }
        val match = { vm.state.value.matches.single() }
        assertTrue("one rally of a whole match", match().marksOpen)
        vm.confirmRallyList()
        await("the confirmation") { match().analysis!!.listConfirmed }
        assertFalse(match().marksOpen)
        server.put(40_000, 50_000, byUser = true, winner = AWAY)
        vm.watchAnalysis("A", startIfMissing = false)
        await("the list of now") { !match().analysis!!.listConfirmed }
        assertFalse(match().marksOpen)
    }

    @Test fun aTapThatTheRulesRefuseWritesNothing() {
        val vm = app()
        assertNull("nobody opened the screen", vm.mark("A") { it.serve(1_000) })
        vm.openMarking("A", atMs = 90_000)
        assertEquals(Marking(atMs = 90_000, durationMs = 600_000), vm.marking)
        assertNull(vm.mark("A") { it.finish(95_000, HOME) })
        vm.openMarking("A")
        assertEquals("the person comes back to where they stopped", 90_000L, vm.marking.atMs)
        vm.mark("A") { it.serve(95_000) }
        assertEquals(95_000L, TestAccounts.space(context).store.load().matches.single().marking!!.openServeMs)
    }
}
