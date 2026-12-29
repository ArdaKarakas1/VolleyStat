package com.voleybolveveleybol.volleystat.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.AppViewModel
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.VolleyStatApp
import com.voleybolveveleybol.volleystat.data.StandInGallery
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.partJson
import com.voleybolveveleybol.volleystat.ui.screens.ClipPlaceholder
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch

private const val HOME_TEAM = "Soru Ev"
private const val AWAY_TEAM = "Soru Misafir"
private const val RALLIES = 3

/**
 * The review from its first question to the report, on a phone that was asked nothing yet and holds no roster, against a
 * stand-in server. It makes the follow-up cards the way the real one does: a type for a rally with a winner, a scorer for an
 * attack, a block or an ace. Every answer here is invented.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ReviewQuestionsFlowTest {
    private val server = MockWebServer()
    /** What the server holds: the answer of each card. w is the winner question of a rally, t the type and s the scorer. */
    private val answers = ConcurrentHashMap<String, String>()
    private val decisions = CopyOnWriteArrayList<Pair<String, String>>()
    private val scopes = CopyOnWriteArrayList<String?>()
    /** The server is there and can not answer for the cards. */
    @Volatile private var cardsFail = false

    /** The recording of the match. It is gone, unless a test writes it. */
    private val recording get() = File(TestAccounts.space(ApplicationProvider.getApplicationContext()).recordings, "m1.mp4")

    private val match get() = MatchRecord(
        "m1", HOME_TEAM, AWAY_TEAM, 1L, LocalVideo(recording.path, VideoSource.CAMERA, "m1.mp4", 10, "video/mp4", null, null, null, null),
        session = UploadSession("sha", "server-1", "upload-1", 10),
        check = VideoCheck("video-1", VideoCheck.READY, null, null, null, null, null, null, emptyList()),
        analysis = AnalysisSummary("j1", AnalysisSummary.NEEDS_REVIEW, mock = false, reviewOpen = RALLIES, reviewTotal = RALLIES),
    )

    private fun seed(match: MatchRecord, teams: List<Team> = emptyList()) =
        TestAccounts.seed(ApplicationProvider.getApplicationContext(), StoredState(teams = teams, matches = listOf(match)))

    private fun winner(rally: Int) = answers["w$rally"]
    private fun won(rally: Int) = winner(rally).let { it == "HOME" || it == "AWAY" }
    private fun ok(json: JSONObject) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json.toString())

    private fun card(id: String, rally: Int, type: String, scope: String, options: List<String>) = JSONObject().put("id", id).put("rallyId", "r$rally").put("rallySequence", rally)
        .put("questionType", type).put("scope", scope).put("clipStartMs", rally * 10_000).put("clipEndMs", rally * 10_000 + 6_000).put("options", JSONArray(options))
        .put("status", if (answers[id] == null) "OPEN" else "ANSWERED").put("answer", answers[id] ?: JSONObject.NULL).put("version", 1)

    private fun cards(scope: String?): JSONObject {
        val all = (1..RALLIES).flatMap { rally ->
            listOfNotNull(
                card("w$rally", rally, "RALLY_WINNER", "SCORE", listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE")),
                card("t$rally", rally, "TERMINAL_ACTION", "DETAIL", listOf("ATTACK", "BLOCK", "ACE", "OPPONENT_ERROR", "UNSURE")).takeIf { won(rally) },
                card("s$rally", rally, "SCORER", "DETAIL", (1..99).map { "JERSEY:$it" } + "UNKNOWN_PLAYER").takeIf { answers["t$rally"] in setOf("ATTACK", "BLOCK", "ACE") },
            )
        }.filter { scope == "ALL" || it.getString("scope") == "SCORE" }
        return JSONObject().put("cards", JSONArray(all)).put("position", JSONObject().put("answered", all.count { it.getString("status") != "OPEN" }).put("total", all.size))
    }

    private fun job(): JSONObject {
        val open = (1..RALLIES).count { winner(it) == null }
        return JSONObject().put("id", "j1").put("videoId", "video-1").put("state", if (open == 0) "COMPLETE" else "NEEDS_REVIEW")
            .put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
            .put("counts", JSONObject().put("rallies", RALLIES).put("reviewOpen", open).put("reviewTotal", RALLIES))
    }

    private fun rallies() = JSONObject().put("rallyListVersion", 1).put("listConfirmed", false).put("videoDurationMs", 60_000).put("matches", JSONArray())
        .put("rules", JSONObject().put("setsToWin", 3).put("setTarget", 25).put("decidingSetTarget", 15).put("winBy", 2).put("decidingSetNumber", 5))
        .put("rallies", JSONArray((1..RALLIES).map { rally ->
            JSONObject().put("id", "r$rally").put("sequence", rally).put("startMs", rally * 10_000).put("endMs", rally * 10_000 + 5_000).put("origin", "ANALYZER")
                .put("status", "PROPOSED").put("proposedWinner", "UNKNOWN").put("winner", JSONObject.NULL).put("scoreAfter", JSONObject.NULL)
        }))

    private fun value(number: Int?) = JSONObject().put("value", number ?: JSONObject.NULL).put("status", if (number == null) "UNKNOWN" else "PARTIAL")

    private fun report(): JSONObject {
        val rallies = 1..RALLIES
        val typed = rallies.count { answers["t$it"] != null && answers["t$it"] != "UNSURE" }
        val scored = rallies.count { answers["s$it"]?.startsWith("JERSEY:") == true }
        fun team(side: String) = JSONObject().put("points", value(rallies.count { winner(it) == side }))
            .put("attackPoints", value(rallies.count { winner(it) == side && answers["t$it"] == "ATTACK" }.takeIf { typed > 0 }))
            .put("blockPoints", value(null)).put("aces", value(null)).put("opponentErrors", value(null))
        fun coverage(metric: String, verified: Int) = JSONObject().put("metricId", metric).put("eligibleN", RALLIES).put("observedN", verified).put("verifiedN", verified).put("status", "PARTIAL")
        val stop = rallies.firstOrNull { !won(it) }
        return JSONObject().put("jobId", "j1").put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
            .put("verificationStatus", "PARTIALLY_VERIFIED").put("ralliesMayBeMissing", true)
            .put("rallies", JSONObject().put("proposed", RALLIES).put("verified", rallies.count(::won)).put("rejected", 0)
                .put("unresolved", rallies.count { winner(it) == "UNSURE" }).put("open", rallies.count { winner(it) == null }))
            .put("score", JSONObject().put("status", "PARTIAL").put("stoppedAtRally", stop ?: JSONObject.NULL).put("unplacedRallies", if (stop == null) 0 else RALLIES - stop + 1)
                .put("matches", JSONArray(listOf(partJson(listOf(SetScore(1, 1, 0, false)))))))
            .put("teams", JSONObject().put("home", team("HOME")).put("away", team("AWAY")))
            .put("players", JSONArray()).put("unattributed", JSONObject().put("home", 1).put("away", 0))
            .put("coverage", JSONArray(listOf(coverage("RALLY_WINNER", rallies.count(::won)), coverage("TERMINAL_ACTION", typed), coverage("SCORER", scored))))
    }

    @get:Rule(order = 0) val seeded = object : ExternalResource() {
        override fun before() {
            // See JourneyTest: the static factory would hand the view model another test's Application.
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.requestUrl!!.encodedPath.removePrefix("/v1")
                    return when {
                        path == "/matches/server-1/report" -> ok(report())
                        path == "/videos/video-1/analyses/latest" -> ok(job())
                        path == "/analyses/j1/rallies" -> ok(rallies())
                        path == "/analyses/j1/review-cards" -> request.requestUrl!!.queryParameter("scope").let { scopes += it; if (cardsFail) MockResponse().setResponseCode(503) else ok(cards(it)) }
                        path.startsWith("/review-cards/") -> {
                            val id = path.removePrefix("/review-cards/").removeSuffix("/decisions")
                            val selection = JSONObject(request.body.readUtf8()).getString("selection")
                            decisions += id to selection
                            answers[id] = selection
                            ok(JSONObject().put("job", job()).put("reportRevision", 2))
                        }
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            server.start()
            seed(match)
        }

        override fun after() = server.shutdown()
    }
    @get:Rule(order = 1) val app = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int, vararg arguments: Any) = app.activity.getString(id, *arguments)
    private fun waitFor(text: String) = app.waitUntil(20_000) { app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun shown(text: String) = app.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) = app.onNodeWithText(text).performClick()
    private fun back() {
        app.runOnUiThread { app.activity.onBackPressedDispatcher.onBackPressed() }
        app.waitForIdle()
    }

    private val viewModel get() = ViewModelProvider(app.activity)[AppViewModel::class.java]

    private fun openTheApp() {
        viewModel.baseUrlOverride = server.url("/v1").toString()
        app.setContent {
            VolleyStatTheme { VolleyStatApp(editorVideo = { _, _, _ -> remember { FakeControl(10_000).video } }, clipPlayer = { _, _, _, _ -> ClipPlaceholder() }) }
        }
        app.onAllNodesWithText("$HOME_TEAM - $AWAY_TEAM", substring = true).onFirst().performClick()
    }

    private fun openTheReport() {
        openTheApp()
        waitFor(text(R.string.report_open_review, RALLIES))
    }

    private fun openTheReview() {
        openTheReport()
        tap(text(R.string.report_open_review, RALLIES))
        waitFor(text(R.string.review_ask_title))
    }

    @Test fun theReviewAsksOnceWhatToAskAndKeepsTheAnswerForTheNextMatch() {
        openTheReview()
        // Going back without an answer decides nothing: the next time the question is there again.
        back()
        waitFor(text(R.string.report_open_review, RALLIES))
        tap(text(R.string.report_open_review, RALLIES))
        waitFor(text(R.string.review_ask_title))
        tap(text(R.string.review_ask_winner))
        waitFor(text(R.string.review_question_winner))
        tap(HOME_TEAM)
        waitFor(text(R.string.review_position, 2, RALLIES))
        assertTrue("no detail was asked for", scopes.all { it == "SCORE" })

        back()
        waitFor(text(R.string.report_open_review, RALLIES - 1))
        tap(text(R.string.report_open_review, RALLIES - 1))
        waitFor(text(R.string.review_position, 2, RALLIES))
        assertEquals("the question came once", false, shown(text(R.string.review_ask_title)))
    }

    /** Answers the winner and the type of the card's rally, and waits for the question who scored. */
    private fun attackBy(team: String) {
        waitFor(text(R.string.review_question_winner))
        tap(team)
        waitFor(text(R.string.review_question_action))
        tap(text(R.string.review_action_attack))
        waitFor(text(R.string.review_question_scorer))
    }

    @Test fun aNumberWithoutARosterIsTypedOnceAndIsOneTapForTheNextPointOfThisTeam() {
        openTheReview()
        tap(text(R.string.review_ask_details))
        attackBy(AWAY_TEAM)
        app.onNodeWithText(text(R.string.review_type_note)).assertExists()
        tap(text(R.string.review_type_jersey))
        app.onNode(hasSetTextAction()).performTextInput("014")
        app.onNode(hasSetTextAction()).assertTextContains("1")
        app.onNode(hasSetTextAction()).performTextReplacement("14")
        app.onNode(hasSetTextAction()).performImeAction()

        // The next point of the same team offers the number. One tap answers.
        attackBy(AWAY_TEAM)
        assertEquals("the field belongs to the card before", 0, app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        app.onNodeWithText(text(R.string.review_jersey, 14)).performScrollTo().performClick()

        // Number 14 of one team is not number 14 of the other, so a point of the home team offers nothing yet.
        attackBy(HOME_TEAM)
        assertEquals(false, shown(text(R.string.review_jersey, 14)))
        tap(text(R.string.review_unknown_player))
        waitFor(text(R.string.review_empty_title))
        assertEquals(listOf("s1" to "JERSEY:14", "s2" to "JERSEY:14", "s3" to "UNKNOWN_PLAYER"), decisions.filter { it.first.startsWith("s") })
    }

    @Test fun anOpenNumberFieldAndItsNumberStayWithTheirCardWhenTheNextOneAsksTheSame() {
        // Two scorer questions in a row: the winner and the type of rally 2 are answered already.
        answers.putAll(mapOf("w1" to "HOME", "t1" to "ATTACK", "w2" to "HOME", "t2" to "BLOCK", "w3" to "AWAY", "t3" to "UNSURE"))
        openTheApp()
        waitFor(text(R.string.report_details_missing, 1, RALLIES))
        app.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().performClick()
        app.onNodeWithText(text(R.string.action_go_review)).performScrollTo().performClick()
        waitFor(text(R.string.review_question_scorer))
        tap(text(R.string.review_type_jersey))
        app.onNode(hasSetTextAction()).performTextInput("14")
        app.onNode(hasSetTextAction()).performImeAction()

        waitFor(text(R.string.review_position, 6, 8))
        assertEquals(listOf("s1" to "JERSEY:14"), decisions.toList())
        assertEquals("the field of rally 1 does not stand open on rally 2", 0, app.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().size)
        tap(text(R.string.review_type_jersey))
        assertEquals("", app.onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }

    @Test fun theQuestionWhoScoredOffersTheRosterOfTheTeamThatWonTheRally() {
        seed(match.copy(homeTeamId = "h", awayTeamId = "a"), listOf(Team("h", HOME_TEAM, listOf(Player("p1", "Deniz", 7))), Team("a", AWAY_TEAM, listOf(Player("p2", "Ece", 9)))))
        openTheReview()
        tap(text(R.string.review_ask_details))
        attackBy(AWAY_TEAM)
        val home = text(R.string.review_jersey_named, 7, "Deniz")
        val away = text(R.string.review_jersey_named, 9, "Ece")
        assertEquals(listOf(true, false), listOf(shown(away), shown(home)))
        app.onNodeWithText(away).performScrollTo().performClick()

        attackBy(HOME_TEAM)
        assertEquals(listOf(true, false), listOf(shown(home), shown(away)))
        app.onNodeWithText(home).performScrollTo().performClick()
        waitFor(text(R.string.review_position, 7, 7))
        assertEquals(listOf("s1" to "JERSEY:9", "s2" to "JERSEY:7"), decisions.filter { it.first.startsWith("s") })
    }

    /** Answers the three winners, the second one with "not sure", and goes back to the report from the end. */
    private fun answerWithRallyTwoUnsure() {
        waitFor(text(R.string.review_position, 1, RALLIES))
        tap(HOME_TEAM)
        waitFor(text(R.string.review_position, 2, RALLIES))
        tap(text(R.string.review_unsure))
        waitFor(text(R.string.review_position, 3, RALLIES))
    }

    @Test fun aFirstReadThatFailsStillLeadsToTheRallyWhenItIsAskedForAgain() {
        openTheReview()
        tap(text(R.string.review_ask_winner))
        answerWithRallyTwoUnsure()
        back()
        waitFor(text(R.string.report_score_stopped, 2))
        // The cards of this visit are still in memory, on rally 3, while the first read of the next one fails.
        cardsFail = true
        tap(text(R.string.action_go_to_rally, 2))
        waitFor(text(R.string.review_load_failed))
        app.onNodeWithText(text(R.string.review_position, 3, RALLIES)).assertIsDisplayed()
        cardsFail = false
        app.onNodeWithText(text(R.string.action_retry)).performScrollTo().performClick()
        waitFor(text(R.string.review_position, 2, RALLIES))

        // The screen has shown what it was opened for. The next failure and its retry leave the person where they went.
        tap(text(R.string.review_next))
        waitFor(text(R.string.review_position, 3, RALLIES))
        cardsFail = true
        app.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().performClick()
        waitFor(text(R.string.review_load_failed))
        cardsFail = false
        app.onNodeWithText(text(R.string.action_retry)).performScrollTo().performClick()
        // With the type of rally 1 the card of rally 3 is the fourth of four.
        waitFor(text(R.string.review_position, 4, 4))
        // And so does the way to the range editor and back.
        app.onNodeWithText(text(R.string.review_fix_rally)).performScrollTo().performClick()
        waitFor(text(R.string.action_end_here))
        val reads = scopes.size
        back()
        app.waitUntil(20_000) { app.waitForIdle(); scopes.size > reads && !viewModel.analysis.value.readingCards }
        app.onNodeWithText(text(R.string.review_position, 4, 4)).assertIsDisplayed()
    }

    /** The cards of an earlier visit were on the screen. They do not count as the ones it was opened for, also not once the app is gone. */
    @Test fun anAppTheSystemEndedBeforeTheReviewShowedItsRallyStillGoesThere() {
        val url = server.url("/v1").toString()
        var model by mutableStateOf(viewModel.also { it.baseUrlOverride = url })
        val restoration = StateRestorationTester(app)
        restoration.setContent { VolleyStatTheme { VolleyStatApp(viewModel = model, clipPlayer = { _, _, _, _ -> ClipPlaceholder() }) } }
        app.onAllNodesWithText("$HOME_TEAM - $AWAY_TEAM", substring = true).onFirst().performClick()
        waitFor(text(R.string.report_open_review, RALLIES))
        tap(text(R.string.report_open_review, RALLIES))
        waitFor(text(R.string.review_ask_title))
        tap(text(R.string.review_ask_winner))
        answerWithRallyTwoUnsure()
        back()
        waitFor(text(R.string.report_score_stopped, 2))
        cardsFail = true
        tap(text(R.string.action_go_to_rally, 2))
        waitFor(text(R.string.review_load_failed))
        app.onNodeWithText(text(R.string.review_position, 3, RALLIES)).assertIsDisplayed()

        cardsFail = false
        model = AppViewModel(ApplicationProvider.getApplicationContext()).also { it.baseUrlOverride = url }
        restoration.emulateSavedInstanceStateRestore()
        waitFor(text(R.string.review_position, 2, RALLIES))
    }

    @Test fun cardsThatDoNotComeAtTheEndAreSaidToBeMissingUntilTheRetryBringsThem() {
        (1..RALLIES).forEach { answers["w$it"] = "HOME" }
        openTheApp()
        waitFor(text(R.string.report_details_missing, RALLIES, RALLIES))
        app.onNodeWithText(text(R.string.report_review_video)).performScrollTo().performClick()
        waitFor(text(R.string.review_empty_title))
        cardsFail = true
        app.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().performClick()
        waitFor(text(R.string.review_load_failed))
        assertEquals("the server holds a question for each of these rallies", false, shown(text(R.string.review_empty_title)))
        tap(text(R.string.action_retry))
        waitFor(text(R.string.review_load_failed))
        assertEquals(false, shown(text(R.string.review_empty_title)))

        cardsFail = false
        tap(text(R.string.action_retry))
        waitFor(text(R.string.review_end_open_details, RALLIES))
        assertEquals(false, shown(text(R.string.review_load_failed)))
        tap(text(R.string.review_go_open))
        waitFor(text(R.string.review_question_action))
    }

    @Test fun comingBackFromTheRallyListWithoutAConnectionDoesNotCallEverythingDecided() {
        (1..RALLIES).forEach { answers["w$it"] = "HOME" }
        openTheApp()
        waitFor(text(R.string.report_details_missing, RALLIES, RALLIES))
        app.onNodeWithText(text(R.string.report_review_video)).performScrollTo().performClick()
        waitFor(text(R.string.review_empty_title))
        tap(text(R.string.rallies_title))
        waitFor(text(R.string.rallies_help))
        cardsFail = true
        back()
        waitFor(text(R.string.review_load_failed))
        assertEquals(false, shown(text(R.string.review_empty_title)))
        cardsFail = false
        tap(text(R.string.action_retry))
        waitFor(text(R.string.review_empty_title))
        assertEquals(false, shown(text(R.string.review_load_failed)))
    }

    @Test fun theNoticeOfTheReportOpensExactlyTheRallyTheScoreStopsAt() {
        openTheReview()
        tap(text(R.string.review_ask_winner))
        waitFor(text(R.string.review_position, 1, RALLIES))
        tap(HOME_TEAM)
        waitFor(text(R.string.review_position, 2, RALLIES))
        tap(text(R.string.review_unsure))
        waitFor(text(R.string.review_position, 3, RALLIES))
        tap(text(R.string.review_skip))

        // Rally 3 is the open card. The score already stops at rally 2, which has the answer "not sure".
        waitFor(text(R.string.review_end_stop, 2))
        app.onNodeWithText(text(R.string.review_end_unsure_winners, 1)).assertIsDisplayed()
        app.onNodeWithText(text(R.string.review_end_open_winners, 1)).assertIsDisplayed()
        tap(text(R.string.action_open_report))

        waitFor(text(R.string.report_score_stopped, 2))
        tap(text(R.string.action_go_to_rally, 2))
        waitFor(text(R.string.review_position, 2, RALLIES))
        app.onNodeWithText(text(R.string.review_your_answer)).assertIsDisplayed()
        tap(AWAY_TEAM)
        waitFor(text(R.string.review_position, 3, RALLIES))
        back()
        // The report below was read again, and now it names the next rally.
        waitFor(text(R.string.report_score_stopped, 3))
    }

    @Test fun theSwitchOnTheReportBringsTheDetailQuestionsOfPointsThatAreDecided() {
        (1..RALLIES).forEach { answers["w$it"] = "HOME" }
        openTheApp()
        waitFor(text(R.string.report_details_missing, RALLIES, RALLIES))
        app.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().performClick()
        app.onNodeWithText(text(R.string.action_go_review)).performScrollTo().performClick()

        // The switch was the answer, so the review asks no second time. The first open card is the type of the first point.
        waitFor(text(R.string.review_question_action))
        app.onNodeWithText(text(R.string.review_position, 2, 2 * RALLIES)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_ask_title)))
        assertEquals("ALL", scopes.last())
    }

    /** What the app gave the player of one question, and the player's way to say that it failed. */
    private class Call(val question: String, val url: String, val headers: Map<String, String>, val fail: () -> Unit)

    /** Opens the first question with players that show nothing and keep what they were given. The range editor's calls go to [edits]. */
    private fun openTheFirstQuestion(edits: MutableList<Call> = mutableListOf()): MutableList<Call> {
        val calls = CopyOnWriteArrayList<Call>()
        ViewModelProvider(app.activity)[AppViewModel::class.java].baseUrlOverride = server.url("/v1").toString()
        app.setContent {
            VolleyStatTheme {
                VolleyStatApp(
                    editorVideo = { url, _, headers -> edits += Call(question, url, headers, onFailed); remember { FakeControl(10_000).video } },
                    clipPlayer = { url, _, _, headers -> calls += Call(question, url, headers, onFailed) },
                )
            }
        }
        app.onAllNodesWithText("$HOME_TEAM - $AWAY_TEAM", substring = true).onFirst().performClick()
        waitFor(text(R.string.report_open_review, RALLIES))
        tap(text(R.string.report_open_review, RALLIES))
        waitFor(text(R.string.review_ask_title))
        tap(text(R.string.review_ask_winner))
        waitFor(text(R.string.review_position, 1, RALLIES))
        app.waitForIdle()
        return calls
    }

    private val session = mapOf("Authorization" to "Bearer ${TestAccounts.SESSION.token}")
    private val onServer get() = server.url("/v1/videos/video-1/content").toString()

    @Test fun aRecordingOnThePhonePlaysWithoutTheServerAndTheServerTakesOverOnceItFails() {
        recording.apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(10))
        val onPhone = Uri.fromFile(recording).toString()
        val calls = openTheFirstQuestion()
        assertEquals("the clip never starts with the server", setOf(onPhone), calls.map { it.url }.toSet())
        assertTrue("the session stays away from an address on the phone", calls.all { it.headers.isEmpty() })

        app.runOnUiThread { calls.last().fail() }
        app.waitForIdle()
        assertEquals(onServer, calls.last().url)
        assertEquals(session, calls.last().headers)
        assertEquals("the same question goes on", "w1", calls.last().question)

        // The server fails as well. The app does not go back to the file, and the next question does not try it either.
        val before = calls.size
        app.runOnUiThread { calls.last().fail() }
        app.waitForIdle()
        tap(HOME_TEAM)
        waitFor(text(R.string.review_position, 2, RALLIES))
        app.waitForIdle()
        assertEquals(setOf(onServer), calls.drop(before).map { it.url }.toSet())
        assertEquals("w2", calls.last().question)
    }

    @Test fun theRangeEditorReadsTheRecordingOnThePhoneToo() {
        recording.apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(10))
        val edits = CopyOnWriteArrayList<Call>()
        openTheFirstQuestion(edits)
        app.onNodeWithText(text(R.string.review_fix_rally)).performScrollTo().performClick()
        waitFor(text(R.string.action_end_here))
        assertEquals(setOf(Uri.fromFile(recording).toString()), edits.map { it.url }.toSet())
        assertTrue(edits.all { it.headers.isEmpty() })

        app.runOnUiThread { edits.last().fail() }
        app.waitForIdle()
        assertEquals(onServer, edits.last().url)
        assertEquals(session, edits.last().headers)
    }

    @Test fun aGalleryVideoTakesOverWithTheQuestionAfterItsProof() {
        val bytes = ByteArray(5_000) { (it % 251).toByte() }
        val gallery = StandInGallery.open()
        gallery.file = File(recording.parentFile!!.apply { mkdirs() }, "gallery.mp4").apply { writeBytes(bytes) }
        gallery.gate = CountDownLatch(1)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        seed(
            match.copy(
                video = match.video!!.copy(location = StandInGallery.PICKED, source = VideoSource.GALLERY, sizeBytes = bytes.size.toLong()),
                session = match.session.copy(sha256 = digest),
            )
        )
        val calls = openTheFirstQuestion()
        val vm = ViewModelProvider(app.activity)[AppViewModel::class.java]
        assertEquals(setOf(onServer), calls.map { it.url }.toSet())

        gallery.gate!!.countDown()
        // The proof lands on the main thread, which a condition that reads only memory would never let run.
        app.waitUntil(20_000) { app.waitForIdle(); vm.state.value.phoneCopies["m1"] != null }
        app.waitForIdle()
        assertEquals("the clip on the screen is not interrupted", onServer, calls.last().url)

        tap(HOME_TEAM)
        waitFor(text(R.string.review_position, 2, RALLIES))
        app.waitForIdle()
        assertEquals("w2", calls.last().question)
        assertEquals(StandInGallery.PICKED, calls.last().url)
        assertTrue(calls.last().headers.isEmpty())
    }
}
