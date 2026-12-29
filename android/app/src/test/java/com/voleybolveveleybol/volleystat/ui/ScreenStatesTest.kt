package com.voleybolveveleybol.volleystat.ui

import com.voleybolveveleybol.volleystat.ui.screens.RecordingActions
import com.voleybolveveleybol.volleystat.model.MAX_VIDEO_BYTES
import com.voleybolveveleybol.volleystat.data.HalfFile
import com.voleybolveveleybol.volleystat.data.CopyResult
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.RecordingCopy
import androidx.compose.ui.test.hasContentDescription
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertNotEquals
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.MarkTrouble
import com.voleybolveveleybol.volleystat.RemovalFailure
import com.voleybolveveleybol.volleystat.AppUiState
import com.voleybolveveleybol.volleystat.CardReads
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.MatchList
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.RecordingFile
import com.voleybolveveleybol.volleystat.ReportLoad
import com.voleybolveveleybol.volleystat.ReviewProblem
import com.voleybolveveleybol.volleystat.model.RecordingRoom
import com.voleybolveveleybol.volleystat.model.RoomLimit
import com.voleybolveveleybol.volleystat.model.AnalysisJob
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Coverage
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewDeck
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.SetPoint
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.StatValue
import com.voleybolveveleybol.volleystat.model.TeamStats
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.screens.ClipPlaceholder
import com.voleybolveveleybol.volleystat.ui.screens.GuideScreen
import com.voleybolveveleybol.volleystat.ui.screens.HomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchesScreen
import com.voleybolveveleybol.volleystat.ui.screens.PlayersScreen
import com.voleybolveveleybol.volleystat.FEEDBACK_ADDRESS
import com.voleybolveveleybol.volleystat.ui.screens.ProfileScreen
import com.voleybolveveleybol.volleystat.ui.screens.RecordOverlay
import com.voleybolveveleybol.volleystat.ui.screens.RecordUi
import com.voleybolveveleybol.volleystat.ui.screens.ReportScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReviewScreen
import com.voleybolveveleybol.volleystat.ui.screens.StatusScreen
import com.voleybolveveleybol.volleystat.ui.screens.VideoCheckScreen
import com.voleybolveveleybol.volleystat.ui.screens.VideoSourceScreen
import com.voleybolveveleybol.volleystat.ui.screens.WelcomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.matchChips
import com.voleybolveveleybol.volleystat.ui.screens.unfinished
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.voleybolveveleybol.volleystat.part
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.PlayerLine
import com.voleybolveveleybol.volleystat.model.MatchPart
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.filter
import androidx.compose.ui.test.onSiblings
import org.junit.Assert.assertFalse
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.autofill.ContentType
import com.voleybolveveleybol.volleystat.ui.screens.LocalAutofillCommit
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.voleybolveveleybol.volleystat.AccountChange
import com.voleybolveveleybol.volleystat.AccountUi
import com.voleybolveveleybol.volleystat.LegacyQuestion
import com.voleybolveveleybol.volleystat.data.AccountUser
import com.voleybolveveleybol.volleystat.data.AttemptScope
import com.voleybolveveleybol.volleystat.data.AuthProblem
import com.voleybolveveleybol.volleystat.data.PasswordRule
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.data.SignupClosedReason
import com.voleybolveveleybol.volleystat.data.SignupMode
import androidx.compose.ui.test.junit4.StateRestorationTester
import com.voleybolveveleybol.volleystat.model.Settings
import com.voleybolveveleybol.volleystat.ui.screens.DeleteAccountScreen
import com.voleybolveveleybol.volleystat.ui.screens.LegacyScreen
import com.voleybolveveleybol.volleystat.ui.screens.AccountAction
import com.voleybolveveleybol.volleystat.ui.screens.AccountOutcome
import com.voleybolveveleybol.volleystat.ui.screens.PasswordChangeScreen
import com.voleybolveveleybol.volleystat.ui.screens.LoginScreen
import com.voleybolveveleybol.volleystat.ui.screens.ProfileAccountActions
import com.voleybolveveleybol.volleystat.ui.screens.RegisterScreen
import com.voleybolveveleybol.volleystat.ui.screens.StartScreen
import com.voleybolveveleybol.volleystat.RalliesLoad
import com.voleybolveveleybol.volleystat.UploadProgress
import com.voleybolveveleybol.volleystat.UploadRefusal
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.ui.screens.RalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.RallyEditorWaiting

