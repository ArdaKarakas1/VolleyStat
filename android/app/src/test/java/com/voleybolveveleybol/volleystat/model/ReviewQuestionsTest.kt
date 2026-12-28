package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the review and the report read out of the cards: what is still open, and where the score stops. */
class ReviewQuestionsTest {
    private val none = StatValue(null, StatValue.UNKNOWN)
    private val noTeam = TeamStats(none, none, none, none, none)

    private fun card(rally: Int, type: String, answer: String? = null) = ReviewCard(
        "$type-$rally", "r$rally", rally, type, if (type == ReviewCard.RALLY_WINNER) "SCORE" else "DETAIL", 0, 1_000, null, emptyList(),
        if (answer == null) ReviewCard.OPEN else "ANSWERED", answer, 1,
    )

    private fun deck(vararg cards: ReviewCard) = ReviewDeck(cards.toList(), cards.count { !it.open }, cards.size)
    private fun winner(rally: Int, answer: String?) = card(rally, ReviewCard.RALLY_WINNER, answer)
    private fun type(rally: Int, answer: String?) = card(rally, ReviewCard.TERMINAL_ACTION, answer)
    private fun scorer(rally: Int, answer: String?) = card(rally, ReviewCard.SCORER, answer)

    // ----- The end of the review -----

    @Test fun theEndOfTheReviewCountsEachKindOfCardTheReportTreatsInItsOwnWay() {
        val tally = deck(
            winner(1, ReviewCard.HOME), type(1, "ATTACK"), scorer(1, null),
            winner(2, ReviewCard.AWAY), type(2, null),
            winner(3, ReviewCard.HOME), type(3, ReviewCard.UNSURE),
            winner(4, ReviewCard.UNSURE),
            winner(5, null),
            winner(6, null),
            winner(7, ReviewCard.NOT_A_RALLY),
        ).tally()
        assertEquals(2, tally.openWinners)
        assertEquals(1, tally.unsureWinners)
        assertEquals("the type of rally 2 and the player of rally 1", 2, tally.openDetails)
        assertEquals(1, tally.unsureTypes)
    }

    @Test fun theScoreStopsAtTheFirstRallyWithoutAWinnerAsOnTheServer() {
        // Not sure is no winner. An interval that is no rally does not stop the count.
        assertEquals(2, deck(winner(1, ReviewCard.NOT_A_RALLY), winner(2, ReviewCard.UNSURE), winner(3, null)).tally().stop?.rallySequence)
        assertEquals(1, deck(winner(1, null), winner(2, ReviewCard.UNSURE)).tally().stop?.rallySequence)
        // Open detail questions never stop it.
        assertNull(deck(winner(1, ReviewCard.HOME), type(1, null), winner(2, ReviewCard.AWAY), type(2, ReviewCard.UNSURE)).tally().stop)
        assertNull(deck().tally().stop)
    }

    // ----- The details the report misses -----

    private fun report(verified: Int, coverage: List<Coverage>) = MatchReport(
        "j1", "motion-baseline", "BASELINE", false, "VERIFIED", verified, ralliesVerified = verified, ralliesRejected = 0, ralliesUnresolved = 0, ralliesOpen = 0,
        scoreStatus = StatValue.MEASURED, matches = emptyList(), home = noTeam, away = noTeam, players = emptyList(),
        unattributedHome = null, unattributedAway = null, coverage = coverage,
    )

    private fun coverage(winner: Pair<Int, Int>, type: Pair<Int, Int>, scorer: Pair<Int, Int>) = listOf(
        Coverage(ReviewCard.RALLY_WINNER, winner.first, winner.second), Coverage(ReviewCard.TERMINAL_ACTION, type.first, type.second), Coverage(ReviewCard.SCORER, scorer.first, scorer.second),
    )

    @Test fun theMissingDetailsAreCountedOverThePointsAndNotOverTheRalliesWithoutAWinner() {
        // 10 rallies, 8 with a winner. 5 points have a type, 2 of them are errors of the opponent, which have no scorer; 1 has its player.
        assertEquals(MissingDetails(types = 3, players = 5), report(8, coverage(10 to 8, 10 to 5, 8 to 1)).missingDetails())
        assertEquals("nothing was asked yet", MissingDetails(types = 8, players = 8), report(8, coverage(10 to 8, 10 to 0, 10 to 0)).missingDetails())
    }

    @Test fun aReportThatMissesNoDetailSaysNothingAboutThem() {
        assertNull(report(8, coverage(8 to 8, 8 to 8, 6 to 6)).missingDetails())
        assertNull("no point yet, so no point misses anything", report(0, coverage(4 to 0, 4 to 0, 4 to 0)).missingDetails())
        assertNull("a report without these lines gives the app nothing to count", report(8, listOf(Coverage(ReviewCard.RALLY_WINNER, 8, 8))).missingDetails())
    }
}