/**
 * What single screens say in the states an independent review found wrong in version 0.4.0:
 * skipped cards, failed loads, a missing report, lower bounds, and server codes on screen.
 * All names and numbers are invented.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenStatesTest {
    @get:Rule val compose = createComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun show(content: @Composable () -> Unit) = compose.setContent { VolleyStatTheme(dark = false) { content() } }

    private val video = LocalVideo("/data/kayit.mp4", VideoSource.CAMERA, "kayit.mp4", 1_000, "video/mp4", 60_000, 1920, 1080, null)
    private val match = MatchRecord("m1", "A Takımı", "B Takımı", 1L, video, check = VideoCheck("v1", VideoCheck.READY, null, 1920, 1080, 30.0, 60_000, "h264", emptyList()))

    private fun job(state: String, failure: String? = null) = AnalysisJob("j1", "v1", state, null, null, null, "motion-baseline", "BASELINE", false, failure, 3, 1, 3)
    private fun card(sequence: Int, answer: String?) = ReviewCard(
        "c$sequence", "r$sequence", sequence, ReviewCard.RALLY_WINNER, "SCORE", 1_000, 5_000, null,
        listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE"), if (answer == null) "OPEN" else "ANSWERED", answer, 1,
    )

    private fun review(analysis: AnalysisUi, onMove: (Int) -> Unit = {}, onRetry: () -> Unit = {}, detail: Boolean? = false, onDetail: (Boolean) -> Unit = {}) =
        show { ReviewScreen(match, analysis, detail, emptyList(), {}, onMove, onDetail, {}, {}, onRetry) { ClipPlaceholder() } }

    @Test fun pastTheLastCardTheReviewNamesTheCardsThatWereSkipped() {
        val moves = mutableListOf<Int>()
        val deck = ReviewDeck(listOf(card(1, null), card(2, "HOME"), card(3, "AWAY")), 2, 3)
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, cursor = 3), onMove = { moves += it })

        compose.onNodeWithText(text(R.string.review_end_open_winners, 1)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_empty_title)))
        // The skipped rally is the one the score stops at, so one button leads there and no second one to the same card.
        assertEquals(false, shown(text(R.string.review_go_open)))
        compose.onNodeWithText(text(R.string.action_go_to_rally, 1)).performClick()
        assertEquals("back to the first open card", listOf(-3), moves)
    }

    private fun typeCard(sequence: Int, answer: String?) = card(sequence, answer).copy(id = "t$sequence", questionType = ReviewCard.TERMINAL_ACTION, scope = "DETAIL")
    private fun atTheEnd(vararg cards: ReviewCard) = AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(cards.toList(), cards.count { !it.open }, cards.size), cursor = cards.size)

    @Test fun aRallyThePersonIsNotSureOfIsNoDecidedRallyAndTheEndLeadsToIt() {
        val moves = mutableListOf<Int>()
        review(atTheEnd(card(1, "HOME"), card(2, ReviewCard.UNSURE), card(3, null), card(4, "AWAY")), onMove = { moves += it })

        assertEquals("the server stops the score there, so nothing is said to be complete", false, shown(text(R.string.review_empty_body)))
        compose.onNodeWithText(text(R.string.review_end_stop, 2)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_unsure_winners, 1)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_unsure_winners_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_open_winners, 1)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_open_winners_body)).assertIsDisplayed()
        // The rally that stops the score is not the skipped one, so each has its button.
        compose.onNodeWithText(text(R.string.action_go_to_rally, 2)).performClick()
        compose.onNodeWithText(text(R.string.review_go_open)).performClick()
        assertEquals(listOf(-3, -2), moves)
    }

    @Test fun anOpenDetailQuestionIsNotSaidToCostTheReportItsRally() {
        val moves = mutableListOf<Int>()
        review(atTheEnd(card(1, "HOME"), typeCard(1, null), card(2, "AWAY"), typeCard(2, ReviewCard.UNSURE)), onMove = { moves += it }, detail = true)

        compose.onNodeWithText(text(R.string.review_end_open_details, 1)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_open_details_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_unsure_types, 1)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_unsure_types_body)).assertIsDisplayed()
        // Both rallies have their winner. Nothing stops the score, and no sentence says that the report leaves a rally out.
        listOf(R.string.review_end_open_winners_body, R.string.review_end_unsure_winners_body).forEach { assertEquals(false, shown(text(it))) }
        assertEquals(false, shown("Set skor"))
        compose.onNodeWithText(text(R.string.review_go_open)).performClick()
        assertEquals("to the open question about the type of rally 1", listOf(-3), moves)
    }

    /** The sentence that stands in one card with [title]: a count and what the report does with it belong together. */
    private fun assertUnder(title: String, body: Int) = compose.onNodeWithText(title).onSiblings().filter(hasText(text(body))).assertCountEquals(1)

    @Test fun everyKindOfUndecidedCardHasItsOwnCountAndItsOwnSentence() {
        val moves = mutableListOf<Int>()
        val cards = arrayOf(
            card(1, "HOME"), typeCard(1, "ATTACK"), scorerCard(1, ReviewCard.UNKNOWN_PLAYER),
            card(2, "HOME"), typeCard(2, null), card(3, "HOME"), typeCard(3, null), card(4, "AWAY"), typeCard(4, null), card(5, "AWAY"), typeCard(5, null), card(6, "HOME"), typeCard(6, null),
            card(7, "HOME"), typeCard(7, ReviewCard.UNSURE), card(8, "HOME"), typeCard(8, ReviewCard.UNSURE), card(9, "HOME"), typeCard(9, ReviewCard.UNSURE), card(10, "HOME"), typeCard(10, ReviewCard.UNSURE),
            card(11, ReviewCard.UNSURE), card(12, ReviewCard.UNSURE), card(13, null), card(14, null), card(15, null),
        )
        review(atTheEnd(*cards), onMove = { moves += it }, detail = true)

        assertUnder(text(R.string.review_end_open_winners, 3), R.string.review_end_open_winners_body)
        assertUnder(text(R.string.review_end_unsure_winners, 2), R.string.review_end_unsure_winners_body)
        assertUnder(text(R.string.review_end_open_details, 5), R.string.review_end_open_details_body)
        assertUnder(text(R.string.review_end_unsure_types, 4), R.string.review_end_unsure_types_body)
        assertUnder(text(R.string.review_end_unknown_players, 1), R.string.review_end_unknown_players_body)
        // The rally by its number on the list, and not by a count or by the place of its card.
        compose.onNodeWithText(text(R.string.review_end_stop, 11)).assertExists()
        compose.onNodeWithText(text(R.string.action_go_to_rally, 11)).performClick()
        // The two kinds that are answered hold no open card. Their rows lead to the first one of each.
        compose.onNodeWithText(text(R.string.action_go_to_rally, 7)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.action_go_to_rally, 1)).performScrollTo().performClick()
        assertEquals(listOf("c11", "t7", "s1"), moves.map { cards[cards.size + it].id })
    }

    private fun scorerCard(sequence: Int, answer: String?) = card(sequence, answer).copy(id = "s$sequence", questionType = ReviewCard.SCORER, scope = "DETAIL")

    @Test fun aReviewWhoseOnlyGapIsAnUnknownPlayerSaysSoBesideThatEveryRallyIsDecided() {
        // The report names the same number: its points without a player are the ones this row counts.
        val moves = mutableListOf<Int>()
        review(atTheEnd(card(1, "HOME"), typeCard(1, "ACE"), scorerCard(1, ReviewCard.UNKNOWN_PLAYER)), onMove = { moves += it }, detail = true)
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_unknown_players, 1)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_go_to_rally, 1)).performScrollTo().performClick()
        assertEquals(listOf(-1), moves)
    }

    @Test fun theChoiceOfTheQuestionsExplainsEachAnswerUnderItsOwnName() {
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(card(1, null)), 0, 1)), detail = null)
        compose.onNode(hasClickAction() and hasText(text(R.string.review_ask_winner)) and hasText(text(R.string.review_ask_winner_body))).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.review_ask_details)) and hasText(text(R.string.review_ask_details_body))).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_ask_note, text(R.string.review_details_switch))).assertIsDisplayed()
    }

    @Test fun cardsThatDidNotLoadAtTheEndAreNotCalledDecidedAndCanBeAskedForAgain() {
        var retries = 0
        var ui by mutableStateOf(atTheEnd(card(1, "HOME")).copy(cardReads = CardReads(asked = 2, settled = 2, failed = true), reviewProblem = ReviewProblem.LOAD_FAILED))
        show { ReviewScreen(match, ui, true, emptyList(), {}, {}, {}, {}, {}, { retries++ }) { ClipPlaceholder() } }
        compose.onNodeWithText(text(R.string.review_load_failed)).assertIsDisplayed()
        listOf(R.string.review_empty_title, R.string.review_empty_body).forEach { assertEquals(false, shown(text(it))) }
        compose.onNodeWithText(text(R.string.review_end_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1, retries)

        // While the app asks again it still knows nothing more, and the button does not send a second request.
        ui = ui.copy(cardReads = CardReads(asked = 3, settled = 2, failed = true), reviewProblem = null)
        compose.onNodeWithText(text(R.string.review_loading)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_empty_title)))
        compose.onNodeWithText(text(R.string.action_retry)).assertIsNotEnabled()

        ui = ui.copy(cardReads = CardReads(asked = 3, settled = 3))
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.action_retry)))
    }

    @Test fun theEndCallsNothingDecidedWhileTheFirstNewCardsAreOnTheirWay() {
        // Nothing has failed. The person comes back to the end, and the server may hold a question the phone has not seen.
        var ui by mutableStateOf(atTheEnd(card(1, "HOME")).copy(cardReads = CardReads(asked = 2, settled = 1)))
        show { ReviewScreen(match, ui, true, emptyList(), {}, {}, {}, {}, {}) { ClipPlaceholder() } }
        compose.onNodeWithText(text(R.string.review_loading)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_end_title)).assertIsDisplayed()
        listOf(R.string.review_empty_title, R.string.review_empty_body).forEach { assertEquals(false, shown(text(it))) }
        ui = ui.copy(cardReads = CardReads(asked = 2, settled = 2))
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_loading)))
    }

    @Test fun aCardThatIsGoneIsNamedOnTheCardAfterItAndAtTheEnd() {
        var ui by mutableStateOf(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(card(1, null)), 0, 1), reviewProblem = ReviewProblem.CARD_GONE))
        show { ReviewScreen(match, ui, false, emptyList(), {}, {}, {}, {}, {}) { ClipPlaceholder() } }
        compose.onNodeWithText(text(R.string.review_card_gone)).performScrollTo().assertIsDisplayed()
        ui = atTheEnd(card(1, "HOME")).copy(reviewProblem = ReviewProblem.CARD_GONE)
        compose.onNodeWithText(text(R.string.review_card_gone)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
    }

    @Test fun theSwitchForTheDetailQuestionsAlsoStandsAtTheEndOfTheReview() {
        val chosen = mutableListOf<Boolean>()
        review(atTheEnd(card(1, "HOME")), onDetail = { chosen += it })
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_details_switch)).assertIsDisplayed().performClick()
        assertEquals(listOf(true), chosen)
    }

    @Test fun beforeTheFirstCardTheReviewAsksOnceWhatToAskAndShowsNoClip() {
        val chosen = mutableListOf<Boolean>()
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(card(1, null)), 0, 1)), detail = null, onDetail = { chosen += it })

        compose.onNodeWithText(text(R.string.review_ask_title)).assertIsDisplayed()
        // The clip would load behind the question, and a skip would leave a card nobody saw.
        assertEquals(0, compose.onAllNodesWithContentDescription(text(R.string.review_clip_description)).fetchSemanticsNodes().size)
        assertEquals(false, shown(text(R.string.review_skip)))
        compose.onNodeWithText(text(R.string.review_ask_winner)).performClick()
        compose.onNodeWithText(text(R.string.review_ask_details)).performClick()
        assertEquals(listOf(false, true), chosen)
    }

    @Test fun aReviewWithNoCardToShowDoesNotAskWhatToAsk() {
        review(atTheEnd(card(1, "HOME")), detail = null)
        assertEquals(false, shown(text(R.string.review_ask_title)))
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
    }

    @Test fun theSwitchWaitsWhileAnAnswerIsOnItsWay() {
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(card(1, null)), 0, 1), saving = true))
        compose.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().assertIsNotEnabled()
    }

    @Test fun pastTheLastCardTheReviewSaysEverythingIsDecidedOnlyWhenItIs() {
        val deck = ReviewDeck(listOf(card(1, "HOME"), card(2, "AWAY")), 2, 2)
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.COMPLETE), deck, cursor = 2))
        compose.onNodeWithText(text(R.string.review_empty_title)).assertIsDisplayed()
    }

    @Test fun cardsThatDidNotLoadAreNotCalledAnUnsavedDecisionAndCanBeAskedForAgain() {
        var retries = 0
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), reviewProblem = ReviewProblem.LOAD_FAILED), onRetry = { retries++ })
        compose.onNodeWithText(text(R.string.review_load_failed)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_save_failed)))
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1, retries)
    }

    @Test fun aReviewWithoutAJobSaysSoInsteadOfLoadingForever() {
        review(AnalysisUi("m1", JobLoad.NO_JOB))
        compose.onNodeWithText(text(R.string.review_no_job)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.review_loading)))
    }

    private val actionCard = ReviewCard(
        "c1", "r1", 1, ReviewCard.TERMINAL_ACTION, "DETAIL", 1_000, 5_000, null,
        listOf("ATTACK", "BLOCK", "ACE", "OPPONENT_ERROR", "UNSURE"), "OPEN", null, 1,
    )
    private val definitions = listOf(R.string.define_attack, R.string.define_block, R.string.define_ace, R.string.define_error)

    @Test fun theQuestionAboutThePointTypeOpensTheDefinitionsOfTheFourTypes() {
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(actionCard), 0, 1)), detail = true)
        assertEquals(false, shown(text(R.string.define_ace)))
        compose.onNodeWithContentDescription(text(R.string.definitions_open)).performClick()
        definitions.forEach { compose.onNodeWithText(text(it)).assertIsDisplayed() }
        // A dialog is its own window, so the screenshot run can not reach it; this run keeps its picture.
        compose.onNode(isDialog()).captureRoboImage("build/outputs/roborazzi/08_dogrulama_sayi_turleri.png")
        compose.onNodeWithText(text(R.string.action_ok)).performClick()
        assertEquals(false, shown(text(R.string.define_ace)))
    }

    @Test fun theQuestionAboutTheWinnerHasNoDefinitionsButton() {
        review(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), ReviewDeck(listOf(card(1, null)), 0, 1)))
        assertEquals(0, compose.onAllNodesWithContentDescription(text(R.string.definitions_open)).fetchSemanticsNodes().size)
    }

    private fun report(scoreStatus: String) = MatchReport(
        "j1", "motion-baseline", "BASELINE", mock = false, verificationStatus = "PARTIALLY_VERIFIED",
        ralliesProposed = 40, ralliesVerified = 30, ralliesRejected = 0, ralliesUnresolved = 0, ralliesOpen = 10,
        scoreStatus = scoreStatus, matches = listOf(part(SetScore(1, 25, 21, true))),
        ralliesMayBeMissing = scoreStatus == "PARTIAL",
        home = TeamStats(StatValue(28, "PARTIAL"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN")),
        away = TeamStats(StatValue(25, "PARTIAL"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN")),
        players = emptyList(), unattributedHome = 28, unattributedAway = 25, coverage = listOf(Coverage("RALLY_WINNER", 40, 30)),
    )

    private fun counted(points: Int) = TeamStats(
        StatValue(points, StatValue.MEASURED), StatValue(0, StatValue.MEASURED), StatValue(0, StatValue.MEASURED), StatValue(0, StatValue.MEASURED), StatValue(0, StatValue.MEASURED))

    /** Two matches, 3-0 to home and 0-3 to away, then one set that finishes no match. Every number is invented. */
    private val twoMatches = report("MEASURED").copy(
        verificationStatus = "VERIFIED", ralliesMayBeMissing = false,
        home = counted(161), away = counted(147), players = listOf(PlayerLine(true, 7, 20, 20, 0, 0), PlayerLine(false, 9, 6, 6, 0, 0)),
        unattributedHome = 141, unattributedAway = 141,
        matches = listOf(
            part(SetScore(1, 25, 20, true), SetScore(2, 25, 18, true), SetScore(3, 25, 10, true), kind = MatchPart.MATCH, winner = "HOME")
                .copy(home = counted(75), away = counted(48), players = listOf(PlayerLine(true, 7, 20, 20, 0, 0)), unattributedHome = 55, unattributedAway = 48),
            part(SetScore(1, 18, 25, true), SetScore(2, 20, 25, true), SetScore(3, 23, 25, true), number = 2, kind = MatchPart.MATCH, winner = "AWAY")
                .copy(home = counted(61), away = counted(75), players = listOf(PlayerLine(false, 9, 6, 6, 0, 0)), unattributedHome = 61, unattributedAway = 69),
            part(SetScore(1, 25, 24, false), number = 3, kind = MatchPart.AFTER_MATCH)
                .copy(home = counted(25), away = counted(24), unattributedHome = 25, unattributedAway = 24),
        ),
    )

    /** Home wins two matches and away one, then the count stops in a fourth part. Every number is invented. */
    private val stoppedAfterThreeMatches = report("PARTIAL").copy(
        matches = listOf(
            part(SetScore(1, 25, 20, true), SetScore(2, 25, 18, true), SetScore(3, 25, 10, true), kind = MatchPart.MATCH, winner = "HOME"),
            part(SetScore(1, 18, 25, true), SetScore(2, 20, 25, true), SetScore(3, 23, 25, true), number = 2, kind = MatchPart.MATCH, winner = "AWAY"),
            part(SetScore(1, 25, 21, true), SetScore(2, 25, 19, true), SetScore(3, 25, 17, true), number = 3, kind = MatchPart.MATCH, winner = "HOME"),
            part(SetScore(1, 25, 22, true), SetScore(2, 24, 23, false), number = 4, kind = MatchPart.STOPPED),
        ),
    )

    @Test fun whileTheScoreIsALowerBoundEachPartCarriesThePlusAndTheStoppedPartKeepsItsName() {
        show { ReportScreen(match, ReportLoad.READY, stoppedAfterThreeMatches, {}, {}, {}, {}, {}) }
        // Each side keeps its own count of matches won.
        compose.onNodeWithText("2+ - 1+").assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.report_matches_spoken, "A Takımı: en az 2", "B Takımı: en az 1")).assertIsDisplayed()
        // The sets won of every part are a lower bound as well, and a screen reader says so.
        assertEquals(2, compose.onAllNodesWithText("3+ - 0+").fetchSemanticsNodes().size)
        compose.onNodeWithText("0+ - 3+").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1+ - 0+").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.report_sets_won, "A Takımı: en az 1", "B Takımı: en az 0")).assertIsDisplayed()
        // The part the count stopped in may still become a match: it is never named an after-match part.
        compose.onAllNodesWithText(text(R.string.part_stopped)).filter(isHeading()).onFirst().performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.part_after_match)))
        compose.onNodeWithText(text(R.string.report_part_stopped_note)).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.report_part_after_match_note)))
        // The open set is spoken as open, not only marked with a sign.
        val spoken = text(R.string.rallies_set_header, 1) + ". A Takımı: 25, B Takımı: 22. " + text(R.string.report_set_open, 2) + ". A Takımı: 24, B Takımı: 23"
        compose.onNodeWithContentDescription(spoken).performScrollTo().assertIsDisplayed()
    }

    @Test fun onAConfirmedListOnlyThePartTheCountStoppedInCarriesThePlus() {
        // The list is confirmed and the count stopped in the fourth part: the three matches before it are final.
        show { ReportScreen(match, ReportLoad.READY, stoppedAfterThreeMatches.copy(ralliesMayBeMissing = false, listConfirmed = true), {}, {}, {}, {}, {}) }
        assertEquals(2, compose.onAllNodesWithText("3 - 0").fetchSemanticsNodes().size)
        compose.onNodeWithText("0 - 3").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("1+ - 0+").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.report_sets_won, "A Takımı: en az 1", "B Takımı: en az 0")).assertIsDisplayed()
        // A final score of a part says whose it is as well, and no lower bound.
        assertEquals(2, compose.onAllNodesWithContentDescription(text(R.string.report_sets_won, "A Takımı: 3", "B Takımı: 0")).fetchSemanticsNodes().size)
        // The stopped part may still become a match, so the matches won are a lower bound as well.
        compose.onNodeWithText("2+ - 1+").performScrollTo().assertIsDisplayed()
    }

    @Test fun aVideoOfSeveralMatchesShowsTheMatchesWonAndEachMatchWithItsSets() {
        show { ReportScreen(match, ReportLoad.READY, twoMatches, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("1 - 1").assertIsDisplayed()
        // A measured count is final: no part carries the plus.
        compose.onNodeWithText("3 - 0").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("0 - 3").performScrollTo().assertIsDisplayed()
        assertFalse(shown("+ -"))
        compose.onNodeWithText(text(R.string.report_matches_won)).assertIsDisplayed()
        // The sets of each part stand on the matches card, not in the header.
        compose.onNodeWithText(text(R.string.report_part_sets, "25-20, 25-18, 25-10")).performScrollTo().assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("25-20").fetchSemanticsNodes().size)
        // Each name stands once as the heading of its row, and once more as a choice of the statistics below.
        listOf(text(R.string.part_match, 1), text(R.string.part_match, 2), text(R.string.part_after_match)).forEach {
            compose.onAllNodesWithText(it).filter(isHeading()).onFirst().performScrollTo().assertIsDisplayed()
            assertEquals(2, compose.onAllNodesWithText(it).fetchSemanticsNodes().size)
        }
        compose.onNodeWithText(text(R.string.report_part_sets, "25-24…")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.report_set_open, 1) + ". A Takımı: 25, B Takımı: 24").assertIsDisplayed()
        // A set that ended says whose points are whose as well.
        val ended = listOf(18 to 25, 20 to 25, 23 to 25).mapIndexed { index, (home, away) -> text(R.string.rallies_set_header, index + 1) + ". A Takımı: $home, B Takımı: $away" }.joinToString(". ")
        compose.onNodeWithContentDescription(ended).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.report_part_after_match_note)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theSetScoreIsReadAloudWithTheNamesOfTheTeams() {
        var shownReport by mutableStateOf(report("PARTIAL").copy(matches = listOf(part(SetScore(1, 25, 21, true), SetScore(2, 7, 9, false)))))
        show { ReportScreen(match, ReportLoad.READY, shownReport, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("1+ - 0+").assertIsDisplayed()
        compose.onNodeWithContentDescription("Set skoru. A Takımı: en az 1, B Takımı: en az 0").assertIsDisplayed()
        compose.onNodeWithContentDescription("1. set. A Takımı: 25, B Takımı: 21").assertIsDisplayed()
        compose.onNodeWithContentDescription("2. set sürüyor. A Takımı: 7, B Takımı: 9").assertIsDisplayed()

        shownReport = report("MEASURED")
        compose.onNodeWithText("1 - 0").assertIsDisplayed()
        compose.onNodeWithContentDescription("Set skoru. A Takımı: 1, B Takımı: 0").assertIsDisplayed()
    }

    /** A row of two numbers under the names of the teams: one stop for a screen reader, which hears the label, then home, then away. */
    private fun assertTeams(label: String, home: String, away: String) {
        val row = compose.onNode(hasText(label) and hasContentDescription(home) and hasContentDescription(away)).performScrollTo().assertIsDisplayed().fetchSemanticsNode()
        assertEquals(listOf(home, away), row.config[SemanticsProperties.ContentDescription])
        assertEquals("the label comes before the numbers", label, row.config[SemanticsProperties.Text].first().text)
    }

    @Test fun theTeamStatisticsSayWhoseNumbersTheyAreOnTheScreenAndAloud() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(home = TeamStats(StatValue(28, "PARTIAL"), StatValue(11, "MEASURED"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"))), {}, {}, {}, {}, {}) }
        // Once beside the score and once above the numbers of the card.
        listOf(match.homeTeam, match.awayTeam).forEach { assertEquals(2, compose.onAllNodesWithText(it).fetchSemanticsNodes().size) }
        assertTeams(text(R.string.report_points), "A Takımı: en az 28", "B Takımı: en az 25")
        // A number that is missing is said to be missing, and is no 0.
        assertTeams(text(R.string.report_attack_points), "A Takımı: 11", "B Takımı: " + text(R.string.value_not_measured))
    }

    @Test fun theMatchesOfAVideoStandUnderTheNamesOfTheTeams() {
        show { ReportScreen(match, ReportLoad.READY, twoMatches, {}, {}, {}, {}, {}) }
        val names = compose.onNodeWithText("A Takımı - B Takımı").performScrollTo().assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(names.bottom <= compose.onNodeWithText("3 - 0").fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithContentDescription(text(R.string.report_sets_won, "A Takımı: 0", "B Takımı: 3")).assertExists()
    }

    @Test fun theTeamStatisticsFollowThePartTheUserChooses() {
        show { ReportScreen(match, ReportLoad.READY, twoMatches, {}, {}, {}, {}, {}) }
        // The whole video first: its totals, not a match's.
        compose.onNodeWithText("161").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("147").performScrollTo().assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("61").fetchSemanticsNodes().size)
        compose.onAllNodesWithText(text(R.string.part_match, 2)).filter(hasClickAction()).onFirst().performScrollTo().performClick()
        compose.onNodeWithText("61").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("75").performScrollTo().assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("161").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("147").fetchSemanticsNodes().size)
    }

    @Test fun theMissingDetailsOfTheVideoAreNotCountedUnderTheNumbersOfOneMatch() {
        val report = twoMatches.copy(ralliesVerified = 40, coverage = listOf(Coverage("RALLY_WINNER", 40, 40), Coverage("TERMINAL_ACTION", 40, 12), Coverage("SCORER", 36, 5)))
        val missing = text(R.string.report_details_missing, 28, 31)
        show { ReportScreen(match, ReportLoad.READY, report, {}, {}, {}, {}, {}, detail = true) }
        compose.onNodeWithText(missing).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.report_details_way)).performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.part_match, 2)).filter(hasClickAction()).onFirst().performScrollTo().performClick()
        assertFalse(shown(missing))
        assertFalse("\"these questions\" are the ones the counts above it name", shown(text(R.string.report_details_way)))
        // The switch and the way to the review are for the whole video, so they stay.
        compose.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_go_review)).performScrollTo().assertIsDisplayed()
    }

    @Test fun aRecountThatDropsTheChosenPartShowsTheWholeVideoAgain() {
        var shownReport by mutableStateOf(twoMatches)
        show { ReportScreen(match, ReportLoad.READY, shownReport, {}, {}, {}, {}, {}) }
        compose.onAllNodesWithText(text(R.string.part_after_match)).filter(hasClickAction()).onFirst().performScrollTo().performClick()
        compose.onNodeWithText("24").performScrollTo().assertIsDisplayed()
        // The new count has two parts: the third choice is gone, and the choice and the numbers return to the whole video.
        shownReport = twoMatches.copy(matches = twoMatches.matches.take(2))
        compose.waitForIdle()
        compose.onNodeWithText("161").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.report_scope_video)).filter(hasClickAction()).onFirst().assertIsSelected()
        assertFalse(shown(text(R.string.part_after_match)))
    }

    @Test fun eachSideOfAPartKeepsItsOwnPointsWithoutAPlayer() {
        show { PlayersScreen(match, twoMatches, emptyList(), emptyList()) {} }
        compose.onAllNodesWithText(text(R.string.part_match, 2)).filter(hasClickAction()).onFirst().performClick()
        compose.onNodeWithText(text(R.string.players_unattributed)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("61").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(match.awayTeam).performClick()
        compose.onNodeWithText("69").performScrollTo().assertIsDisplayed()
        assertFalse(shown("61"))
    }

    @Test fun aReportTheAppCanNotReadSaysTheServerIsOutdatedAndOffersNoRetry() {
        show { ReportScreen(match, ReportLoad.OUTDATED, null, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_outdated_server)).assertIsDisplayed()
        assertFalse(shown(text(R.string.action_retry)))
        assertFalse(shown(text(R.string.report_unavailable_title)))
    }

    @Test fun thePlayersOfAReportTheAppCanNotReadSayTheServerIsOutdated() {
        show { PlayersScreen(match, null, emptyList(), emptyList(), load = ReportLoad.OUTDATED) {} }
        compose.onNodeWithText(text(R.string.report_outdated_server)).assertIsDisplayed()
        assertFalse(shown(text(R.string.action_retry)))
    }

    @Test fun aSinglePartKeepsTheSetsInTheHeaderAndNeedsNoChoice() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}) }
        assertFalse(shown(text(R.string.report_matches_won)))
        assertFalse(shown(text(R.string.report_scope_label)))
        assertFalse(shown(text(R.string.report_matches)))
    }

    @Test fun thePlayersTableFollowsThePartTheUserChooses() {
        show { PlayersScreen(match, twoMatches, emptyList(), emptyList()) {} }
        compose.onNodeWithText(text(R.string.review_jersey, 7)).assertIsDisplayed()
        compose.onAllNodesWithText(text(R.string.part_match, 2)).filter(hasClickAction()).onFirst().performClick()
        // Match 2 holds no home player: only the away player of match 2 scored a jersey point.
        assertFalse(shown(text(R.string.review_jersey, 7)))
        compose.onAllNodesWithText(text(R.string.part_match, 1)).filter(hasClickAction()).onFirst().performClick()
        compose.onNodeWithText(text(R.string.review_jersey, 7)).assertIsDisplayed()
    }

    @Test fun setsWonCarryThePlusSignWhileTheyAreALowerBound() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}) }
        compose.onNodeWithText("1+ - 0+").assertIsDisplayed()
    }

    @Test fun measuredSetsWonCarryNoPlusSign() {
        show { ReportScreen(match, ReportLoad.READY, report("MEASURED"), {}, {}, {}, {}, {}) }
        compose.onNodeWithText("1 - 0").assertIsDisplayed()
    }

    @Test fun everyReportCardThatShowsDemoNumbersCarriesItsOwnDemoMark() {
        var mock by mutableStateOf(true)
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(mock = mock), {}, {}, {}, {}, {}) }
        // The team numbers and the coverage counts: a picture of either card alone still says DEMO.
        assertEquals(2, compose.onAllNodesWithText(text(R.string.status_demo)).fetchSemanticsNodes().size)
        mock = false
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText(text(R.string.status_demo)).fetchSemanticsNodes().size)
    }

    @Test fun theReportSaysWhatWouldTakeThePlusSignsAwayAndForADemoThatNothingWill() {
        var mock by mutableStateOf(false)
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(mock = mock), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_may_miss)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.report_may_miss_demo)))
        // Invented intervals can not be confirmed, so a demo report must not promise that confirming helps.
        mock = true
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.report_may_miss_demo)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.report_may_miss)))
    }

    @Test fun aConfirmedListIsNamedOnTheReportAndTheWarningAboutMissingRalliesIsGone() {
        show { ReportScreen(match, ReportLoad.READY, report("MEASURED").copy(listConfirmed = true), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_list_confirmed)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.report_may_miss)))
    }

    @Test fun aConfirmedListMakesThePointsExactAndLeavesThePlusOnTheCountsThatStillWaitForAnAnswer() {
        // The list is confirmed, so every point is counted. Only some points have a type yet.
        val confirmed = report("MEASURED").copy(
            listConfirmed = true,
            home = TeamStats(StatValue(28, "MEASURED"), StatValue(11, "PARTIAL"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN")),
            away = TeamStats(StatValue(25, "MEASURED"), StatValue(9, "PARTIAL"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN"), StatValue(null, "UNKNOWN")),
        )
        show { ReportScreen(match, ReportLoad.READY, confirmed, {}, {}, {}, {}, {}) }
        compose.onNodeWithText("28").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("25").assertIsDisplayed()
        compose.onNodeWithText("11+").assertIsDisplayed()
        compose.onNodeWithText("9+").assertIsDisplayed()
        // The report promised exactly that before the confirmation: the set score and the row of the points.
        assertTrue(text(R.string.report_may_miss).contains(text(R.string.report_points)))
    }

    /** 30 of 40 rallies have a winner. 12 points have a type, 4 of them errors of the opponent, and 5 have a player. */
    private val withoutDetails = report("PARTIAL").copy(
        coverage = listOf(Coverage("RALLY_WINNER", 40, 30), Coverage("TERMINAL_ACTION", 40, 12), Coverage("SCORER", 36, 5)),
    )

    @Test fun theReportSaysWhichDetailsNobodyChoseAndCarriesTheSwitchThatAsksForThem() {
        var asked by mutableStateOf(false)
        var reviews = 0
        show { ReportScreen(match, ReportLoad.READY, withoutDetails, { reviews++ }, {}, {}, {}, {}, detail = asked, onDetail = { asked = it }) }
        compose.onNodeWithText(text(R.string.report_details_missing, 18, 21)).performScrollTo().assertIsDisplayed()
        listOf(R.string.action_go_review, R.string.report_details_way).forEach { assertEquals("the way to the questions waits for the switch", false, shown(text(it))) }
        compose.onNodeWithText(text(R.string.review_details_switch)).performScrollTo().performClick()
        assertTrue(asked)
        // Some of these points may have the answer "not sure". The review holds no open question for them, so the card names the other way too.
        compose.onNodeWithText(text(R.string.report_details_way)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_go_review)).performScrollTo().performClick()
        assertEquals(1, reviews)
    }

    @Test fun aReportWithEveryTypeButNotEveryPlayerNamesOnlyThePlayers() {
        val report = withoutDetails.copy(coverage = listOf(Coverage("RALLY_WINNER", 40, 30), Coverage("TERMINAL_ACTION", 40, 30), Coverage("SCORER", 36, 5)))
        show { ReportScreen(match, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_players_missing, 21)).performScrollTo().assertIsDisplayed()
    }

    @Test fun aReportThatMissesNoDetailHasNoSwitchForThem() {
        val report = withoutDetails.copy(coverage = listOf(Coverage("RALLY_WINNER", 40, 30), Coverage("TERMINAL_ACTION", 40, 30), Coverage("SCORER", 36, 26)))
        show { ReportScreen(match, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        assertEquals(false, shown(text(R.string.review_details_switch)))
    }

    @Test fun theNoticeThatTheScoreStopsLeadsToTheRallyItNames() {
        var stops = 0
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(scoreStoppedAtRally = 14), {}, {}, {}, {}, {}, onOpenStop = { stops++ }) }
        compose.onNodeWithText(text(R.string.report_score_stopped, 14)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_go_to_rally, 14)).performClick()
        assertEquals(1, stops)
    }

    @Test fun whenOnlyTheConfirmationIsMissingTheListStandsNextToTheSentenceThatAsksForIt() {
        var lists = 0
        var shownReport by mutableStateOf(report("PARTIAL").copy(ralliesOpen = 0))
        show { ReportScreen(match, ReportLoad.READY, shownReport, {}, {}, {}, {}, {}, onOpenRallies = { lists++ }) }
        compose.onNodeWithText(text(R.string.report_open_rallies)).assertIsDisplayed().performClick()
        assertEquals(1, lists)
        // The list refuses its confirmation while a rally has no winner, and always for the invented rallies of a demo.
        listOf(shownReport.copy(ralliesOpen = 1), shownReport.copy(ralliesUnresolved = 1), shownReport.copy(mock = true), shownReport.copy(ralliesMayBeMissing = false, listConfirmed = true)).forEach {
            shownReport = it
            compose.waitForIdle()
            assertEquals(false, shown(text(R.string.report_open_rallies)))
        }
    }

    @Test fun theReportNamesTheUsersCorrectionsAsASourceOfItsIntervalsOnlyWhenThereAreSome() {
        var corrections by mutableStateOf(0)
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(corrections = corrections, ralliesUserCreated = corrections), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_source, "motion-baseline", "BASELINE")).performScrollTo().assertIsDisplayed()
        corrections = 2
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.report_source_corrected, "motion-baseline", "BASELINE")).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.report_source, "motion-baseline", "BASELINE")))
        compose.onNodeWithText(text(R.string.report_rallies_user)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theReportTellsTheSizeOfTheListApartFromWhatTheAnalyzerProposed() {
        // The analyzer proposed 41 rallies. After merges and additions the list holds 37 intervals.
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(ralliesProposed = 41, ralliesTotal = 37), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_rallies_listed)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("37").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.report_rallies_total)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("41").performScrollTo().assertIsDisplayed()
    }

    @Test fun theStatusScreenCountsWhatTheServerProposedAndNotWhatTheUserMade() {
        // The list holds five rallies, and the user added one of them.
        status(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW).copy(rallies = 5, proposed = 4)))
        compose.onNodeWithText(text(R.string.stage_rallies_done, 4)).performScrollTo().assertIsDisplayed()
    }

    private fun failed(code: String, canAdd: Boolean = true) = AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.FAILED, code).copy(rallies = 0, proposed = null, canAddRallies = canAdd))

    /** The top of a button that stands below the form. */
    private fun topOf(line: String) = compose.onNodeWithText(line).getUnclippedBoundsInRoot().top
    private fun top(label: Int) = compose.onNodeWithText(text(label)).assertIsDisplayed().getUnclippedBoundsInRoot().top

    @Test fun anAnalysisThatFoundNothingLeadsThePersonToTheirOwnList() {
        var analysis by mutableStateOf(failed("NO_RALLIES_FOUND"))
        var marks = 0
        var retries = 0
        show { StatusScreen(match, null, analysis, null, {}, {}, {}, { retries++ }, {}, {}, {}, onMark = { marks++ }) }
        val mark = text(R.string.analysis_failed_mark_help, text(R.string.mark_open))
        val retry = text(R.string.analysis_failed_retry_help, text(R.string.action_retry))
        compose.onNodeWithText(text(R.string.analysis_failed_no_rallies)).assertIsDisplayed()
        compose.onNodeWithText("$mark $retry").performScrollTo().assertIsDisplayed()
        assertTrue("the same analysis of the same file is not the main way on", top(R.string.mark_open) < top(R.string.action_retry))
        compose.onNodeWithText(text(R.string.mark_open)).performClick()
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1 to 1, marks to retries)

        // The analyzer broke off: another run can end better, so it stays the main button.
        analysis = failed("ANALYZER_ERROR")
        compose.waitForIdle()
        compose.onNodeWithText("$retry $mark").performScrollTo().assertIsDisplayed()
        assertTrue(top(R.string.action_retry) < top(R.string.mark_open))
    }

    @Test fun aServerThatTakesNoRallyGetsNoButtonForIt() {
        show { StatusScreen(match, null, failed("VIDEO_UNREADABLE", canAdd = false), null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        assertFalse(shown(text(R.string.mark_open)))
        assertFalse("nothing explains a button that is not there", shown(text(R.string.analysis_failed_retry_help, text(R.string.action_retry))))
    }

    @Test fun aListAPersonMadeIsCalledNoProposalOfTheServer() {
        var state by mutableStateOf(AnalysisSummary.NEEDS_REVIEW)
        show { StatusScreen(match.copy(marking = Marking(finished = true)), null, AnalysisUi("m1", JobLoad.READY, job(state, "NO_RALLIES_FOUND").copy(proposed = null)), null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }
        compose.onNodeWithText(text(R.string.analysis_by_hand_body)).assertIsDisplayed()
        listOf(AnalysisSummary.NEEDS_REVIEW, AnalysisSummary.COMPLETE).forEach {
            state = it
            compose.waitForIdle()
            compose.onNodeWithText(text(R.string.stage_rallies_by_hand, 3)).performScrollTo().assertIsDisplayed()
            listOf(text(R.string.analysis_failed_title), text(R.string.analysis_review_body), text(R.string.stage_rallies_done, 3), text(R.string.stage_rallies_done, 0)).forEach { wrong -> assertFalse(wrong, shown(wrong)) }
        }
    }

    @Test fun theReportOfAListAPersonMadeNamesNoAnalyzerAndNoNumberOfIt() {
        show {
            ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(ralliesProposed = null, ralliesTotal = 37, ralliesUserCreated = 37, corrections = 40, failureCode = "NO_RALLIES_FOUND"), {}, {}, {}, {}, {})
        }
        compose.onNodeWithText(text(R.string.report_may_miss)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.report_source_by_hand)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.report_rallies_user)).performScrollTo().assertIsDisplayed()
        assertFalse("a number nobody has is not shown", shown(text(R.string.report_rallies_total)))
        listOf("null", text(R.string.report_source_corrected, "motion-baseline", "BASELINE"), text(R.string.analysis_failed_title)).forEach { assertFalse(it, compose.onAllNodesWithText(it).fetchSemanticsNodes().isNotEmpty()) }
    }

    @Test fun noEditorOpensFromACardWhileACorrectionIsOnItsWay() {
        val deck = ReviewDeck(listOf(card(1, null)), 0, 1)
        var correcting by mutableStateOf(true)
        show {
            ReviewScreen(match, AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, correcting = correcting), false, emptyList(), {}, {}, {}, {}, {}) { ClipPlaceholder() }
        }
        compose.onNodeWithText(text(R.string.review_fix_rally)).assertIsNotEnabled()
        correcting = false
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.review_fix_rally)).assertIsEnabled()
    }

    // ----- Who scored -----

    private fun scorer(sequence: Int, answer: String?) = card(sequence, answer).copy(
        id = "s$sequence", questionType = ReviewCard.SCORER, scope = "DETAIL", options = (1..99).map { ReviewCard.jersey(it) } + ReviewCard.UNKNOWN_PLAYER,
    )

    /** The question who scored rally 2, which the away team won, after an answer for rally 1. */
    private fun whoScored(roster: List<Player>, earlier: String? = null, answer: String? = null, onAnswer: (String) -> Unit = {}) {
        val deck = ReviewDeck(listOf(card(1, "AWAY"), scorer(1, earlier), card(2, "AWAY"), scorer(2, answer)), 3, 4)
        show { ReviewScreen(match, AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, cursor = 3), true, roster, onAnswer, {}, {}, {}, {}) { ClipPlaceholder() } }
    }

    @Test fun aTypedNumberIsSentOnlyWhenAPersonSavesIt() {
        val answers = mutableListOf<String>()
        whoScored(emptyList()) { answers += it }
        compose.onNodeWithText(match.awayTeam).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.review_type_jersey)).performClick()
        compose.onNodeWithText(text(R.string.action_save)).assertIsNotEnabled()
        // The keyboard's own button answers nothing either while no number is there.
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNode(hasSetTextAction()).performTextInput("0")
        compose.onNodeWithText(text(R.string.action_save)).assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("31")
        assertEquals("a number alone is no answer", emptyList<String>(), answers)
        // The person who does not know the player after all needs no way back.
        compose.onNodeWithText(text(R.string.review_unknown_player)).assertIsDisplayed().assertIsEnabled()
        compose.onNodeWithText(text(R.string.action_save)).performClick()
        assertEquals(listOf("JERSEY:31"), answers)
    }

    @Test fun aTypedNumberOfTheRosterNamesThePlayerBeforeItIsSaved() {
        val answers = mutableListOf<String>()
        whoScored(listOf(Player("p1", "Deniz", 7), Player("p2", "", 9)), earlier = "JERSEY:7") { answers += it }
        val named = text(R.string.review_jersey_named, 7, "Deniz")
        assertEquals("the number typed for rally 1 is the player of the roster", 1, compose.onAllNodesWithText(named).fetchSemanticsNodes().size)
        assertEquals(false, shown(text(R.string.review_jersey, 7)))
        assertEquals("with numbers on offer the note has nothing to explain", false, shown(text(R.string.review_type_note)))
        compose.onNodeWithText(text(R.string.review_type_jersey)).performClick()
        compose.onNode(hasSetTextAction()).performTextInput("7")
        assertEquals("the answer below and the line under the field", 2, compose.onAllNodesWithText(named, substring = true).fetchSemanticsNodes().size)
        compose.onNodeWithText(text(R.string.action_save)).performClick()
        assertEquals(listOf("JERSEY:7"), answers)
    }

    @Test fun theAnswerWithoutAPlayerIsOneTapInFrontOfALongRoster() {
        val answers = mutableListOf<String>()
        whoScored(List(14) { Player("p$it", "Oyuncu $it", it + 1) }) { answers += it }
        compose.onNodeWithText(text(R.string.review_unknown_player)).assertIsDisplayed().performClick()
        assertEquals(listOf("UNKNOWN_PLAYER"), answers)
        // Two numbers stand in one row, and an answer further down leaves the clip where it is.
        val left = compose.onNodeWithText(text(R.string.review_jersey_named, 1, "Oyuncu 0")).fetchSemanticsNode().positionInRoot
        val right = compose.onNodeWithText(text(R.string.review_jersey_named, 2, "Oyuncu 1")).fetchSemanticsNode().positionInRoot
        assertEquals(left.y, right.y, 0.5f)
        assertTrue(left.x < right.x)
        compose.onNodeWithText(text(R.string.review_jersey_named, 14, "Oyuncu 13")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.review_clip_description)).assertIsDisplayed()
    }

    @Test fun aCardStartsAtItsQuestionAfterAnAnswerFromTheEndOfALongRoster() {
        val roster = List(14) { Player("p$it", "Oyuncu $it", it + 1) }
        val deck = ReviewDeck(listOf(card(1, "AWAY"), scorer(1, null), card(2, "AWAY"), scorer(2, null)), 2, 4)
        var cursor by mutableStateOf(1)
        show { ReviewScreen(match, AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, cursor = cursor), true, roster, {}, {}, {}, {}, {}) { ClipPlaceholder() } }
        compose.onNodeWithText(text(R.string.review_jersey_named, 14, "Oyuncu 13")).performScrollTo()
        compose.onNodeWithText(text(R.string.review_question_scorer)).assertIsNotDisplayed()
        cursor = 3
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.review_question_scorer)).assertIsDisplayed()
    }

    @Test fun aNumberThatWasChosenIsMarkedWithoutARoster() {
        whoScored(emptyList(), answer = "JERSEY:44")
        compose.onNodeWithText(text(R.string.review_jersey, 44)).performScrollTo().assertIsSelected()
        compose.onNodeWithText(text(R.string.review_unknown_player)).assertIsNotSelected()
    }

    @Test fun theReportLeadsToTheRallyList() {
        var opened = 0
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}, onOpenRallies = { opened++ }) }
        compose.onNodeWithText(text(R.string.rallies_title)).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test fun everyReviewCardLeadsToTheEditorOfItsRallyAndTheEndOfTheReviewLeadsToTheList() {
        val fixed = mutableListOf<String>()
        var lists = 0
        var cursor by mutableStateOf(0)
        val deck = ReviewDeck(listOf(card(1, "HOME"), card(2, "AWAY")), 2, 2)
        show {
            ReviewScreen(
                match, AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.COMPLETE), deck, cursor = cursor), false, emptyList(), {}, {}, {}, {}, {},
                onFixRally = { fixed += it.rallyId }, onOpenRallies = { lists++ },
            ) { ClipPlaceholder() }
        }
        compose.onNodeWithText(text(R.string.review_fix_rally)).performClick()
        assertEquals("the rally of the card on screen", listOf("r1"), fixed)
        // Past the last card every rally has an answer, and the list is where a missed rally is added.
        cursor = 2
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.rallies_title)).performClick()
        assertEquals(1, lists)
    }

    @Test fun theReportOpensTheSameDefinitionsForTheNumbersItCounts() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.definitions_title)).performScrollTo().performClick()
        definitions.forEach { compose.onNodeWithText(text(it)).assertIsDisplayed() }
    }

    @Test fun playersWithoutAReportShowLoadingAndNotAnEmptyTable() {
        show { PlayersScreen(match, null, emptyList(), emptyList(), load = ReportLoad.LOADING) {} }
        compose.onNodeWithText(text(R.string.report_loading)).assertIsDisplayed()
        assertEquals(false, shown(text(R.string.players_empty)))
    }

    @Test fun playersWhoseReportDidNotLoadOfferARetry() {
        var retries = 0
        show { PlayersScreen(match, null, emptyList(), emptyList(), load = ReportLoad.UNREACHABLE, onRetry = { retries++ }) {} }
        compose.onNodeWithText(text(R.string.report_load_failed)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1, retries)
    }

    private fun status(analysis: AnalysisUi, removalFailure: RemovalFailure? = null) =
        show { StatusScreen(match, null, analysis, removalFailure, {}, {}, {}, {}, {}, {}, {}) }

    @Test fun aFailedRemovalNamesItsOwnCause() {
        val sentences = mapOf(
            RemovalFailure.UNCONFIRMED to R.string.removal_unconfirmed,
            RemovalFailure.VERIFYING to R.string.removal_verifying,
            RemovalFailure.REFUSED to R.string.removal_refused,
        )
        var shownFailure by mutableStateOf<RemovalFailure?>(null)
        show { StatusScreen(match, null, AnalysisUi("m1", JobLoad.NO_JOB), shownFailure, {}, {}, {}, {}, {}, {}, {}) }
        sentences.values.forEach { assertEquals(false, shown(text(it))) }
        sentences.forEach { (failure, sentence) ->
            shownFailure = failure
            compose.onNodeWithText(text(sentence)).performScrollTo().assertIsDisplayed()
            (sentences.values - sentence).forEach { assertEquals(false, shown(text(it))) }
        }
    }

    @Test fun aCancelledJobIsNotShownAsAnErrorAndNoServerCodeReachesTheScreen() {
        status(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.CANCELLED)))
        compose.onNodeWithText(text(R.string.analysis_cancelled_title)).assertIsDisplayed()
        assertEquals(false, shown("CANCELLED"))
        assertEquals(false, shown(text(R.string.analysis_failed_title)))
    }

    @Test fun aFailedJobIsExplainedInWordsWithoutItsCode() {
        status(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.FAILED, failure = "JOB_TIMEOUT")))
        compose.onNodeWithText(text(R.string.analysis_failed_timeout)).assertIsDisplayed()
        assertEquals(false, shown("JOB_TIMEOUT"))
    }

    @Test fun aVideoTheServerLostIsNamedOnTheStatusScreen() {
        status(AnalysisUi("m1", JobLoad.VIDEO_MISSING))
        compose.onNodeWithText(text(R.string.analysis_video_missing_title)).assertIsDisplayed()
    }

    @Test fun aRecordingInUseHasNoDeleteButton() {
        val used = RecordingFile("kayit-1.mp4", "/files/recordings/kayit-1.mp4", 10)
        val free = RecordingFile("kayit-2.mp4", "/files/recordings/kayit-2.mp4", 10)
        val state = AppUiState(draft = Draft(homeTeam = "A", video = video.copy(location = used.path)), recordings = listOf(used, free))
        show { ProfileScreen(state, "0.4.2", {}, {}, {}, { true }) }
        // No upload has begun, so the text names the setup and the way to be rid of it.
        compose.onNodeWithText(text(R.string.recording_in_setup)).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.recordings_in_use)))
        assertEquals(0, compose.onAllNodesWithContentDescription(text(R.string.recording_delete_description, used.name)).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription(text(R.string.recording_delete_description, free.name)).fetchSemanticsNodes().size)
    }

    private val gigabyte = 1_000_000_000L
    private fun file(number: Int) = RecordingFile("kayit-$number.mp4", "/files/recordings/kayit-$number.mp4", 3 * gigabyte, endedAtMs = 1_796_000_000_000)
    private fun offered(id: Int) = compose.onAllNodes(hasText(text(id)) and hasClickAction()).fetchSemanticsNodes().size

    @Test fun aRecordingSaysWhoUsesItAndOnlyAFreeOneStartsAMatch() {
        val upload = match.copy(localId = "u", video = video.copy(location = file(1).path), check = null)
        val played = match.copy(video = video.copy(location = file(2).path))
        var home by mutableStateOf(AppUiState(matches = listOf(upload, played), recordings = listOf(file(1), file(2)), recordingLengths = mapOf(file(1).path to 5_400_000, file(2).path to 5_400_000)))
        val used = mutableListOf<String>()
        val copied = mutableListOf<String>()
        show { ProfileScreen(home, "0.10.2", {}, {}, {}, { true }, recordings = RecordingActions(onUse = { used += it }, onSaveCopy = { copied += it; true })) }
        compose.onNodeWithText(text(R.string.recordings_in_use)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.recording_of_match, "A Takımı - B Takımı")).performScrollTo().assertIsDisplayed()
        assertEquals("both have their match", 0, offered(R.string.action_use_recording))
        assertEquals("a copy is there for every recording", 2, offered(R.string.action_save_copy))
        // The person knows the evening, and the file name says nothing to them: it stands below, small.
        fun height(of: String) = compose.onAllNodesWithText(of).onFirst().let { it.performScrollTo(); it.getUnclippedBoundsInRoot() }
        val facts = height(formatMoment(1_796_000_000_000) + " · 1 sa 30 dk · " + formatBytes(3 * gigabyte))
        val name = height("kayit-1.mp4")
        assertTrue("the row starts with when it was filmed, how long it is and how large", facts.bottom <= name.top)
        assertTrue("$facts is larger than $name", facts.height > name.height)
        assertTrue("no other app sees these files, and the person hears it", shown(text(R.string.recordings_private)))

        home = home.copy(recordings = listOf(file(3)), recordingLengths = mapOf(file(3).path to 5_400_000), earlyEnds = mapOf("kayit-3.mp4" to EarlyEnd.SPACE))
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.check_early_space)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_use_recording)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.action_save_copy)).performScrollTo().performClick()
        assertEquals(listOf(file(3).path), used)
        assertEquals(listOf(file(3).path), copied)
    }

    @Test fun aRecordingThePhoneCanNotReadOnlyGoes() {
        var home by mutableStateOf(AppUiState(recordings = listOf(file(1))))
        show { ProfileScreen(home, "0.10.2", {}, {}, {}, { true }) }
        compose.onNodeWithText(text(R.string.recording_reading)).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.action_use_recording)))
        home = home.copy(recordingLengths = mapOf(file(1).path to null))
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.recording_unreadable) + " " + text(R.string.recording_unreadable_free)).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.recording_reading)))
        assertEquals(false, shown(text(R.string.action_use_recording)))
        assertEquals("a copy of it would look like a match", false, shown(text(R.string.action_save_copy)))
        assertEquals("no length is no length of zero", false, shown("0 sn"))
        assertEquals(1, compose.onAllNodesWithContentDescription(text(R.string.recording_delete_description, "kayit-1.mp4")).fetchSemanticsNodes().size)

        // The recording of a match has its match already, whatever this phone reads.
        home = home.copy(matches = listOf(match.copy(video = video.copy(location = file(1).path))))
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.recording_unreadable)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.recording_of_match, "A Takımı - B Takımı")).performScrollTo().assertIsDisplayed()
    }

    @Test fun aSetupThatHoldsAVideoAsksBeforeARecordingTakesItsPlace() {
        val used = mutableListOf<String>()
        val state = AppUiState(draft = Draft(homeTeam = "A", video = video.copy(fileName = "galeri.mp4")), recordings = listOf(file(1)), recordingLengths = mapOf(file(1).path to 5_400_000))
        show { ProfileScreen(state, "0.10.2", {}, {}, {}, { true }, recordings = RecordingActions(onUse = { used += it })) }
        repeat(2) { round ->
            compose.onNodeWithText(text(R.string.action_use_recording)).performScrollTo().performClick()
            compose.onNodeWithText(text(R.string.recording_replace_title)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.recording_replace_body, "galeri.mp4")).assertIsDisplayed()
            compose.onNodeWithText(text(if (round == 0) R.string.action_give_up else R.string.action_replace_recording)).performClick()
            assertEquals(false, shown(text(R.string.recording_replace_title)))
            assertEquals(round, used.size)
        }
    }

    @Test fun aCopySaysHowFarItIsAndHowItEnded() {
        val copy = RecordingCopy("kayit-1.mp4", 3 * gigabyte, copiedBytes = 3 * gigabyte * 42 / 100)
        var home by mutableStateOf(AppUiState(recordings = listOf(file(1), file(2)), recordingLengths = mapOf(file(1).path to 5_400_000, file(2).path to 5_400_000), recordingCopy = copy))
        var stops = 0
        show { ProfileScreen(home, "0.10.2", {}, {}, {}, { true }, recordings = RecordingActions(onStopCopy = { stops++ })) }
        compose.onNodeWithText(text(R.string.copy_running, 42)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.copy_running_note)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_stop_copy)).performScrollTo().performClick()
        assertEquals(1, stops)
        // The other recording waits for its turn, and the one that is read stays on the phone.
        compose.onNodeWithText(text(R.string.action_save_copy)).performScrollTo().assertIsNotEnabled()
        assertEquals(0, compose.onAllNodesWithContentDescription(text(R.string.recording_delete_description, "kayit-1.mp4")).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithContentDescription(text(R.string.recording_delete_description, "kayit-2.mp4")).fetchSemanticsNodes().size)

        val gone = " " + text(R.string.copy_half_gone)
        val left = " " + text(R.string.copy_half_left)
        mapOf(
            CopyResult(CopyEnd.DONE) to text(R.string.copy_done),
            CopyResult(CopyEnd.STOPPED, HalfFile.GONE) to text(R.string.copy_stopped) + gone,
            CopyResult(CopyEnd.NO_SPACE) to text(R.string.copy_no_space, "3,3\u00A0GB"),
            CopyResult(CopyEnd.FAILED) to text(R.string.copy_failed),
            CopyResult(CopyEnd.FAILED, HalfFile.LEFT) to text(R.string.copy_failed) + left,
            CopyResult(CopyEnd.INTERRUPTED, HalfFile.GONE) to text(R.string.copy_interrupted) + gone,
        ).forEach { (result, words) ->
            home = home.copy(recordingCopy = copy.copy(result = result))
            compose.waitForIdle()
            compose.onNodeWithText(words).performScrollTo().assertIsDisplayed()
            assertEquals("the next copy can start", 2, compose.onAllNodesWithText(text(R.string.action_save_copy)).fetchSemanticsNodes().size)
        }
    }

    @Test fun aPhoneWithoutASaveDialogSaysSo() {
        val state = AppUiState(recordings = listOf(file(1)), recordingLengths = mapOf(file(1).path to 5_400_000))
        show { ProfileScreen(state, "0.10.2", {}, {}, {}, { true }, recordings = RecordingActions(onSaveCopy = { false })) }
        compose.onNodeWithText(text(R.string.action_save_copy)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.copy_no_dialog)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theQuestionBeforeADeletionNamesTheMatchWhoseClipsThenComeFromTheServer() {
        val played = match.copy(video = video.copy(location = file(1).path))
        var home by mutableStateOf(AppUiState(matches = listOf(played), recordings = listOf(file(1))))
        val deleted = mutableListOf<String>()
        show { ProfileScreen(home, "0.10.2", {}, {}, { deleted += it }, { true }) }
        val delete = compose.onNodeWithContentDescription(text(R.string.recording_delete_description, "kayit-1.mp4"))
        delete.performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.recording_delete_body, "kayit-1.mp4") + " " + text(R.string.recording_delete_match, "A Takımı - B Takımı")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_give_up)).performClick()
        // The server holds no video it has not accepted, so it can show no clip of this match.
        home = home.copy(matches = listOf(played.copy(check = played.check!!.copy(status = VideoCheck.QUARANTINED))))
        compose.waitForIdle()
        delete.performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.recording_delete_body, "kayit-1.mp4")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_give_up)).performClick()
        home = home.copy(matches = emptyList())
        compose.waitForIdle()
        delete.performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.recording_delete_body, "kayit-1.mp4")).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_delete)).performClick()
        assertEquals(listOf(file(1).path), deleted)
    }

    @Test fun homeDeletesAnUnfinishedSetupAfterAQuestionThatSaysWhereTheVideoStays() {
        var home by mutableStateOf(AppUiState(draft = Draft(homeTeam = "A", video = video)))
        var opened = 0
        var discarded = 0
        show { HomeScreen(home, { opened++ }, {}, {}, {}, {}, onDiscardDraft = { discarded++ }) }
        fun ask() = compose.onNodeWithText(text(R.string.action_discard_draft)).performScrollTo().performClick()
        ask()
        compose.onNodeWithText(text(R.string.home_draft_delete_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.home_draft_delete_body) + " " + text(R.string.home_draft_delete_recording)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_give_up)).performClick()
        assertEquals(0, discarded)
        home = home.copy(draft = Draft(homeTeam = "A", video = video.copy(source = VideoSource.GALLERY)))
        compose.waitForIdle()
        ask()
        compose.onNodeWithText(text(R.string.home_draft_delete_body) + " " + text(R.string.home_draft_delete_gallery)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_give_up)).performClick()
        home = home.copy(draft = Draft(homeTeam = "A"))
        compose.waitForIdle()
        ask()
        compose.onNodeWithText(text(R.string.home_draft_delete_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_delete)).performClick()
        assertEquals(1, discarded)
        assertEquals("the button does not open the setup under it", 0, opened)
    }

    @Test fun aRecordingThatIsTooLargeOffersItsCopy() {
        var shownVideo by mutableStateOf(video.copy(sizeBytes = MAX_VIDEO_BYTES + 1))
        var copy by mutableStateOf<RecordingCopy?>(null)
        var asked = 0
        show {
            VideoCheckScreen(shownVideo, rightsAccepted = true, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {}, onSaveCopy = { asked++; true }, copy = copy)
        }
        compose.onNodeWithText(text(R.string.check_block_size)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.check_block_copy)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_save_copy)).performScrollTo().performClick()
        assertEquals(1, asked)
        // Another recording is being copied: this one waits, and the screen shows no progress that is not its own.
        copy = RecordingCopy("kayit-9.mp4", 3 * gigabyte)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.action_save_copy)).performScrollTo().assertIsNotEnabled()
        assertEquals(false, shown(text(R.string.copy_running, 0)))
        copy = RecordingCopy(video.fileName, 3 * gigabyte)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.copy_running, 0)).performScrollTo().assertIsDisplayed()

        // The gallery's own videos are open to every app, and a video within the limit has nothing to be shortened for.
        listOf(shownVideo.copy(source = VideoSource.GALLERY), video).forEach {
            shownVideo = it
            compose.waitForIdle()
            assertEquals(false, shown(text(R.string.action_save_copy)))
        }
    }

    @Test fun theProfileSaysWhoSeesTheVideoHowLongTheServerKeepsItAndHowItIsDeleted() {
        show { ProfileScreen(AppUiState(), "0.4.2", {}, {}, {}, { true }) }
        listOf(
            R.string.privacy_accounts, R.string.privacy_matches, R.string.privacy_phone_accounts, R.string.privacy_session,
            R.string.privacy_retention, R.string.privacy_delete, R.string.privacy_faces,
        ).forEach {
            compose.onNodeWithText(text(it)).performScrollTo().assertIsDisplayed()
        }
    }

    /**
     * Besides the name and the password digest, the server keeps when and how the
     * account opened, when the password last changed, and a digest per session and per phone that
     * logged in, each with its times (backend db.py). The card names them all and claims no "only".
     * A deletion removes the user row, and its sessions and phones go with it (backend test_auth).
     */
    @Test fun thePrivacyCardNamesWhatTheServerKeepsForAnAccountAndThatADeletionRemovesAllOfIt() {
        show { ProfileScreen(AppUiState(), "0.4.2", {}, {}, {}, { true }) }
        listOf(
            "Sunucu hesabın için kullanıcı adını, görünen adını ve şifrenin özetini saklar. " +
                "Sunucu hesabın ne zaman ve nasıl açıldığını ve şifrenin son değiştiği zamanı da kaydeder. " +
                "Her oturum ve giriş yaptığın her telefon için sunucu bir anahtar özetini ve kullanım zamanlarını saklar. " +
                "Uygulama e-posta adresini ve telefon numaranı sormaz.",
            "Sen maçı silince sunucu o maçın videosunu, analiz sonuçlarını, verdiğin kararları, yaptığın düzeltmeleri ve maç bilgilerini siler. " +
                "Telefonundaki video dosyası kalır. Sen hesabını silince sunucu hesabın için sakladığı bütün bilgileri siler.",
        ).forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        assertFalse(shown("yalnızca kullanıcı adını"))
    }

    @Test fun theProfileOpensTheMailAppForFeedbackAndNamesTheAddressWhenThereIsNone() {
        var opened = 0
        var mailApp = true
        show { ProfileScreen(AppUiState(), "0.4.2", {}, {}, {}, { opened++; mailApp }) }
        compose.onNodeWithText(text(R.string.feedback_address, FEEDBACK_ADDRESS)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_send_feedback)).performScrollTo().performClick()
        assertEquals(1, opened)
        assertEquals(0, compose.onAllNodesWithText(text(R.string.feedback_no_mail_app)).fetchSemanticsNodes().size)
        mailApp = false
        compose.onNodeWithText(text(R.string.action_send_feedback)).performScrollTo().performClick()
        assertEquals(2, opened)
        compose.onNodeWithText(text(R.string.feedback_no_mail_app)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theStartButtonOfTheWelcomeScreenCanBeReachedInLandscapeWithLargeText() {
        var started = 0
        RuntimeEnvironment.setQualifiers("+w640dp-h320dp-land")
        RuntimeEnvironment.setFontScale(1.5f)
        try {
            show { WelcomeScreen { started++ } }
            compose.onNodeWithText(text(R.string.action_start)).performScrollTo().assertIsDisplayed().performClick()
            assertEquals(1, started)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("+w411dp-h891dp-port")
        }
    }

    // ----- the match rule (ADR-0115) -----

    @Test fun theNewMatchScreenNamesTheFivbRuleAndContinuesWithoutATouch() {
        var continues = 0
        var opens = 0
        show { MatchCreateScreen(Draft(), "2026-11-14", {}, onContinue = { continues++ }, onBack = {}, onOpenRules = { opens++ }) }
        compose.onNodeWithText(text(R.string.rule_name_fivb)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_detail, 3, 25, 5, 15)).assertIsDisplayed()
        // A standard match needs no touch on the rule.
        compose.onNodeWithText(text(R.string.action_continue)).performClick()
        assertEquals(1 to 0, continues to opens)
    }

    @Test fun aChosenRuleIsNamedOnTheNewMatchScreen() {
        var opens = 0
        show { MatchCreateScreen(Draft(rules = MatchRules(2, 21, 21)), "2026-11-14", {}, onContinue = {}, onBack = {}, onOpenRules = { opens++ }) }
        compose.onNodeWithText(text(R.string.rule_name_custom)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_detail_same, 2, 21)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_card_change)).performClick()
        assertEquals(1, opens)
    }

    @Test fun homeNamesTheRuleAnUnfinishedSetupHolds() {
        var opens = 0
        show { HomeScreen(AppUiState(draft = Draft(rules = MatchRules(2, 21, 15))), { opens++ }, {}, {}, {}, {}) }
        // The big "Yeni Maç" card opens this same setup, so the card of the setup says which rule goes with it.
        compose.onNodeWithText(text(R.string.home_draft_title)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_name_custom)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_detail, 2, 21, 3, 15)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.home_draft_title)).performClick()
        assertEquals(1, opens)
    }

    /**
     * Slice B4: "Takımlarım" counts the teams the server holds. While the list is unread, or its read failed,
     * the row names no count: "Henüz takım yok" would be false for an account with teams. The local rosters count no longer.
     */
    @Test fun homeShowsNoTeamCountUntilTheServerAnswered() {
        fun serverTeam(id: String) = com.voleybolveveleybol.volleystat.model.TeamInfo(
            id, "pool-$id", "Takım $id", "K7Q2", null, null, com.voleybolveveleybol.volleystat.model.TeamRole.MEMBER,
            com.voleybolveveleybol.volleystat.model.Seat.STARTER, null, null, emptyList(),
            com.voleybolveveleybol.volleystat.model.SeatCounts(
                com.voleybolveveleybol.volleystat.model.SeatCount(6, 1, 5, 0), com.voleybolveveleybol.volleystat.model.SeatCount(2, 0, 2, 0),
            ),
            null,
        )
        val local = listOf(com.voleybolveveleybol.volleystat.model.Team("r1", "Yerel Kadro"))
        var home by mutableStateOf(AppUiState(teams = local, serverTeams = com.voleybolveveleybol.volleystat.TeamsUi(loading = true)))
        var opened = 0
        show { HomeScreen(home, {}, {}, {}, { opened++ }, {}) }
        compose.onNodeWithText(text(R.string.home_teams)).performScrollTo().assertIsDisplayed()
        assertFalse("an unread list is no empty one", shown(text(R.string.home_no_teams)))
        assertFalse("the local rosters are no server teams", shown(context.resources.getQuantityString(R.plurals.count_teams, 1, 1)))
        assertFalse("the players row is gone", shown("Oyuncular"))
        home = home.copy(serverTeams = com.voleybolveveleybol.volleystat.TeamsUi(loadProblem = com.voleybolveveleybol.volleystat.data.TeamProblem.Unreachable))
        compose.waitForIdle()
        assertFalse("a failed read is no empty list", shown(text(R.string.home_no_teams)))
        home = home.copy(serverTeams = com.voleybolveveleybol.volleystat.TeamsUi(teams = emptyList()))
        compose.waitForIdle()
        assertTrue(shown(text(R.string.home_no_teams)))
        home = home.copy(serverTeams = com.voleybolveveleybol.volleystat.TeamsUi(teams = listOf(serverTeam("a"), serverTeam("b"))))
        compose.waitForIdle()
        assertTrue(shown(context.resources.getQuantityString(R.plurals.count_teams, 2, 2)))
        compose.onNodeWithText(text(R.string.home_teams)).performClick()
        assertEquals("the row opens the Teams tab", 1, opened)
    }

    // ----- The matches of the account (ADR-0126) -----

    /** Only the server knows what other phones of the account sent, so the app claims an empty account only after its answer. */
    @Test fun homeAndTheMatchesTabCallTheAccountEmptyOnlyAfterTheAnswer() {
        var state by mutableStateOf(AppUiState())
        var home by mutableStateOf(true)
        var retries = 0
        show { if (home) HomeScreen(state, {}, {}, {}, {}, {}) else MatchesScreen(state, {}, {}, onRetry = { retries++ }) }
        val claims = listOf(R.string.home_no_matches, R.string.home_no_reports, R.string.home_guide_title, R.string.matches_empty_body)
        fun claimed() = claims.filter { shown(text(it)) }
        for (unknown in listOf(MatchList.UNREAD, MatchList.FAILED)) {
            home = true
            state = AppUiState(matchList = unknown)
            compose.onNodeWithText(text(R.string.home_matches)).performScrollTo().assertIsDisplayed()
            assertEquals("Home, $unknown", emptyList<Int>(), claimed())
            assertFalse("Home names no failure", shown(text(R.string.matches_load_failed)))
            home = false
            compose.waitForIdle()
            assertEquals("the list, $unknown", emptyList<Int>(), claimed())
            assertEquals(unknown == MatchList.UNREAD, shown(text(R.string.matches_loading)))
            assertEquals(unknown == MatchList.FAILED, shown(text(R.string.matches_load_failed)))
            assertEquals(unknown == MatchList.FAILED, shown(text(R.string.action_retry)))
        }
        compose.onNodeWithText(text(R.string.action_retry)).performClick()
        assertEquals(1, retries)

        state = AppUiState(matchList = MatchList.READ)
        compose.onNodeWithText(text(R.string.matches_empty_body)).assertIsDisplayed()
        home = true
        compose.waitForIdle()
        assertEquals(claims - R.string.matches_empty_body, claimed())

        // A match without a report: whether another phone made one is as unknown as the matches are.
        state = AppUiState(matches = listOf(match), matchList = MatchList.FAILED)
        compose.waitForIdle()
        assertEquals(emptyList<Int>(), claimed())
        state = state.copy(matchList = MatchList.READ)
        compose.waitForIdle()
        assertEquals(listOf(R.string.home_no_reports), claimed())
        // The last known matches stand there without a word about the read that failed.
        home = false
        state = state.copy(matchList = MatchList.FAILED)
        compose.onNodeWithText(match.title).assertIsDisplayed()
        assertFalse(shown(text(R.string.matches_load_failed)))
    }

    private val copy = match.copy(localId = "srv", video = null, session = UploadSession("sha", "srv", null, 0, matchConfirmed = true))

    /** Nothing goes on with these matches from this phone. Each screen says why, names no bytes and offers the deletion alone. */
    @Test fun aMatchWithNothingToGoOnWithSaysWhyAndOffersTheDeletionAlone() {
        val unfinishedCopy = copy.copy(check = null, session = copy.session.copy(uploadId = "up", sentBytes = 400_000_000))
        val emptyCopy = copy.copy(check = null)
        val cases = listOf(
            Triple(unfinishedCopy, R.string.upload_unfinished_title to R.string.no_phone_video_body, R.string.delete_body_server_rest),
            Triple(emptyCopy, R.string.server_video_absent_title to R.string.no_phone_video_body, R.string.delete_body_server_rest),
            Triple(copy.lost(), R.string.match_gone_title to R.string.match_gone_body, R.string.delete_body_record),
            Triple(match.lost(), R.string.match_gone_title to R.string.match_gone_body, R.string.delete_body_local),
        )
        var shownMatch by mutableStateOf(unfinishedCopy)
        var removals = 0
        show { StatusScreen(shownMatch, UploadProgress("other", running = true), AnalysisUi(), null, {}, {}, { removals++ }, {}, {}, {}, {}, onMark = {}) }
        cases.forEachIndexed { number, (of, words, question) ->
            shownMatch = of
            compose.onNodeWithText(text(words.first)).assertIsDisplayed()
            compose.onNodeWithText(text(words.second)).assertIsDisplayed()
            listOf(
                R.string.action_retry, R.string.action_resume, R.string.action_cancel_upload, R.string.action_start_analysis, R.string.mark_open,
                R.string.upload_busy, R.string.stage_upload, R.string.upload_gone,
            ).forEach { assertFalse("case $number: ${text(it)}", shown(text(it))) }
            assertFalse("no part of a video", shown("400"))
            compose.onNode(hasClickAction() and hasText(text(R.string.action_delete_match))).performClick()
            compose.onNodeWithText(text(R.string.delete_title)).assertIsDisplayed()
            compose.onNodeWithText(text(question)).assertIsDisplayed()
            compose.onNode(hasClickAction() and hasText(text(R.string.action_delete)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(number + 1, removals)
        }
    }

    /** The account can lose its access to such a match too. Only the lists ask about it, so their mark stands for the answer. */
    @Test fun theDialogsPromiseNoVideoFileOnAPhoneThatHasNone() {
        var shownMatch by mutableStateOf(copy)
        show { StatusScreen(shownMatch, null, AnalysisUi(shownMatch.localId, JobLoad.READY, job(AnalysisSummary.COMPLETE)), null, {}, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithContentDescription(text(R.string.action_delete_match)).performClick()
        compose.onNodeWithText(text(R.string.delete_body_no_phone_video)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_give_up)) and hasAnyAncestor(isDialog())).performClick()
        shownMatch = copy.copy(check = null, noAccess = true)
        compose.onNodeWithText(text(R.string.match_no_access_title)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_remove_from_phone))).performClick()
        compose.onNodeWithText(text(R.string.remove_from_phone_body_no_video)).assertIsDisplayed()
        assertFalse(shown("video dosyası kalır"))
    }

    /** Marks that wait for a match the server no longer has can go nowhere. The deletion takes them along, and the screen says so. */
    @Test fun aMatchThatIsGoneSaysWhatHappensToTheMarksOnThePhone() {
        val marking = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME")))
        show { StatusScreen(copy.copy(marking = marking).lost(), null, AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }
        compose.onNodeWithText(text(R.string.mark_only_here, 1)).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.mark_resume)))
    }

    /** The fact lives in the match, so the screen says it with the refusal and after the next start of the app, once each time. */
    @Test fun anUploadTheServerNoLongerHasSaysSoAndStartsOverOnlyByATap() {
        val lost = unfinished.lost()
        var upload by mutableStateOf<UploadProgress?>(refused(UploadRefusal.UploadGone, "UPLOAD_NOT_FOUND"))
        var starts = 0
        show { StatusScreen(lost, upload, AnalysisUi(), null, {}, { starts++ }, {}, {}, {}, {}, {}) }
        for (progress in listOf(upload, null, UploadProgress(lost.localId, failure = UploadFailure.SERVER_UNREACHABLE))) {
            upload = progress
            compose.waitForIdle()
            compose.onAllNodesWithText(text(R.string.upload_gone)).assertCountEquals(1)
            assertFalse("the server holds no part of the video", shown("400"))
            compose.onNodeWithText(text(R.string.action_retry)).performClick()
        }
        assertEquals(3, starts)
        upload = UploadProgress(lost.localId, UploadPhase.CONNECTING, running = true)
        compose.waitForIdle()
        assertFalse("the person has decided", shown(text(R.string.upload_gone)))
    }

    @Test fun aRefusedUploadIsForgottenOnceTheServerHasTheVideo() {
        var shownMatch by mutableStateOf(unfinished)
        show { StatusScreen(shownMatch, refused(null, "INTERNAL"), AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}) }
        assertTrue(shown(text(R.string.upload_error_refused)))
        shownMatch = match
        compose.waitForIdle()
        assertFalse(shown(text(R.string.upload_error_refused)))
    }

    @Test fun theListsNameAMatchThatCanNotGoOnAndPutItLast() {
        val gone = match.copy(localId = "gone").lost()
        val started = copy.copy(localId = "started", check = null, session = copy.session.copy(uploadId = "up"))
        val empty = copy.copy(localId = "empty", check = null)
        val lostUpload = unfinished.copy(localId = "lost").lost()
        val waits = unfinished.copy(localId = "waits")
        assertEquals(listOf("waits", "gone", "started", "empty", "lost"), unfinished(listOf(gone, started, empty, lostUpload, waits)).map { it.localId })
        show { MatchesScreen(AppUiState(matches = listOf(gone, started, empty)), {}, {}) }
        listOf(R.string.status_gone, R.string.status_upload_unfinished, R.string.status_no_server_video).forEach { compose.onNodeWithText(text(it)).assertIsDisplayed() }
        assertFalse("no bar over a file this phone does not have", shown("%"))
    }

    @Test fun homeNamesNoRuleForASetupWithTheStandardRule() {
        show { HomeScreen(AppUiState(draft = Draft(name = "Hazırlık Maçı")), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.home_draft_title)).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.rule_card_label)))
        assertEquals(false, shown(text(R.string.rule_name_fivb)))
    }

    @Test fun theLastScreenBeforeTheUploadNamesARuleThatIsNotTheStandardOne() {
        var opens = 0
        show {
            VideoCheckScreen(video, rightsAccepted = false, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {},
                rules = MatchRules(2, 21, 15), onOpenRules = { opens++ })
        }
        compose.onNodeWithText(text(R.string.rule_name_custom)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.rule_detail, 2, 21, 3, 15)).assertIsDisplayed()
        // The rule stands right above the box the user has to tick before the upload can start.
        val rule = compose.onNodeWithText(text(R.string.rule_detail, 2, 21, 3, 15), useUnmergedTree = true).getUnclippedBoundsInRoot()
        val box = compose.onNodeWithText(text(R.string.check_rights), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(rule.bottom <= box.top)
        compose.onNodeWithText(text(R.string.rule_card_change)).performClick()
        assertEquals(1, opens)
    }

    /** The app's camera has no setting for the resolution or the frame rate. Those tips are for a video the person films elsewhere. */
    @Test fun theTipsFollowTheCameraThatFilms() {
        var camera by mutableStateOf(true)
        show { VideoSourceScreen(cameraSelected = camera, reading = false, problem = null, onSelect = {}, onGo = {}, onOpenGuide = {}, onBack = {}) }
        // The tips ask for a large file, so the size of a whole match stands with them.
        val elsewhere = listOf(R.string.source_tip_2, R.string.source_tip_3, R.string.phone_camera_size)
        assertTrue(shown(text(R.string.source_app_camera)))
        elsewhere.forEach { assertEquals(text(it), false, shown(text(it))) }
        camera = false
        compose.waitForIdle()
        assertEquals(false, shown(text(R.string.source_app_camera)))
        elsewhere.forEach { assertTrue(text(it), shown(text(it))) }
    }

    /** Each camera has its own way to lose a match, and the guide names it in the same breath as the camera. */
    @Test fun theGuideNamesWhatCanGoWrongWithEachCamera() {
        show { GuideScreen {} }
        listOf(R.string.guide_app_camera_body to R.string.record_keep_open, R.string.guide_phone_camera_body to R.string.phone_camera_size).forEach { (camera, risk) ->
            compose.onNodeWithText(text(camera) + " " + text(risk)).performScrollTo().assertIsDisplayed()
        }
    }

    /** The words about a file that is too large send the person down to 720p, so the check before the upload has no doubt about such a video. */
    @Test fun aVideoOf720pGetsNoWarning() {
        assertTrue("720p" in text(R.string.phone_camera_size))
        var shownVideo by mutableStateOf(video.copy(width = 1280, height = 720))
        show { VideoCheckScreen(shownVideo, rightsAccepted = false, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {}) }
        assertEquals("720p", false, shown(text(R.string.check_warn_resolution)))
        shownVideo = video.copy(width = 854, height = 480)
        compose.waitForIdle()
        assertTrue("480p", shown(text(R.string.check_warn_resolution)))
    }

    /** The length of a recording that broke off looks like any other. The check screen says it, and the person can go on all the same. */
    @Test fun theCheckScreenSaysThatARecordingEndedEarly() {
        var shownVideo by mutableStateOf(video)
        var starts = 0
        show { VideoCheckScreen(shownVideo, rightsAccepted = true, serverConfigured = true, onRights = {}, onStart = { starts++ }, onChangeVideo = {}, onBack = {}) }
        assertEquals("a whole recording", false, shown(text(R.string.check_early_note)))
        val reasons = mapOf(EarlyEnd.SPACE to R.string.check_early_space, EarlyEnd.SIZE_LIMIT to R.string.check_early_size, EarlyEnd.UNKNOWN to R.string.check_early_unknown)
        reasons.forEach { (end, reason) ->
            shownVideo = video.copy(earlyEnd = end)
            compose.waitForIdle()
            compose.onNodeWithText(text(reason) + " " + text(R.string.check_early_note)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(text(R.string.action_start_upload)).performClick()
        }
        assertEquals("the upload stays possible", 3, starts)
    }

    @Test fun theLastScreenBeforeTheUploadShowsNoRuleForAStandardMatch() {
        show { VideoCheckScreen(video, rightsAccepted = false, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {}) }
        compose.onNodeWithText(text(R.string.check_rights)).performScrollTo().assertIsDisplayed()
        assertEquals(false, shown(text(R.string.rule_card_label)))
    }

    @Test fun onANarrowPhoneWithLargeTextTheDateCardPutsItsActionUnderTheDate() {
        // A 320 dp phone at 1.5x text. Beside the date, the action would leave the date so little room that it breaks.
        var scale by mutableStateOf(1.5f)
        var width by mutableStateOf(320.dp)
        show {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                Box(Modifier.width(width)) { MatchCreateScreen(Draft(), "2026-08-14", {}, onContinue = {}, onBack = {}) }
            }
        }
        fun bounds(label: String) = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
        // The date itself, the last line of the card. The label above it ends higher than an action that
        // stands beside a date broken over three lines, so a comparison with the label passes on both layouts.
        val date = formatDay("2026-08-14")
        val change = text(R.string.match_date_pick)
        assertTrue("the action stands under the date", bounds(change).top >= bounds(date).bottom)

        // A 411 dp phone at normal text has room for both on one line.
        scale = 1f
        width = 411.dp
        compose.waitForIdle()
        assertTrue("with room, the action stands beside the date", bounds(change).left >= bounds(date).right)
    }

    @Test fun theReportNamesTheRuleTheServerCountedWith() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL").copy(rules = MatchRules(2, 21, 15)), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.report_rules, text(R.string.rule_counting, 21, 3, 15))).performScrollTo().assertIsDisplayed()
        // The report says where a match ends and that play after it starts a new match.
        compose.onNodeWithText(text(R.string.rule_match_end)).performScrollTo().assertIsDisplayed()
    }

    @Test fun aReportWithoutARuleLeavesTheRuleLineOut() {
        show { ReportScreen(match, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}) }
        // "Skor kuralı:" with nothing after it would name no rule; the line is left out instead.
        assertEquals(false, shown(text(R.string.report_rules, "").trim()))
        assertEquals(false, shown(text(R.string.rule_match_end)))
    }

    // ----- accounts (slice B2) -----

    private val ali = AccountUser("user-ali", "ali", "Ali Yılmaz")
    private fun field(label: Int) = compose.onNode(hasSetTextAction() and hasText(text(label)))
    private val signedIn = AppUiState(account = AccountUi(user = ali), settings = Settings(welcomeSeen = true, accountSeen = true, legacyHandled = true))

    /** Counts the commits of the autofill service: the password-save sheet appears on a commit. */
    private class CountingAutofill {
        var commits = 0
        val commit: () -> Unit = { commits++ }
    }

    @Test fun theStartScreenOffersAnAccountOrALoginAndNoCodeEntryYet() {
        var created = 0
        var login = 0
        show { StartScreen(onCreateAccount = { created++ }, onLogin = { login++ }, signup = SignupMode.OPEN) }
        compose.onNodeWithText(text(R.string.start_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_create_account)).performClick()
        compose.onNodeWithText(text(R.string.action_login)).performClick()
        assertEquals(1 to 1, created to login)
        // Kod Gir comes with the join screens (slice B6).
        assertFalse(shown("Kod Gir"))
    }

    /** A release build has no server address, so the start screen says what that means and opens no form. */
    @Test fun aStartScreenWithoutAServerSaysSoAndItsButtonsOpenNoForm() {
        var created = 0
        var login = 0
        show { StartScreen(onCreateAccount = { created++ }, onLogin = { login++ }, serverConfigured = false, signup = SignupMode.OPEN) }
        compose.onNodeWithText(text(R.string.server_none)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.start_no_server)).assertIsDisplayed()
        assertFalse("no promise of an account or a login", shown(text(R.string.start_body)))
        assertFalse(shown(text(R.string.start_body_link)))
        assertFalse(shown(text(R.string.start_body_any, text(R.string.action_create_account))))
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsNotEnabled().performClick()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsNotEnabled().performClick()
        assertEquals(0 to 0, created to login)
    }

    @Test fun aStartScreenWithAServerSaysNothingAboutAMissingOne() {
        show { StartScreen(onCreateAccount = {}, onLogin = {}, serverConfigured = true, signup = SignupMode.OPEN) }
        compose.onNodeWithText(text(R.string.start_body)).assertIsDisplayed()
        assertFalse(shown(text(R.string.server_none)))
        assertFalse(shown(text(R.string.start_no_server)))
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsEnabled()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsEnabled()
    }

    // Slice B4: the start screen and the register form follow health's sign-up mode.
    // A text that holds only under one mode shows only after health named that mode.

    @Test fun theStartScreenNamesOpenSignupOnlyAfterTheServerSaidOpen() {
        show { StartScreen(onCreateAccount = {}, onLogin = {}, signup = SignupMode.OPEN) }
        compose.onNodeWithText(text(R.string.start_body)).assertIsDisplayed()
        assertFalse(shown(text(R.string.start_body_link)))
        assertFalse(shown(text(R.string.start_body_any, text(R.string.action_create_account))))
        // Open sign-up sends nobody to the owner for a code.
        assertFalse(shown("kayıt kodu"))
    }

    @Test fun theStartScreenUnderLinkNamesTheSignupCode() {
        show { StartScreen(onCreateAccount = {}, onLogin = {}, signup = SignupMode.LINK) }
        compose.onNodeWithText(text(R.string.start_body_link)).assertIsDisplayed()
        assertFalse(shown(text(R.string.start_body)))
        assertFalse(shown(text(R.string.start_body_any, text(R.string.action_create_account))))
    }

    @Test fun theStartScreenWhileHealthIsUnreadShowsOnlyWhatHoldsUnderBothModes() {
        var created = 0
        show { StartScreen(onCreateAccount = { created++ }, onLogin = {}, signup = null) }
        val any = text(R.string.start_body_any, text(R.string.action_create_account))
        compose.onNodeWithText(any).assertIsDisplayed()
        assertTrue("the text names the button the screen shows", any.contains(text(R.string.action_create_account)))
        assertFalse(shown(text(R.string.start_body)))
        assertFalse(shown(text(R.string.start_body_link)))
        // The buttons work while health is unread: the register form has the layout that holds under both modes.
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsEnabled().performClick()
        assertEquals(1, created)
    }

    @Test fun underOpenTheCodeFieldHidesBehindKayitKodumVarAndAnEmptyFieldSendsNoCode() {
        val sent = mutableListOf<List<String>>()
        show {
            RegisterScreen(
                AccountUi(signup = SignupMode.OPEN), onRegister = { d, u, p, c -> sent += listOf(d, u, p, c) }, onHaveAccount = {}, onBack = {},
                signup = SignupMode.OPEN, initialDisplayName = "Ali Yılmaz", initialPassword = "uzun bir şifre 42",
            )
        }
        assertFalse("the field hides", compose.onAllNodes(hasSetTextAction() and hasText(text(R.string.field_signup_code))).fetchSemanticsNodes().isNotEmpty())
        assertFalse(shown(text(R.string.register_code_hint)))
        assertFalse(shown(text(R.string.register_code_empty_ok)))
        compose.onNodeWithText(text(R.string.privacy_signup_open)).performScrollTo().assertIsDisplayed()
        // An empty, hidden field sends no code: the view model reads a blank code as none.
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsEnabled().performClick()
        assertEquals(listOf(listOf("Ali Yılmaz", "ali.yilmaz", "uzun bir şifre 42", "")), sent)
        // Kayıt Kodum Var reveals the field with B2's hint and the open-only sentence below it.
        compose.onNode(hasClickAction() and hasText(text(R.string.action_have_signup_code))).performScrollTo().performClick()
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.register_code_hint)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.register_code_empty_ok)).performScrollTo().assertIsDisplayed()
        assertFalse("the button leaves once the field is there", shown(text(R.string.action_have_signup_code)))
        // A revealed field left empty still sends no code.
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).performClick()
        assertEquals("", sent.last()[3])
        field(R.string.field_signup_code).performTextInput("abcd-efgh")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).performClick()
        assertEquals("abcd-efgh", sent.last()[3])
    }

    @Test fun underLinkTheCodeFieldShowsAtOnceWithoutTheOpenTexts() {
        show { RegisterScreen(AccountUi(signup = SignupMode.LINK), onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}, signup = SignupMode.LINK) }
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.register_code_hint)).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.action_have_signup_code)))
        assertFalse(shown(text(R.string.register_code_empty_ok)))
        assertFalse(shown(text(R.string.privacy_signup_open)))
    }

    @Test fun whileHealthIsUnreadTheFormHasTheOpenLayoutWithoutAnyOpenOnlyText() {
        var account by mutableStateOf(AccountUi())
        show { RegisterScreen(account, onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}, signup = null) }
        assertFalse("the field hides", compose.onAllNodes(hasSetTextAction() and hasText(text(R.string.field_signup_code))).fetchSemanticsNodes().isNotEmpty())
        assertFalse(shown(text(R.string.privacy_signup_open)))
        compose.onNode(hasClickAction() and hasText(text(R.string.action_have_signup_code))).performScrollTo().performClick()
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.register_code_hint)).performScrollTo().assertIsDisplayed()
        assertFalse("true only under OPEN", shown(text(R.string.register_code_empty_ok)))
        assertFalse(shown(text(R.string.privacy_signup_open)))
        // A wrong code gets the text that holds under both modes, never the one that offers to leave the field empty.
        account = AccountUi(problem = AuthProblem.SignupCodeInvalid)
        compose.onNodeWithText(text(R.string.register_code_invalid)).assertIsDisplayed()
        assertFalse(shown(text(R.string.register_code_invalid_open)))
    }

    @Test fun aWrongCodeUnderOpenOffersToEmptyTheField() {
        show {
            RegisterScreen(
                AccountUi(problem = AuthProblem.SignupCodeInvalid, signup = SignupMode.OPEN), onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {},
                signup = SignupMode.OPEN, initialCode = "ABCD-EFGH-JKMN-PQRS",
            )
        }
        compose.onNodeWithText(text(R.string.register_code_invalid_open)).assertIsDisplayed()
        assertFalse(shown(text(R.string.register_code_invalid)))
        // A form that holds a code shows its field: the user sees what the server refused.
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
    }

    /**
     * The mode can leave LINK under a form that holds a typed code: a debug
     * build switches the server (anotherServer() sets it to null), or a stale health answer says OPEN
     * after a NO_LINK answer set LINK. The field keeps the code in sight, and the form sends only
     * what the user sees.
     */
    @Test fun aFieldThatHoldsACodeStaysInSightWhenTheModeLeavesLink() {
        val sent = mutableListOf<String>()
        var signup by mutableStateOf<SignupMode?>(SignupMode.LINK)
        show {
            RegisterScreen(
                AccountUi(signup = signup), onRegister = { _, _, _, c -> sent += c }, onHaveAccount = {}, onBack = {},
                signup = signup, initialDisplayName = "Ali Yılmaz", initialPassword = "uzun bir şifre 42",
            )
        }
        field(R.string.field_signup_code).performScrollTo().performTextInput("ABCD-EFGH-JKMN-PQRS")
        // LINK to unread (the server switch), back to LINK, then LINK to OPEN (the stale answer). Kayıt Kodum Var was never tapped.
        for (mode in listOf(null, SignupMode.LINK, SignupMode.OPEN)) {
            signup = mode
            field(R.string.field_signup_code).performScrollTo().assertIsDisplayed().assertTextContains("ABCD-EFGH-JKMN-PQRS")
            assertFalse("mode $mode", shown(text(R.string.action_have_signup_code)))
            compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).performClick()
            assertEquals("mode $mode", "ABCD-EFGH-JKMN-PQRS", sent.last())
        }
        assertEquals(3, sent.size)
    }

    @Test fun aRevealedFieldStaysOpenWhenTheScreenIsRebuilt() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent { VolleyStatTheme(dark = false) { RegisterScreen(AccountUi(), onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}, signup = SignupMode.OPEN) } }
        compose.onNode(hasClickAction() and hasText(text(R.string.action_have_signup_code))).performScrollTo().performClick()
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        // B2 keeps the typed code out of the instance state on purpose (Account.kt): only the open field comes back.
        field(R.string.field_signup_code).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.action_have_signup_code)))
    }

    @Test fun theLoginSendsWhatWasTypedOnlyWithBothFieldsAndCommitsTheAutofill() {
        val sent = mutableListOf<Pair<String, String>>()
        val autofill = CountingAutofill()
        show { CompositionLocalProvider(LocalAutofillCommit provides autofill.commit) { LoginScreen(AccountUi(), onLogin = { u, p -> sent += u to p }, onCreateAccount = {}) } }
        compose.onNodeWithText(text(R.string.login_intro)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsNotEnabled()
        field(R.string.field_username).performTextInput("Ali")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsNotEnabled()
        field(R.string.field_password).performTextInput("uzun bir şifre 42")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsEnabled().performClick()
        assertEquals(listOf("Ali" to "uzun bir şifre 42"), sent)
        assertEquals("the save sheet may appear while the request is on its way", 1, autofill.commits)
        // The fields carry the autofill semantics of a login.
        field(R.string.field_username).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Username))
        field(R.string.field_password).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
    }

    @Test fun thePasswordStaysHiddenUntilTheUserAsksToSeeIt() {
        show { LoginScreen(AccountUi(), onLogin = { _, _ -> }, onCreateAccount = {}) }
        // What the field draws: dots while hidden, the typed text once the user asked to see it.
        fun drawn() = field(R.string.field_password).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        field(R.string.field_password).performTextInput("uzun bir şifre 42")
        assertFalse("hidden, the password is not drawn", drawn().contains("uzun"))
        assertEquals(17, drawn().length)
        compose.onNodeWithContentDescription(text(R.string.password_show)).performClick()
        assertEquals("uzun bir şifre 42", drawn())
        compose.onNodeWithContentDescription(text(R.string.password_hide)).performClick()
        assertFalse(drawn().contains("uzun"))
    }

    @Test fun whileTheServerHasNotAnsweredTheLoginWaitsAndTakesNoSecondTap() {
        show { LoginScreen(AccountUi(busy = true), onLogin = { _, _ -> }, onCreateAccount = {}, initialUsername = "ali", initialPassword = "uzun bir şifre 42") }
        compose.onNodeWithText(text(R.string.account_waiting)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsNotEnabled()
    }

    /**
     * After SERVER_BUSY the app already has the server's answer and waits out its
     * Retry-After before it sends again. Every account form says so (`server_busy`) and
     * keeps its buttons off; the ordinary wait for an answer keeps its own text.
     */
    @Test fun whileTheAppWaitsToSendAgainAfterABusyServerEveryAccountFormSaysSo() {
        var which by mutableStateOf(0)
        var account by mutableStateOf(AccountUi(busy = true, retryingAfterBusy = true))
        show {
            when (which) {
                0 -> LoginScreen(account, onLogin = { _, _ -> }, onCreateAccount = {}, initialUsername = "ali", initialPassword = "uzun bir şifre 42")
                1 -> RegisterScreen(account, onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {})
                2 -> PasswordChangeScreen(account.copy(user = ali), { _, _ -> }, onBack = {})
                3 -> DeleteAccountScreen(account.copy(user = ali), holdsUploadedMatches = false, onDelete = {}, onBack = {})
                // The row under Adı Kaydet and the logout dialog show the outcome of their call.
                else -> AccountOutcome(account.copy(user = ali), AccountAction.LOGOUT)
            }
        }
        val first = listOf(R.string.action_login, R.string.action_create_account, R.string.action_change_password, R.string.action_delete_account)
        for (screen in 0..4) {
            which = screen
            account = AccountUi(busy = true, retryingAfterBusy = true)
            compose.onNodeWithText(text(R.string.server_busy)).assertIsDisplayed()
            assertFalse("screen $screen", shown(text(R.string.account_waiting)))
            first.getOrNull(screen)?.let { compose.onNode(hasClickAction() and hasText(text(it))).assertIsNotEnabled() }
            // The next try is on its way: the form waits for its answer again.
            account = AccountUi(busy = true)
            compose.onNodeWithText(text(R.string.account_waiting)).assertIsDisplayed()
            assertFalse("screen $screen", shown(text(R.string.server_busy)))
        }
    }

    @Test fun theLoginNamesAnEndedSessionADeletedAccountAndEveryRefusal() {
        var account by mutableStateOf(AccountUi(sessionEnded = true))
        var created = 0
        show { LoginScreen(account, onLogin = { _, _ -> }, onCreateAccount = { created++ }) }
        compose.onNodeWithText(text(R.string.session_ended)).assertIsDisplayed()
        account = AccountUi(confirmed = AccountChange.DELETED)
        compose.onNodeWithText(text(R.string.account_deleted)).assertIsDisplayed()
        assertFalse(shown(text(R.string.session_ended)))
        listOf(
            AuthProblem.LoginFailed to text(R.string.login_failed),
            AuthProblem.TooManyAttempts(AttemptScope.USER, 30) to text(R.string.login_wait, "30 saniye"),
            AuthProblem.TooManyAttempts(AttemptScope.DEVICE, 120) to text(R.string.login_wait_device, "2 dakika"),
            AuthProblem.TooManyAttempts(AttemptScope.SOURCE, 900) to text(R.string.login_wait_source, "15 dakika"),
            AuthProblem.ServerOutdated to text(R.string.account_server_older),
            AuthProblem.Unreachable to text(R.string.net_no_answer),
            AuthProblem.UnexpectedAnswer to text(R.string.account_unexpected),
            AuthProblem.ServerBusy(1) to text(R.string.server_busy_gave_up, 5),
        ).forEach { (problem, words) ->
            account = AccountUi(problem = problem)
            compose.onNodeWithText(words).assertIsDisplayed()
        }
        compose.onNodeWithText(text(R.string.action_create_account)).performClick()
        assertEquals(1, created)
    }

    @Test fun aBuildWithoutAServerSaysSoAndCanNotLogIn() {
        show { LoginScreen(AccountUi(), onLogin = { _, _ -> }, onCreateAccount = {}, serverConfigured = false, initialUsername = "ali", initialPassword = "uzun bir şifre 42") }
        compose.onNodeWithText(text(R.string.server_none)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).assertIsNotEnabled()
    }

    @Test fun theRegisterFormSuggestsTheUsernameFromTheDisplayNameUntilTheUserChangesIt() {
        show { RegisterScreen(AccountUi(), onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}) }
        compose.onNodeWithText(text(R.string.register_data)).assertIsDisplayed()
        field(R.string.field_display_name).performTextInput("Çağrı Öztürk")
        field(R.string.field_username).assertTextContains("cagri.ozturk")
        compose.onNodeWithText(text(R.string.register_username_suggested)).performScrollTo().assertIsDisplayed()
        // The user's own username stays when the display name changes.
        field(R.string.field_username).performTextReplacement("cagri")
        assertFalse(shown(text(R.string.register_username_suggested)))
        field(R.string.field_display_name).performTextReplacement("Çağrı Ö.")
        field(R.string.field_username).assertTextContains("cagri")
        field(R.string.field_display_name).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.PersonFullName))
        field(R.string.field_username).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewUsername))
        field(R.string.field_password).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
    }

    @Test fun anInvalidUsernameIsNamedAndNotSent() {
        show { RegisterScreen(AccountUi(), onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}, initialDisplayName = "Ali", initialPassword = "uzun bir şifre 42") }
        field(R.string.field_username).performTextReplacement("7ali")
        compose.onNodeWithText(text(R.string.username_invalid)).performScrollTo().assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsNotEnabled()
        // Capitals are fine: the app sends the name lowercased.
        field(R.string.field_username).performTextReplacement("Ali.Veli")
        assertFalse(shown(text(R.string.username_invalid)))
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsEnabled()
    }

    @Test fun theRegisterFormSendsItsFieldsWithTheCodeAndCommitsTheAutofill() {
        val sent = mutableListOf<List<String>>()
        val autofill = CountingAutofill()
        show {
            CompositionLocalProvider(LocalAutofillCommit provides autofill.commit) {
                RegisterScreen(AccountUi(), onRegister = { d, u, p, c -> sent += listOf(d, u, p, c) }, onHaveAccount = {}, onBack = {})
            }
        }
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsNotEnabled()
        field(R.string.field_display_name).performTextInput("İlker Işık")
        field(R.string.field_password).performTextInput("uzun bir şifre 42")
        // The OPEN layout (and the one while health is unread) keeps the field behind Kayıt Kodum Var (slice B4).
        compose.onNode(hasClickAction() and hasText(text(R.string.action_have_signup_code))).performScrollTo().performClick()
        field(R.string.field_signup_code).performScrollTo().performTextInput("abcd-efgh")
        compose.onNodeWithText(text(R.string.register_code_hint)).performScrollTo().assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).assertIsEnabled().performClick()
        assertEquals(listOf(listOf("İlker Işık", "ilker.isik", "uzun bir şifre 42", "abcd-efgh")), sent)
        assertEquals(1, autofill.commits)
    }

    @Test fun aTakenUsernameGetsANewSuggestionOnceAndTheFormSaysWhy() {
        var account by mutableStateOf(AccountUi())
        val sent = mutableListOf<String>()
        show { RegisterScreen(account, onRegister = { _, u, _, _ -> sent += u }, onHaveAccount = {}, onBack = {}, initialDisplayName = "Çağrı Öztürk", initialPassword = "uzun bir şifre 42") }
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_account))).performClick()
        assertEquals(listOf("cagri.ozturk"), sent)
        account = AccountUi(busy = true)
        compose.waitForIdle()
        account = AccountUi(problem = AuthProblem.UsernameTaken)
        compose.onNodeWithText(text(R.string.username_taken)).assertIsDisplayed()
        val field = field(R.string.field_username).fetchSemanticsNode()
        val shownName = field.config[SemanticsProperties.EditableText].text
        assertTrue(shownName, Regex("cagri\\.ozturk[1-9][0-9]").matches(shownName))
        // The display name no longer drives the username, and the screen changes it only once.
        field(R.string.field_display_name).performTextReplacement("Çağrı Ö")
        field(R.string.field_username).assertTextContains(shownName)
    }

    @Test fun everyRefusalOfARegistrationIsShownInWords() {
        var account by mutableStateOf(AccountUi())
        show { RegisterScreen(account, onRegister = { _, _, _, _ -> }, onHaveAccount = {}, onBack = {}) }
        listOf(
            AuthProblem.SignupClosed(SignupClosedReason.NO_LINK) to text(R.string.register_gate),
            AuthProblem.SignupCodeInvalid to text(R.string.register_code_invalid),
            AuthProblem.UsernameInvalid to text(R.string.username_invalid),
            AuthProblem.DisplayNameInvalid to text(R.string.display_name_invalid),
            AuthProblem.PasswordRejected(PasswordRule.TOO_SHORT) to text(R.string.password_too_short),
            AuthProblem.PasswordRejected(PasswordRule.TOO_LONG) to text(R.string.password_too_long),
            AuthProblem.PasswordRejected(PasswordRule.CONTAINS_USERNAME) to text(R.string.password_contains_username),
            AuthProblem.PasswordRejected(PasswordRule.REPETITIVE) to text(R.string.password_repetitive),
            AuthProblem.PasswordRejected(PasswordRule.COMMON) to text(R.string.password_common),
            AuthProblem.TooManyAttempts(AttemptScope.REGISTER_SOURCE, 600) to text(R.string.register_wait_source, "10 dakika"),
            AuthProblem.Refused(422, "VALIDATION_ERROR") to text(R.string.account_refused),
        ).forEach { (problem, words) ->
            account = AccountUi(problem = problem)
            compose.onNodeWithText(words).assertIsDisplayed()
            assertFalse(shown((problem as? AuthProblem.Refused)?.code ?: "VALIDATION_ERROR"))
        }
    }

    @Test fun theOldDataQuestionListsWhatWouldMoveAndMovesIt() {
        val answers = mutableListOf<Boolean>()
        var moving by mutableStateOf(false)
        // The view model marks the answer as on its way the moment it takes it (answerLegacy).
        show {
            LegacyScreen(
                LegacyQuestion(listOf("Hazırlık Maçı", "A Takımı - B Takımı"), teams = 2, recordings = 1, draft = true),
                saveFailed = false, moving = moving, onAnswer = { answers += it; moving = true },
            )
        }
        compose.onNodeWithText(text(R.string.legacy_body)).assertIsDisplayed()
        // Two teams have their rosters, "kadroları".
        listOf("Hazırlık Maçı", "A Takımı - B Takımı", "2 takım ve kadroları", text(R.string.legacy_recordings, 1), text(R.string.legacy_draft), text(R.string.legacy_keep_note))
            .forEach { compose.onNodeWithText(it).performScrollTo().assertIsDisplayed() }
        compose.onNodeWithText(text(R.string.legacy_move)).performClick()
        // One answer: the buttons wait for it to land.
        compose.onNodeWithText(text(R.string.legacy_move)).assertIsNotEnabled()
        compose.onNodeWithText(text(R.string.legacy_keep)).assertIsNotEnabled()
        assertEquals(listOf(true), answers)
    }

    @Test fun theOldDataCanStayWhereItIsAndAFailedMoveCanBeTriedAgain() {
        val answers = mutableListOf<Boolean>()
        var failed by mutableStateOf(false)
        var moving by mutableStateOf(false)
        show { LegacyScreen(LegacyQuestion(emptyList(), teams = 1, recordings = 0, draft = false), saveFailed = failed, moving = moving, onAnswer = { answers += it; moving = true }) }
        // One team has one roster, "kadrosu".
        compose.onNodeWithText("1 takım ve kadrosu").assertIsDisplayed()
        assertFalse(shown("kadroları"))
        assertFalse(shown(text(R.string.legacy_recordings, 0)))
        assertFalse(shown(text(R.string.legacy_draft)))
        // The first failure turns saveFailed on; the second one leaves it on. Each gives the buttons back.
        repeat(2) {
            compose.onNodeWithText(text(R.string.legacy_move)).performClick()
            compose.onNodeWithText(text(R.string.legacy_keep)).assertIsNotEnabled()
            moving = false
            failed = true
            compose.onNodeWithText(text(R.string.store_save_failed)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.legacy_move)).assertIsEnabled()
        }
        compose.onNodeWithText(text(R.string.legacy_keep)).assertIsEnabled().performClick()
        assertEquals(listOf(true, true, false), answers)
    }

    @Test fun theProfileShowsTheAccountAndHasNoLocalNameField() {
        show { ProfileScreen(signedIn, "0.8.0", {}, {}, {}, { true }) }
        compose.onNodeWithText(text(R.string.profile_account)).assertIsDisplayed()
        compose.onNodeWithText("ali").assertIsDisplayed()
        field(R.string.field_display_name).assertTextContains("Ali Yılmaz")
        listOf(R.string.action_change_password, R.string.action_logout, R.string.action_delete_account).forEach {
            compose.onNodeWithText(text(it)).performScrollTo().assertIsDisplayed()
        }
        assertFalse(shown("Adın"))
        assertFalse(shown(text(R.string.password_temporary)))
    }

    @Test fun aNewDisplayNameIsSentAndCalledSavedOnlyAfterTheServerKeptIt() {
        var state by mutableStateOf(signedIn)
        val names = mutableListOf<String>()
        show { ProfileScreen(state, "0.8.0", {}, {}, {}, { true }, account = ProfileAccountActions(onChangeDisplayName = { names += it })) }
        compose.onNodeWithText(text(R.string.action_save_name)).assertIsNotEnabled()
        field(R.string.field_display_name).performTextReplacement("Ali Y.")
        compose.onNodeWithText(text(R.string.action_save_name)).assertIsEnabled().performClick()
        assertEquals(listOf("Ali Y."), names)
        assertFalse(shown(text(R.string.display_name_saved)))
        state = state.copy(account = state.account.copy(problem = AuthProblem.DisplayNameInvalid))
        compose.onNodeWithText(text(R.string.display_name_invalid)).assertIsDisplayed()
        state = state.copy(account = AccountUi(user = ali.copy(displayName = "Ali Y."), confirmed = AccountChange.DISPLAY_NAME))
        compose.onNodeWithText(text(R.string.display_name_saved)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_save_name)).assertIsNotEnabled()
    }

    @Test fun theProfileOpensThePasswordChangeAndSaysWhenTheServerChangedIt() {
        var state by mutableStateOf(signedIn)
        var opened = 0
        show { ProfileScreen(state, "0.8.0", {}, {}, {}, { true }, account = ProfileAccountActions(onOpenPasswordChange = { opened++ })) }
        compose.onNodeWithText(text(R.string.action_change_password)).performScrollTo().performClick()
        assertEquals(1, opened)
        assertFalse(shown(text(R.string.password_changed)))
        state = state.copy(account = AccountUi(user = ali, confirmed = AccountChange.PASSWORD))
        compose.onNodeWithText(text(R.string.password_changed)).performScrollTo().assertIsDisplayed()
    }

    @Test fun thePasswordChangeAsksForBothPasswordsAndNamesWhatTheServerAnswered() {
        var account by mutableStateOf(AccountUi(user = ali))
        val sent = mutableListOf<Pair<String, String>>()
        val autofill = CountingAutofill()
        show { CompositionLocalProvider(LocalAutofillCommit provides autofill.commit) { PasswordChangeScreen(account, { old, new -> sent += old to new }, onBack = {}) } }
        compose.onNodeWithText(text(R.string.password_change_body)).assertIsDisplayed()
        val confirm = compose.onNode(hasClickAction() and hasText(text(R.string.action_change_password)))
        confirm.assertIsNotEnabled()
        field(R.string.field_current_password).performTextInput("eski bir şifre 1")
        field(R.string.field_new_password).performTextInput("yeni bir şifre 2")
        field(R.string.field_current_password).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.Password))
        field(R.string.field_new_password).assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentType, ContentType.NewPassword))
        confirm.assertIsEnabled().performClick()
        assertEquals(listOf("eski bir şifre 1" to "yeni bir şifre 2"), sent)
        // The save sheet waits for the server's word: it may refuse the new password.
        assertEquals(0, autofill.commits)
        account = account.copy(busy = true)
        compose.onNodeWithText(text(R.string.account_waiting)).assertIsDisplayed()
        confirm.assertIsNotEnabled()
        account = account.copy(busy = false, problem = AuthProblem.PasswordWrong)
        compose.onNodeWithText(text(R.string.password_wrong)).assertIsDisplayed()
        account = account.copy(problem = AuthProblem.TooManyAttempts(AttemptScope.ACCOUNT, 120))
        compose.onNodeWithText(text(R.string.account_wait, "2 dakika")).assertIsDisplayed()
        account = account.copy(problem = AuthProblem.PasswordRejected(PasswordRule.CONTAINS_USERNAME))
        compose.onNodeWithText(text(R.string.password_contains_username)).assertIsDisplayed()
    }

    @Test fun aLogoutTheServerDidNotConfirmOffersToLeaveOnThisPhoneOnly() {
        var state by mutableStateOf(signedIn.copy(upload = com.voleybolveveleybol.volleystat.UploadProgress("m1", running = true)))
        val logouts = mutableListOf<Boolean>()
        show { ProfileScreen(state, "0.8.0", {}, {}, {}, { true }, account = ProfileAccountActions(onLogout = { logouts += it })) }
        compose.onNodeWithText(text(R.string.action_logout)).performScrollTo().performClick()
        compose.onNodeWithText(text(R.string.logout_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.logout_body)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.logout_upload)).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_logout)) and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf(false), logouts)
        state = state.copy(account = state.account.copy(problem = AuthProblem.Unreachable))
        compose.onNodeWithText(text(R.string.logout_not_confirmed, text(R.string.action_logout_anyway))).assertIsDisplayed()
        compose.onNode(isDialog()).captureRoboImage("build/outputs/roborazzi/profil_cikis_onaysiz.png")
        compose.onNodeWithText(text(R.string.action_logout_anyway)).performClick()
        assertEquals(listOf(false, true), logouts)
    }

    @Test fun theDeletionNeedsThePasswordAndSaysWhatTheServerDeletes() {
        var account by mutableStateOf(AccountUi(user = ali))
        val deletions = mutableListOf<String>()
        show { DeleteAccountScreen(account, holdsUploadedMatches = false, onDelete = { deletions += it }, onBack = {}) }
        compose.onNodeWithText(text(R.string.delete_account_title)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.delete_account_body)).assertIsDisplayed()
        // From server 0.9 on the server deletes the account's matches with it, so the screen names no match that stays there.
        assertFalse(shown("hesaplara bağlamıyor"))
        val confirm = compose.onNode(hasClickAction() and hasText(text(R.string.action_delete_account)))
        confirm.assertIsNotEnabled()
        field(R.string.field_your_password).performTextInput("uzun bir şifre 42")
        confirm.assertIsEnabled().performClick()
        assertEquals(listOf("uzun bir şifre 42"), deletions)
        account = account.copy(busy = true)
        compose.onNodeWithText(text(R.string.account_waiting)).assertIsDisplayed()
        confirm.assertIsNotEnabled()
        account = account.copy(busy = false, problem = AuthProblem.PasswordWrong)
        compose.onNodeWithText(text(R.string.password_wrong)).assertIsDisplayed()
    }

    @Test fun theDeletionSaysThatTheServerDeletesTheAccountsMatchesToo() {
        show { DeleteAccountScreen(AccountUi(user = ali), holdsUploadedMatches = false, onDelete = {}, onBack = {}) }
        compose.onNodeWithText(text(R.string.delete_account_body)).assertIsDisplayed()
        assertTrue(text(R.string.delete_account_body).contains("Sunucu bu hesaba bağladığı maçları, videolarını ve analizlerini de siler."))
        // Slice B4: the memberships, a team without another member, and the captaincy that moves on.
        assertTrue(text(R.string.delete_account_body).startsWith("Sunucu kullanıcı adını, görünen adını, şifre özetini, oturumlarını ve takım üyeliklerini siler."))
        assertTrue(text(R.string.delete_account_body).contains("Takımında senden başka üye yoksa sunucu takımı da siler."))
        assertTrue(text(R.string.delete_account_body).contains("Başka üyesi olan bir takımın kaptanıysan sunucu kaptanlığı takıma en önce katılan öteki üyeye verir."))
        assertFalse(shown("maç listendeki"))
        // No match in the list went to a server: none of them can be a match an older server stored.
        assertFalse(shown(text(R.string.delete_account_legacy)))
    }

    /**
     * Servers before 0.9 bound no match to an account, and the deletion leaves such a
     * match on the server. The app can not tell which of its matches went to such a server, so the notice is a
     * condition that holds for every match the list holds.
     */
    @Test fun theDeletionSaysThatTheServerKeepsAMatchAnOlderServerStored() {
        show { DeleteAccountScreen(AccountUi(user = ali), holdsUploadedMatches = true, onDelete = {}, onBack = {}) }
        compose.onNodeWithText(text(R.string.delete_account_legacy)).assertIsDisplayed()
        assertTrue(text(R.string.delete_account_legacy).contains("sunucu maçı hesabınla birlikte silmez"))
        // The app deletes the match records with the account: the person notes what the operator finds the match by.
        assertTrue(text(R.string.delete_account_legacy).endsWith("hesabını silmeden önce maçın takım adlarını ve tarihini not al."))
    }

    /** The card limits what the server shows, keeps and deletes with the account to the matches bound to it. */
    @Test fun thePrivacyCardSaysWhatHappensToTheMatchesOfOlderServers() {
        show { ProfileScreen(AppUiState(), "0.9.0", {}, {}, {}, { true }) }
        compose.onNodeWithText(text(R.string.privacy_matches)).performScrollTo().assertIsDisplayed()
        assertTrue(text(R.string.privacy_matches).startsWith("Sunucu hesabına bağladığı maçları ve videolarını yalnız bu hesapla giriş yapan kişiye gösterir."))
        assertTrue(text(R.string.privacy_matches).contains("Sunucunun eski sürümleri maçları hiçbir hesaba bağlamıyordu."))
        assertTrue(text(R.string.privacy_retention).contains("Sunucu hesabına bağladığı maçların videolarını ve bilgilerini sen maçı ya da hesabını silene kadar saklar."))
        assertTrue(text(R.string.privacy_retention).contains("Sunucu hiçbir hesaba bağlı olmayan maçları Voleybol Ve Veleybol silene ya da bir hesaba bağlayana kadar saklar."))
        assertTrue(text(R.string.privacy_retention).contains("Sen hesabını silince sunucu bu maçları silmez."))
        // Slice B4: the first sentence names the teams, and the teammates' line says what they see.
        assertTrue(text(R.string.privacy_retention).startsWith("Sunucu hesabını, takımlarını ve maçlarını sen silene kadar saklar. "))
        compose.onNodeWithText(text(R.string.privacy_teams)).performScrollTo().assertIsDisplayed()
    }

    /**
     * Since B4 the app reads a picture the user picks for a team's logo and
     * sends it with the team's details, the server lists the members by their display names, and every member sees when
     * the others joined. The privacy card and the display name's hint say so, and the local roster's line speaks only of
     * the names typed into a roster on the phone.
     */
    @Test fun thePrivacyCardNamesTheTeamDetailsTheLogoAndWhatTeammatesSee() {
        show { ProfileScreen(AppUiState(), "0.10.0", {}, {}, {}, { true }) }
        for (id in listOf(R.string.privacy_server, R.string.roster_privacy, R.string.privacy_teams, R.string.privacy_picker)) {
            compose.onNodeWithText(text(id)).performScrollTo().assertIsDisplayed()
        }
        val server = text(R.string.privacy_server)
        listOf("videoyu", "maç bilgilerini", "takım bilgilerini", "takım logosunu", "hesap bilgilerini").forEach { assertTrue("$it in: $server", server.contains(it)) }
        assertFalse(server, server.contains("takım adlarını"))
        assertTrue(text(R.string.privacy_picker).contains("logo için seçtiğin resmi"))
        assertEquals(
            "Telefondaki kadroya yazdığın oyuncu adları yalnızca bu telefonda durur. Uygulama bu adları sunucuya göndermez.",
            text(R.string.roster_privacy),
        )
        val teammates = text(R.string.privacy_teams)
        listOf("görünen adını", "forma numaranı", "kaptan olup olmadığını", "as ya da yedek olduğunu", "takıma ne zaman katıldığını", "Çıkarılanlar")
            .forEach { assertTrue("$it in: $teammates", teammates.contains(it)) }
        val hint = text(R.string.register_display_hint)
        assertFalse(hint, hint.contains("başka hiçbir kullanıcıya"))
        assertTrue(hint, hint.contains("Takım arkadaşların da bu adı görür."))
    }

    /** A copy of a recording is the one way a video leaves the phone for another place than the server. */
    @Test fun thePrivacyCardSaysWhereACopyOfARecordingGoes() {
        show { ProfileScreen(AppUiState(), "0.10.0", {}, {}, {}, { true }) }
        compose.onNodeWithText(text(R.string.privacy_copy)).performScrollTo().assertIsDisplayed()
    }

    /** The lists show the server's refusal, not the analysis state the phone remembered before it. */
    @Test fun aMatchTheServerDoesNotShowSaysSoOnItsCardAndCountsAsNoReport() {
        val reported = match.copy(analysis = AnalysisSummary("j1", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 3), noAccess = true)
        val analyzing = match.copy(localId = "m2", homeTeam = "C Takımı", awayTeam = "D Takımı", noAccess = true,
            analysis = AnalysisSummary("j2", AnalysisSummary.PROCESSING, mock = false, reviewOpen = 0, reviewTotal = 0))
        val state = signedIn.copy(matches = listOf(reported, analyzing), matchList = MatchList.READ)
        show { HomeScreen(state, {}, {}, {}, {}, {}) }
        assertEquals(2, compose.onAllNodesWithText(text(R.string.status_no_access)).fetchSemanticsNodes().size)
        assertFalse(shown(text(R.string.status_report_ready)))
        assertFalse(shown(text(R.string.status_analyzing)))
        compose.onNodeWithText(text(R.string.home_no_reports)).performScrollTo().assertIsDisplayed()
    }

    @Test fun theMatchListShowsTheRefusalToo() {
        // A demo analysis the phone remembered is an analysis state too: the card names only the refusal.
        val reported = match.copy(analysis = AnalysisSummary("j1", AnalysisSummary.COMPLETE, mock = true, reviewOpen = 0, reviewTotal = 3), noAccess = true)
        show { MatchesScreen(signedIn.copy(matches = listOf(reported)), {}, {}) }
        compose.onNodeWithText(text(R.string.status_no_access)).assertIsDisplayed()
        assertFalse(shown(text(R.string.status_report_ready)))
        assertFalse(shown(text(R.string.status_demo)))
    }

    /**
     * The server counts idle time only while it runs, so a phone gets a whole day again after the
     * server was off. Every text that names the day says so, and none promises a deletion the server does not make.
     */
    @Test fun theTextsAboutTheDayCountOnlyTheTimeTheServerIsOn() {
        val day = "Sunucunun açık kaldığı bir gün boyunca yükleme sürmezse sunucu"
        for (id in listOf(R.string.upload_kept, R.string.session_ended, R.string.logout_upload, R.string.privacy_retention)) {
            val said = context.getString(id)
            assertTrue(said, said.contains(day))
            assertFalse(said, said.contains("Yükleme bir gün boyunca sürmezse"))
        }
    }

    @Test fun theProfileOpensTheDeletion() {
        var opened = 0
        show { ProfileScreen(signedIn, "0.8.0", {}, {}, {}, { true }, account = ProfileAccountActions(onOpenDeletion = { opened++ })) }
        compose.onNodeWithText(text(R.string.action_delete_account)).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test fun aTemporaryPasswordIsNamedOnHomeAndOnTheProfile() {
        val state = signedIn.copy(account = AccountUi(user = ali.copy(passwordTemporary = true)))
        show { HomeScreen(state, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.password_temporary)).assertIsDisplayed()
    }

    @Test fun theProfileNamesATemporaryPassword() {
        show { ProfileScreen(signedIn.copy(account = AccountUi(user = ali.copy(passwordTemporary = true))), "0.8.0", {}, {}, {}, { true }) }
        compose.onNodeWithText(text(R.string.password_temporary)).performScrollTo().assertIsDisplayed()
    }

    // ----- What is not finished stands on Home -----

    /** The file is on the server and has no analysis: the match is not finished, so Home names it under "Devam edenler". */
    @Test fun aMatchWithoutAnAnalysisStandsUnderTheOngoingOnes() {
        val report = AnalysisSummary("j", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 0)
        var matches by mutableStateOf(listOf(match))
        show { HomeScreen(AppUiState(matches = matches), {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.home_section_now)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.status_no_analysis)).performScrollTo().assertIsDisplayed()
        matches = listOf(match.copy(analysis = report))
        assertFalse("a finished match is no ongoing one", shown(text(R.string.home_section_now)))
    }

    /** Home shows three of them. A file that waits for an analyzer the server does not have needs nobody, and it may stay so for good. */
    @Test fun whatWaitsForThePersonStandsBeforeAFileWithoutAnAnalysis() {
        fun analysis(state: String) = AnalysisSummary("j", state, mock = false, reviewOpen = 0, reviewTotal = 0)
        val waiting = (1..3).map { match.copy(localId = "w$it", name = "Bekleyen $it") }
        val upload = match.copy(localId = "u", name = "Yarım yükleme", check = null)
        val review = match.copy(localId = "r", name = "Sorular", analysis = analysis(AnalysisSummary.NEEDS_REVIEW))
        val done = match.copy(localId = "d", name = "Bitti", analysis = analysis(AnalysisSummary.COMPLETE))
        val cancelled = match.copy(localId = "c", name = "İptal", analysis = analysis(AnalysisSummary.CANCELLED))
        assertEquals(listOf("u", "r", "c", "w1", "w2", "w3"), unfinished(waiting + done + upload + review + cancelled).map { it.localId })
        show { HomeScreen(AppUiState(matches = waiting + done + upload + review), {}, {}, {}, {}, {}) }
        listOf("Yarım yükleme", "Sorular", "Bekleyen 1").forEach { assertTrue(it, shown(it)) }
    }

    /** Rallies on the phone that the server lacks: the match is neither broken nor finished, whatever its job says. */
    @Test fun aMatchAPersonIsMarkingStandsUnderTheOngoingOnesAndIsNoFailure() {
        fun analysis(state: String) = AnalysisSummary("j", state, mock = false, reviewOpen = 0, reviewTotal = 0, failureCode = "NO_RALLIES_FOUND")
        val marks = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME")))
        val said = text(R.string.status_marking)
        var shown by mutableStateOf(match)
        show { Text(matchChips(shown, upload = null).joinToString { it.first }) }
        fun chip(of: MatchRecord): String {
            shown = of
            compose.waitForIdle()
            return compose.onNode(hasText("", substring = true)).fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        }
        listOf(AnalysisSummary.FAILED, AnalysisSummary.NEEDS_REVIEW, AnalysisSummary.COMPLETE).forEach { state ->
            val with = match.copy(analysis = analysis(state), marking = marks)
            assertEquals(state, said, chip(with))
            assertEquals("an open serve in $state", said, chip(with.copy(marking = Marking(openServeMs = 4_000))))
            assertEquals("a refused mark waits for the person in $state", said, chip(with.copy(marking = Marking(marks = listOf(RallyMark(1_000, 9_000, null, refused = "RALLY_OVERLAP"))))))
            assertFalse("the server has everything, and the person has seen the end, in $state", chip(with.copy(marking = Marking(atMs = 9_000, finished = true))) == said)
            assertEquals("a match with marks is not finished in $state", listOf(with), unfinished(listOf(with)))
        }
        // While another analysis of the same video runs, that is what the match does.
        assertFalse(chip(match.copy(analysis = analysis(AnalysisSummary.PROCESSING), marking = marks)) == said)
        assertTrue("without marks a report is finished", unfinished(listOf(match.copy(analysis = analysis(AnalysisSummary.COMPLETE), marking = Marking(atMs = 9_000, finished = true)))).isEmpty())
        // Two rallies of a whole match went through in seconds. The rest of it is still to be marked.
        val begun = match.copy(analysis = analysis(AnalysisSummary.COMPLETE), marking = Marking(atMs = 9_000))
        assertEquals(said, chip(begun))
        assertEquals(listOf(begun), unfinished(listOf(begun)))
    }

    /** The three screens that show a number of the list say that marks are missing from it, and which way they go. */
    @Test fun everyScreenOfTheMatchSaysWhatTheServerDoesNotHave() {
        var marks by mutableStateOf(listOf(RallyMark(1_000, 9_000, "HOME"), RallyMark(11_000, 19_000, "AWAY")))
        val failed = failed("NO_RALLIES_FOUND")
        show { StatusScreen(match.copy(marking = Marking(marks = marks)), null, failed, null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }
        compose.onNodeWithText(text(R.string.mark_waiting_list, 2)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mark_resume)).assertIsDisplayed()
        assertFalse(shown(text(R.string.mark_refused_list, 1)))
        marks = listOf(RallyMark(1_000, 9_000, "HOME", refused = "RALLY_OVERLAP"))
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.mark_refused_list, 1)).assertIsDisplayed()
        assertFalse("a refused mark waits for nobody but the person", shown(text(R.string.mark_waiting_list, 1)))
    }

    /** The color of a stage's name. A stage that has not begun is paler than one that is done, and has an empty circle in place of the sign. */
    private fun stageColor(title: Int): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text(title)).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        return layouts.single().layoutInput.style.color
    }

    private fun byHand(state: String) = AnalysisUi("m1", JobLoad.READY, job(state, "NO_RALLIES_FOUND").copy(rallies = 2, proposed = null, canAddRallies = true, reviewOpen = if (state == AnalysisSummary.COMPLETE) 0 else 1))

    /** The marks of a person with a connection are on the server seconds after they leave. The rest of the match is still to be marked. */
    @Test fun theStatusOfAListThatIsNotMarkedToItsEndCallsNothingFinished() {
        var state by mutableStateOf(AnalysisSummary.COMPLETE)
        var confirmed by mutableStateOf(false)
        var marking by mutableStateOf<Marking?>(Marking(jobId = "j1", atMs = 40_000))
        var marks = 0
        show {
            val ui = byHand(state).let { it.copy(job = it.job!!.copy(listConfirmed = confirmed)) }
            StatusScreen(match.copy(analysis = ui.job!!.summary, marking = marking), null, ui, null, {}, {}, {}, {}, {}, {}, {}, onMark = { marks++ })
        }
        listOf(AnalysisSummary.COMPLETE, AnalysisSummary.NEEDS_REVIEW).forEach {
            state = it
            compose.waitForIdle()
            compose.onNodeWithText(text(R.string.status_marking)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.analysis_marking_body, 2, text(R.string.mark_resume))).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.stage_rallies_by_hand, 2)).performScrollTo().assertIsDisplayed()
            // Both lines count the same thing: an interval that the person took back is in it, and it is no rally.
            listOf(text(R.string.analysis_marking_body, 2, ""), text(R.string.stage_rallies_by_hand, 2)).forEach { line -> assertTrue(line, "2 ralli aralığı" in line) }
            listOf(R.string.analysis_complete_title, R.string.analysis_review_title, R.string.stage_review_done).forEach { wrong -> assertFalse(text(wrong), shown(text(wrong))) }
            assertTrue("the way on is the main button in $it", top(R.string.mark_resume) < top(R.string.action_open_report))
            assertNotEquals("a report of a part of the match is no report in $it", stageColor(R.string.stage_upload), stageColor(R.string.stage_report))
            if (it == AnalysisSummary.COMPLETE) assertNotEquals("the review of the rest is still to come", stageColor(R.string.stage_upload), stageColor(R.string.stage_review))
        }
        assertTrue("the question of the rally that is there stays", top(R.string.mark_resume) < top(R.string.action_start_review))
        compose.onNodeWithText(text(R.string.mark_resume)).performClick()
        assertEquals(1, marks)

        // The person has seen the end, or has confirmed the list. Now the match is what the server calls it.
        state = AnalysisSummary.COMPLETE
        marking = Marking(jobId = "j1", atMs = 60_000, finished = true)
        compose.waitForIdle()
        listOf(R.string.analysis_complete_title, R.string.stage_review_done).forEach { right -> compose.onNodeWithText(text(right)).performScrollTo().assertIsDisplayed() }
        assertFalse(shown(text(R.string.status_marking)))
        assertTrue(top(R.string.action_open_report) < top(R.string.mark_resume))
        listOf(R.string.stage_review, R.string.stage_report).forEach { assertEquals("${text(it)} is one stage that is done", stageColor(R.string.stage_upload), stageColor(it)) }
        // The end is seen, and a serve is still open. That is what is left of the marking, and no rest of a match.
        marking = Marking(jobId = "j1", openServeMs = 50_000, atMs = 60_000, finished = true)
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.status_marking)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mark_open_serve_list, "00:50")).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.analysis_marking_body, 2, text(R.string.mark_resume))))
        assertNotEquals("the report waits for that rally", stageColor(R.string.stage_upload), stageColor(R.string.stage_report))
        marking = Marking(jobId = "j1", atMs = 40_000)
        confirmed = true
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.analysis_complete_title)).performScrollTo().assertIsDisplayed()
        // Nothing is left to go on with. A rally the person missed starts something new.
        compose.onNodeWithText(text(R.string.mark_open)).assertIsDisplayed()
        assertFalse(shown(text(R.string.mark_resume)))
    }

    /** What the screen asks for has to be possible: nobody waits for an app that sends nothing, or for a button that is not there. */
    @Test fun theStatusAsksForNothingThatCanNotHappenNow() {
        val two = listOf(RallyMark(1_000, 9_000, "HOME"), RallyMark(11_000, 19_000, "AWAY"))
        val no = RallyMark(21_000, 29_000, "HOME", refused = "RALLY_OVERLAP")
        var marking by mutableStateOf(Marking(jobId = "j1", marks = two))
        var analysis by mutableStateOf(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.CANCELLED).copy(canAddRallies = false)))
        show { StatusScreen(match.copy(marking = marking), null, analysis, null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }
        fun says(line: String) = compose.onNodeWithText(line).performScrollTo().assertIsDisplayed()
        listOf(AnalysisSummary.CANCELLED, AnalysisSummary.QUEUED, AnalysisSummary.PROCESSING).forEach {
            analysis = AnalysisUi("m1", JobLoad.READY, job(it).copy(canAddRallies = false))
            compose.waitForIdle()
            says(text(R.string.mark_not_taken_list, 2))
            assertFalse(it, shown(text(R.string.mark_waiting_list, 2)))
        }
        // No job at all: the video never got one, or this server has nothing that could run one. And a job that offers the marking,
        // while the server has refused the first rally all the same.
        val refuses = AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.FAILED).copy(canAddRallies = true), markTrouble = MarkTrouble.NOT_TAKEN)
        listOf(AnalysisUi("m1", JobLoad.NO_JOB), AnalysisUi("m1", JobLoad.NO_ANALYZER), refuses).forEach {
            analysis = it
            compose.waitForIdle()
            says(text(R.string.mark_not_taken_list, 2))
            assertFalse("${it.jobLoad}", shown(text(R.string.mark_waiting_list, 2)))
        }
        analysis = refuses.copy(markTrouble = MarkTrouble.VIDEO_GONE)
        compose.waitForIdle()
        says(text(R.string.mark_only_here, 2))
        // The queue tries again by itself after a lost connection, so the person waits for the app.
        analysis = refuses.copy(markTrouble = MarkTrouble.RETRYING)
        compose.waitForIdle()
        says(text(R.string.mark_waiting_list, 2))

        marking = Marking(jobId = "j1", marks = listOf(no), openServeMs = 40_000)
        listOf(AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.PROCESSING).copy(canAddRallies = false)), AnalysisUi("m1", JobLoad.NO_JOB), AnalysisUi("m1", JobLoad.NO_ANALYZER)).forEach {
            analysis = it
            compose.waitForIdle()
            says(text(R.string.mark_refused_only, 1))
            assertFalse("no button leads to the marking screen now", shown(text(R.string.mark_refused_list, 1)) || shown(text(R.string.mark_open_serve_list, "00:40")))
        }

        // An ordinary list. Whatever waits for the person waits on the marking screen, so the way there is on this screen.
        analysis = AnalysisUi("m1", JobLoad.READY, job(AnalysisSummary.COMPLETE))
        compose.waitForIdle()
        says(text(R.string.mark_refused_list, 1))
        says(text(R.string.mark_open_serve_list, "00:40"))
        compose.onNodeWithText(text(R.string.mark_resume)).assertIsDisplayed()
        // Each of the two is reason enough by itself.
        listOf(Marking(jobId = "j1", marks = listOf(no)), Marking(jobId = "j1", openServeMs = 40_000)).forEach {
            marking = it
            compose.waitForIdle()
            compose.onNodeWithText(text(R.string.mark_resume)).assertIsDisplayed()
        }
        marking = Marking(jobId = "j1", atMs = 40_000)
        compose.waitForIdle()
        assertFalse("nothing is left to do there", shown(text(R.string.mark_resume)))

        // The video is gone from the server, and with it every job. The marks stay where they are.
        marking = Marking(jobId = "j1", marks = two)
        analysis = AnalysisUi("m1", JobLoad.VIDEO_MISSING)
        compose.waitForIdle()
        says(text(R.string.mark_only_here, 2))
        assertFalse(shown(text(R.string.mark_waiting_list, 2)))
    }

    /** The phone keeps the list, the marks and the place, so a person goes on without the server. */
    @Test fun withoutAnAnswerOfTheServerThePersonStillGetsBackToTheirMarks() {
        val marked = match.copy(marking = Marking(jobId = "j1", marks = listOf(RallyMark(1_000, 9_000, "HOME")), atMs = 9_000))
        var of by mutableStateOf(marked)
        var screen by mutableStateOf(0)
        var marks = 0
        show {
            when (screen) {
                0 -> StatusScreen(of, null, AnalysisUi("m1", JobLoad.UNREACHABLE), null, {}, {}, {}, {}, {}, {}, {}, onMark = { marks++ })
                1 -> RalliesScreen(of, AnalysisUi("m1", JobLoad.UNREACHABLE), {}, {}, {}, {}, {}, {}, onMark = { marks++ })
                2 -> RalliesScreen(of, byHand(AnalysisSummary.COMPLETE).copy(ralliesLoad = RalliesLoad.UNREACHABLE), {}, {}, {}, {}, {}, {}, onMark = { marks++ })
                else -> ReportScreen(of, ReportLoad.UNREACHABLE, null, {}, {}, {}, {}, {}, onMark = { marks++ })
            }
        }
        listOf(R.string.mark_waiting_list, R.string.mark_waiting_list, R.string.mark_waiting_list, R.string.mark_waiting_report).forEachIndexed { index, line ->
            of = marked
            screen = index
            compose.waitForIdle()
            compose.onNodeWithText(text(line, 1)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.mark_resume)).performClick()
            assertEquals("screen $index", index + 1, marks)
            // A phone that has never read a list does not know which rallies are there already.
            of = match.copy(marking = Marking(atMs = 9_000))
            compose.waitForIdle()
            assertFalse("screen $index", shown(text(R.string.mark_resume)))
        }
    }

    /** Only a lost connection leaves the way to the marking screen open: every other reason is an answer of the server about the match. */
    @Test fun theListLeadsToTheMarkingScreenOnlyWhileTheServerIsSilent() {
        val marked = match.copy(marking = Marking(jobId = "j1", marks = listOf(RallyMark(1_000, 9_000, "HOME")), atMs = 9_000))
        val answers = mapOf(
            JobLoad.NO_JOB to R.string.mark_not_taken_list, JobLoad.NO_ANALYZER to R.string.mark_not_taken_list,
            JobLoad.VIDEO_MISSING to R.string.mark_only_here, JobLoad.NO_ACCESS to R.string.mark_only_here_no_access,
        )
        var analysis by mutableStateOf(AnalysisUi("m1", JobLoad.UNREACHABLE))
        show { RalliesScreen(marked, analysis, {}, {}, {}, {}, {}, {}, onMark = {}) }
        compose.onNodeWithText(text(R.string.mark_resume)).assertIsDisplayed()
        answers.forEach { (load, line) ->
            analysis = AnalysisUi("m1", load)
            compose.waitForIdle()
            compose.onNodeWithText(text(line, 1)).assertIsDisplayed()
            assertFalse("$load", shown(text(R.string.mark_resume)))
        }
    }

    /** The one button of such a match takes the marks along, so whoever is about to press it has read that they are nowhere else. */
    @Test fun withoutAccessEveryScreenSaysThatTheMarksAreOnlyOnThePhone() {
        val two = Marking(jobId = "j1", marks = listOf(RallyMark(1_000, 9_000, "HOME"), RallyMark(11_000, 19_000, "AWAY")))
        val job = job(AnalysisSummary.NEEDS_REVIEW)
        val list = RallyList(listOf(Rally("r1", 1, 20_000, 29_000, false, Rally.VERIFIED, "HOME", SetPoint(1, 1, 0))), 2, false, 60_000, listOf(part(SetScore(1, 1, 0, false))))
        var marking by mutableStateOf<Marking?>(two)
        var screen by mutableStateOf(0)
        show {
            val of = match.copy(marking = marking)
            when (screen) {
                0 -> StatusScreen(of, null, AnalysisUi("m1", JobLoad.NO_ACCESS), null, {}, {}, {}, {}, {}, {}, {}, onMark = {})
                // The server refused the removal, and nobody has read the job.
                1 -> StatusScreen(of, null, AnalysisUi("m1", JobLoad.READY, job), RemovalFailure.NO_ACCESS, {}, {}, {}, {}, {}, {}, {}, onMark = {})
                2 -> RalliesScreen(of, AnalysisUi("m1", JobLoad.NO_ACCESS), {}, {}, {}, {}, {}, {}, onMark = {})
                3 -> RalliesScreen(of, AnalysisUi("m1", JobLoad.READY, job, ralliesLoad = RalliesLoad.NO_ACCESS), {}, {}, {}, {}, {}, {}, onMark = {})
                // The list from before the refusal is still on the screen.
                4 -> RalliesScreen(of, AnalysisUi("m1", JobLoad.READY, job, rallies = list, ralliesLoad = RalliesLoad.NO_ACCESS), {}, {}, {}, {}, {}, {}, onMark = {})
                else -> ReportScreen(of, ReportLoad.NO_ACCESS, null, {}, {}, {}, {}, {}, onMark = {})
            }
        }
        (0..5).forEach {
            screen = it
            marking = two
            compose.waitForIdle()
            compose.onNodeWithText(text(R.string.match_no_access)).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(text(R.string.mark_only_here_no_access, 2)).performScrollTo().assertIsDisplayed()
            listOf(R.string.mark_waiting_list, R.string.mark_not_taken_list, R.string.mark_only_here, R.string.mark_waiting_report).forEach { wrong -> assertFalse("screen $it", shown(text(wrong, 2))) }
            assertTrue("screen $it: first the refusal, then what it means for the marks", topOf(text(R.string.match_no_access)) < topOf(text(R.string.mark_only_here_no_access, 2)))
            // Nobody is sent to the marking screen from here.
            marking = Marking(jobId = "j1", marks = listOf(RallyMark(21_000, 29_000, "HOME", refused = "RALLY_OVERLAP")), openServeMs = 40_000)
            compose.waitForIdle()
            assertFalse("screen $it", shown(text(R.string.mark_refused_list, 1)) || shown(text(R.string.mark_open_serve_list, "00:40")) || shown(text(R.string.mark_resume)))
        }

        screen = 0
        fun remove() = compose.onNode(hasClickAction() and hasText(text(R.string.action_remove_from_phone)) and !hasAnyAncestor(isDialog())).performClick()
        fun inTheDialog(line: String) = hasText(line, substring = true) and hasAnyAncestor(isDialog())
        // The dialog covers the notice, so it says the same.
        marking = two
        compose.waitForIdle()
        remove()
        compose.onNode(inTheDialog(text(R.string.remove_from_phone_body))).assertIsDisplayed()
        compose.onNode(inTheDialog(text(R.string.mark_only_here_no_access, 2))).assertIsDisplayed()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_give_up)) and hasAnyAncestor(isDialog())).performClick()
        marking = null
        compose.waitForIdle()
        remove()
        compose.onNodeWithText(text(R.string.remove_from_phone_body)).assertIsDisplayed()
    }

    /** A serve without an end is a rally the person has seen. The list and the report lack it like any other. */
    @Test fun aServeWithoutAnEndIsMissingFromTheListAndFromTheReport() {
        val done = RallyList(listOf(Rally("r1", 1, 1_000, 9_000, false, Rally.VERIFIED, "HOME", SetPoint(1, 1, 0))), 2, false, 60_000, listOf(part(SetScore(1, 1, 0, false))))
        var of by mutableStateOf(match.copy(marking = Marking(jobId = "j1", openServeMs = 40_000)))
        var onReport by mutableStateOf(false)
        show {
            if (onReport) ReportScreen(of, ReportLoad.READY, report("PARTIAL"), {}, {}, {}, {}, {}, onMark = {})
            else RalliesScreen(of, byHand(AnalysisSummary.COMPLETE).copy(rallies = done, ralliesLoad = RalliesLoad.READY), {}, {}, {}, {}, {}, {}, onMark = {})
        }
        compose.onNodeWithText(text(R.string.mark_open_serve_list, "00:40")).assertIsDisplayed()
        assertFalse("nobody confirms a list that lacks a rally", shown(text(R.string.action_check_score)))
        onReport = true
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.mark_open_serve_report, "00:40")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.mark_resume)).performScrollTo().assertIsDisplayed()
        of = match.copy(marking = Marking(jobId = "j1", atMs = 45_000))
        onReport = false
        compose.waitForIdle()
        compose.onNodeWithText(text(R.string.action_check_score)).assertIsDisplayed()
    }

    /** A job that was cancelled did start, so its match says neither that nothing began nor that something broke. */
    @Test fun theCardSaysWhetherAnAnalysisBeganAndWhetherItBroke() {
        val states = listOf(null, AnalysisSummary.CANCELLED, AnalysisSummary.FAILED, AnalysisSummary.COMPLETE)
        val said = mutableMapOf<String?, Pair<String, Tone>>()
        show {
            states.forEach { state ->
                val job = state?.let { AnalysisSummary("j", it, mock = false, reviewOpen = 0, reviewTotal = 0) }
                said[state] = matchChips(match.copy(analysis = job), upload = null).single()
            }
        }
        val expected = listOf(
            text(R.string.status_no_analysis) to Tone.NEUTRAL, text(R.string.status_analysis_failed) to Tone.NEUTRAL,
            text(R.string.status_analysis_failed) to Tone.NEGATIVE, text(R.string.status_report_ready) to Tone.POSITIVE,
        )
        assertEquals(states.zip(expected).toMap(), said)
    }

    // ----- An upload that lost the connection and tries again -----

    @Test fun aLostConnectionIsShownWithTheProgressAndWithoutACauseOrAFailure() {
        val whole = unfinished.copy(video = video.copy(sizeBytes = 1_000_000_000))
        val sending = UploadProgress(whole.localId, UploadPhase.SENDING, 400_000_000, 1_000_000_000, running = true)
        var upload by mutableStateOf(sending.copy(connectionLost = true))
        var pauses = 0
        show { StatusScreen(whole, upload, AnalysisUi(), null, { pauses++ }, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.upload_connection_lost)).assertIsDisplayed()
        compose.onNodeWithText(text(R.string.upload_connection_lost_body)).assertIsDisplayed()
        // After a long wait the display may go dark, and the person then has to open the app again.
        val lost = upload
        upload = lost.copy(waitingLong = true)
        compose.onNodeWithText(text(R.string.upload_connection_lost_body) + " " + text(R.string.upload_connection_lost_long)).assertIsDisplayed()
        upload = lost
        // What the server has stays on screen, and nothing says that the upload stopped or that it still sends.
        assertTrue(shown(text(R.string.percent, 40)))
        listOf(R.string.phase_sending, R.string.upload_stopped, R.string.upload_error_unreachable, R.string.action_resume).forEach { assertFalse(text(it), shown(text(it))) }
        compose.onNodeWithText(text(R.string.action_pause)).performClick()
        assertEquals(1, pauses)

        // Lost while the server read the whole file: the app can not say what the server does now.
        upload = upload.copy(phase = UploadPhase.VERIFYING)
        compose.onNodeWithText(text(R.string.upload_connection_lost)).assertIsDisplayed()
        assertFalse(shown(text(R.string.phase_verifying)))

        upload = sending
        compose.onNodeWithText(text(R.string.phase_sending)).assertIsDisplayed()
        assertFalse(shown(text(R.string.upload_connection_lost)))
    }

    /** Nobody touches a phone that uploads, so a screen reader says the loss by itself. */
    @Test fun aLostConnectionIsAnnounced() {
        val sending = UploadProgress(unfinished.localId, UploadPhase.SENDING, 400_000_000, 1_000_000_000, running = true)
        var upload by mutableStateOf(sending)
        val announcements = Announcements(compose)
        show { StatusScreen(unfinished, upload, AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}) }
        announcements.reset()
        upload = sending.copy(doneBytes = 500_000_000)
        assertEquals("the progress stays silent", emptyList<String>(), announcements.heard())
        upload = upload.copy(connectionLost = true)
        assertEquals(listOf(text(R.string.upload_connection_lost)), announcements.heard())
    }

    // ----- The warnings of the camera screen -----

    @Test fun aWarningOfTheCameraIsAnnouncedOnceAndItsMinutesAreNot() {
        fun left(minutes: Int) = RecordUi(recording = true, room = RecordingRoom(minutes, RoomLimit.SIZE, short = minutes < 90))
        var ui by mutableStateOf(left(94))
        val announcements = Announcements(compose)
        show { RecordOverlay(ui, {}, {}, {}, {}, {}) {} }
        announcements.reset()
        ui = left(90)
        assertEquals("nothing to warn of", emptyList<String>(), announcements.heard())
        ui = left(17)
        assertTrue(shown(text(R.string.record_left_size, 17)))
        assertEquals("the warning appears", listOf(text(R.string.record_little_left)), announcements.heard())
        announcements.reset()
        ui = left(16)
        ui = ui.copy(paused = true)
        assertTrue(shown(text(R.string.record_paused_left, 16)))
        assertEquals("the same warning with another number", emptyList<String>(), announcements.heard())
        ui = left(0)
        assertEquals("the end is near", listOf(text(R.string.record_ending_size)), announcements.heard())
        announcements.reset()
        ui = RecordUi(room = RecordingRoom(107, RoomLimit.SIZE, short = false), failed = true)
        assertEquals("the camera stopped", listOf(text(R.string.record_error)), announcements.heard())
    }

    // ----- Slice B3: a match the server does not show to this account, and the server's limits -----

    private val gib = 1024L * 1024 * 1024
    private val nb = '\u00A0'
    /** A match whose upload stopped after 400 MB, as the phone saved it. */
    private val unfinished = match.copy(check = null, session = UploadSession("sha", "srv", "up", 400_000_000))

    private fun refused(refusal: UploadRefusal?, code: String) =
        UploadProgress(unfinished.localId, failure = UploadFailure.SERVER_REFUSED, serverCode = code, refusal = refusal)

    /** The phone can only forget such a match. Nothing on the screen offers a call the server would refuse. */
    @Test fun aMatchWithoutAccessOffersOnlyRemovalFromThePhone() {
        var screen by mutableStateOf(0)
        var removals = 0
        var phoneRemovals = 0
        show {
            when (screen) {
                // The upload of a match the server no longer shows to this account.
                0 -> StatusScreen(unfinished, refused(UploadRefusal.NoAccess, "NOT_A_MEMBER"), AnalysisUi(), null, {}, {}, { removals++ }, {}, {}, {}, {}, onRemoveFromPhone = { phoneRemovals++ })
                // An uploaded match whose job the server does not show to this account, while another match uploads.
                1 -> StatusScreen(match, UploadProgress("m2", running = true), AnalysisUi("m1", JobLoad.NO_ACCESS), null, {}, {}, { removals++ }, {}, {}, {}, {}, onRemoveFromPhone = { phoneRemovals++ })
                // A removal the server refused with 403.
                else -> StatusScreen(match, null, AnalysisUi("m1", JobLoad.NO_JOB), RemovalFailure.NO_ACCESS, {}, {}, { removals++ }, {}, {}, {}, {}, onRemoveFromPhone = { phoneRemovals++ })
            }
        }
        for (shownScreen in 0..2) {
            screen = shownScreen
            compose.onNodeWithText(text(R.string.match_no_access_title)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.match_no_access)).performScrollTo().assertIsDisplayed()
            listOf(
                R.string.action_retry, R.string.action_resume, R.string.action_start_analysis, R.string.action_cancel_upload, R.string.upload_error_refused,
                R.string.removal_refused, R.string.stage_check_ok, R.string.upload_busy,
            )
                .forEach { assertFalse("screen $shownScreen: ${text(it)}", shown(text(it))) }
            // The server's part belongs to a record this account can not see: no "the server got 400 MB".
            assertFalse(shown("400"))

            compose.onNode(hasClickAction() and hasText(text(R.string.action_remove_from_phone))).performClick()
            compose.onNodeWithText(text(R.string.remove_from_phone_title)).assertIsDisplayed()
            compose.onNodeWithText(text(R.string.remove_from_phone_body)).assertIsDisplayed()
            if (shownScreen == 1) compose.onNode(isDialog()).captureRoboImage("build/outputs/roborazzi/07_erisim_yok_telefondan_kaldir.png")
            compose.onNode(hasClickAction() and hasText(text(R.string.action_remove_from_phone)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(shownScreen + 1, phoneRemovals)

            // The delete icon of the top bar opens the same dialog, and never the server's removal.
            compose.onNodeWithContentDescription(text(R.string.action_remove_from_phone)).performClick()
            compose.onNodeWithText(text(R.string.remove_from_phone_title)).assertIsDisplayed()
            compose.onNode(hasClickAction() and hasText(text(R.string.action_give_up)) and hasAnyAncestor(isDialog())).performClick()
            assertEquals(0, removals)
        }
    }

    /**
     * formatBytes writes decimal units, the unit phones show for files: 8 GiB is 8,6 GB. Inside a sentence a
     * no-break space keeps a number and its unit on one line ([nb]).
     */
    @Test fun theQuotaNoticeNamesTheServersNumbersInGigabytes() {
        assertEquals("8,6 GB", formatBytes(8 * gib))
        assertEquals("8,6${nb}GB", formatBytesInText(8 * gib))
        var progress by mutableStateOf(refused(UploadRefusal.PersonalQuota(6 * gib, 8 * gib), "QUOTA_EXCEEDED"))
        val fresh = unfinished.copy(session = UploadSession("sha", "srv", null, 0))
        show { StatusScreen(fresh, progress, AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}) }
        compose.onNodeWithText(text(R.string.upload_quota_personal, "6,4${nb}GB", "8,6${nb}GB")).performScrollTo().assertIsDisplayed()
        // The person may try again after deleting an old match.
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        assertFalse(shown(text(R.string.upload_error_refused)))

        progress = refused(UploadRefusal.ServerQuota(40 * gib), "QUOTA_EXCEEDED")
        compose.onNodeWithText(text(R.string.upload_quota_server, "42,9${nb}GB")).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()

        // A refusal without the server's numbers keeps the general text and writes no number.
        progress = refused(null, "QUOTA_EXCEEDED")
        compose.onNodeWithText(text(R.string.upload_error_refused)).performScrollTo().assertIsDisplayed()
        assertFalse(shown("GB"))
    }

    @Test fun aFullDiskNamesTheFloor() {
        show { StatusScreen(unfinished, refused(UploadRefusal.StorageFull(10 * gib), "STORAGE_FULL"), AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}) }
        // A chunk met the floor: the server keeps what it confirmed before, and says how long.
        val notice = text(R.string.upload_storage_full, "10,7${nb}GB") + " " + text(R.string.upload_kept, "400${nb}MB")
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
    }

    /**
     * Slice B4: the one-unfinished-upload rule has its own text. The answer's numbers name the space the
     * account holds, not what this video needs, so the text names no size; Yeniden Dene sends the video once the other
     * upload ended.
     */
    @Test fun anUnfinishedUploadRefusalHasItsOwnTextOnTheStatusScreen() {
        val fresh = unfinished.copy(session = UploadSession("sha", "srv", null, 0))
        var listed by mutableStateOf(false)
        show { StatusScreen(fresh, refused(UploadRefusal.OneUnfinished, "QUOTA_EXCEEDED"), AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}, listRead = listed) }
        compose.onNodeWithText(text(R.string.upload_one_unfinished)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(text(R.string.action_retry)).assertIsDisplayed()
        // Only a list the server gave has the other match, so only then the text points there.
        listed = true
        compose.onNodeWithText(text(R.string.upload_one_unfinished_listed)).performScrollTo().assertIsDisplayed()
        assertFalse(shown(text(R.string.upload_error_refused)))
        assertFalse(shown("GB"))
    }

    /**
     * The server refuses a new upload at the floor also for the bytes that other unfinished
     * uploads still owe, so a video that fits alone can meet the floor. A chunk meets half the floor. The text holds
     * in both states: it names this upload together with the other uploads in progress, if there are any, and says
     * neither that other uploads exist nor that this video alone takes the space.
     */
    @Test fun theFullDiskTextHoldsWithOtherUploadsInProgressAndAtAChunk() {
        val said = context.getString(R.string.upload_storage_full, "10,7${nb}GB")
        assertEquals(
            "Bu videonun yüklemesi ve varsa süren öteki yüklemeler bitince sunucunun diskindeki boş yer 10,7${nb}GB " +
                "sınırının altına inerdi. Sunucu bu yüzden yüklemeyi durdurdu. Video telefonunda kalır. " +
                "Yüklemeyi sonra yeniden deneyebilirsin.",
            said,
        )
        assertFalse(said, said.contains("Bu video sunucunun diskindeki boş yeri"))
    }

    @Test fun theReportAndThePlayersTableSayTheServerDoesNotShowTheMatchAndDoNotSpin() {
        var statusOpened = 0
        var players by mutableStateOf(false)
        show {
            if (players) PlayersScreen(match, null, emptyList(), emptyList(), load = ReportLoad.NO_ACCESS) {}
            else ReportScreen(match, ReportLoad.NO_ACCESS, null, {}, {}, { statusOpened++ }, {}, {})
        }
        compose.onNodeWithText(text(R.string.match_no_access)).assertIsDisplayed()
        // Without the branch the report said that it has no report yet.
        listOf(R.string.report_unavailable_title, R.string.report_loading, R.string.action_retry, R.string.report_load_failed).forEach { assertFalse(text(it), shown(text(it))) }
        // The way to Telefondan Kaldır leads through the match's own screen.
        compose.onNodeWithText(text(R.string.status_title)).performClick()
        assertEquals(1, statusOpened)

        players = true
        compose.onNodeWithText(text(R.string.match_no_access)).assertIsDisplayed()
        listOf(R.string.report_loading, R.string.action_retry, R.string.players_empty).forEach { assertFalse(text(it), shown(text(it))) }
    }

    @Test fun theRallyListTheEditorAndTheReviewSayTheServerDoesNotShowTheMatch() {
        val job = job(AnalysisSummary.NEEDS_REVIEW)
        // The job was readable and the list is not; then neither is.
        val states = listOf(AnalysisUi("m1", JobLoad.READY, job, ralliesLoad = RalliesLoad.NO_ACCESS), AnalysisUi("m1", JobLoad.NO_ACCESS))
        var analysis by mutableStateOf(states[0])
        var which by mutableStateOf(0)
        show {
            when (which) {
                0 -> RalliesScreen(match, analysis, {}, {}, {}, {}, {}, {})
                1 -> RallyEditorWaiting("Ralli", analysis, {}, {})
                else -> ReviewScreen(match, analysis, false, emptyList(), {}, {}, {}, {}, {}, {}) { ClipPlaceholder() }
            }
        }
        for (screen in 0..2) {
            for (state in if (screen == 2) states.drop(1) else states) {
                which = screen
                analysis = state
                compose.onNodeWithText(text(R.string.match_no_access)).assertIsDisplayed()
                listOf(R.string.rallies_loading, R.string.review_loading, R.string.action_retry, R.string.rallies_load_failed, R.string.review_no_job)
                    .forEach { assertFalse("screen $screen: ${text(it)}", shown(text(it))) }
            }
        }
    }
}
