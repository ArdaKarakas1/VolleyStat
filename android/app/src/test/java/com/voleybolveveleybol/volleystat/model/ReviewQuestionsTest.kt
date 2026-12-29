package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What the review and the report read out of the cards: the jerseys to offer, what is still open, and where the score stops. */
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

    // ----- Who scored -----

    @Test fun aNumberTypedInThisMatchIsOfferedAgainForTheSameTeamOnly() {
        val deck = deck(
            winner(1, ReviewCard.AWAY), scorer(1, "JERSEY:14"),
            winner(2, ReviewCard.HOME), scorer(2, "JERSEY:9"),
            winner(3, ReviewCard.AWAY), scorer(3, "JERSEY:3"),
            winner(4, ReviewCard.AWAY), scorer(4, "JERSEY:14"),
            winner(5, ReviewCard.AWAY), scorer(5, ReviewCard.UNKNOWN_PLAYER),
            winner(6, ReviewCard.AWAY), scorer(6, null),
        )
        assertEquals(listOf(ScorerChoice(3), ScorerChoice(14)), scorerChoices(emptyList(), deck, ReviewCard.AWAY))
        assertEquals(listOf(ScorerChoice(9)), scorerChoices(emptyList(), deck, ReviewCard.HOME))
        assertEquals("a match without an answer offers no number", emptyList<ScorerChoice>(), scorerChoices(emptyList(), deck(winner(1, ReviewCard.HOME), scorer(1, null)), ReviewCard.HOME))
    }

    @Test fun aTypedNumberOfARosterPlayerIsThatPlayerAndNoSecondEntry() {
        val roster = listOf(Player("p1", "Deniz", 7), Player("p2", "Ece", 12), Player("p3", "Numarasız", null), Player("p4", "", 4))
        val deck = deck(winner(1, ReviewCard.HOME), scorer(1, "JERSEY:7"), winner(2, ReviewCard.HOME), scorer(2, "JERSEY:9"))
        assertEquals(
            "in the order of the numbers, the player without one left out",
            listOf(ScorerChoice(4), ScorerChoice(7, "Deniz"), ScorerChoice(9), ScorerChoice(12, "Ece")), scorerChoices(roster, deck, ReviewCard.HOME),
        )
    }

    @Test fun onlyTheAnswerOfTheCardMakesANumberOneOfThisMatch() {
        // The person corrected 41 to 14. Nothing else remembers a number, so the typing error is gone from the offers.
        val deck = deck(winner(1, ReviewCard.HOME), scorer(1, "JERSEY:14"))
        assertEquals(listOf(ScorerChoice(14)), scorerChoices(emptyList(), deck, ReviewCard.HOME))
        // An answer this app can not read as a jersey is no offer.
        assertEquals(emptyList<ScorerChoice>(), scorerChoices(emptyList(), deck(winner(1, ReviewCard.HOME), scorer(1, "JERSEY:100")), ReviewCard.HOME))
    }

    @Test fun aTypedJerseyIsANumberFrom1To99WithoutALeadingZero() {
        assertEquals(listOf("7", "7", "12", "99", "", "", "10"), listOf("7", "07", "12", "991", "0", "x", "10").map(::typedJersey))
        assertEquals("JERSEY:7", ReviewCard.jersey(typedJersey("07").toInt()))
    }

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
        assertEquals(0, tally.unknownPlayers)
    }

    @Test fun anAnswerThatDecidesNothingIsCountedAndItsFirstCardIsKnown() {
        val tally = deck(
            winner(1, ReviewCard.HOME), type(1, "ATTACK"), scorer(1, "JERSEY:7"),
            winner(2, ReviewCard.AWAY), type(2, "BLOCK"), scorer(2, ReviewCard.UNKNOWN_PLAYER),
            winner(3, ReviewCard.HOME), type(3, ReviewCard.UNSURE),
            winner(4, ReviewCard.HOME), type(4, "ACE"), scorer(4, ReviewCard.UNKNOWN_PLAYER),
            winner(5, ReviewCard.HOME), type(5, ReviewCard.UNSURE),
            winner(6, ReviewCard.HOME), type(6, "OPPONENT_ERROR"),
        ).tally()
        assertEquals("a player nobody knows is no open question", 0, tally.openDetails)
        assertEquals(2, tally.unknownPlayers)
        assertEquals(2, tally.unsureTypes)
        assertEquals(2 to ReviewCard.SCORER, tally.unknownPlayer!!.let { it.rallySequence to it.questionType })
        assertEquals(3 to ReviewCard.TERMINAL_ACTION, tally.unsureType!!.let { it.rallySequence to it.questionType })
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
        assertNull("counts that can not belong together are no reason for a sentence", report(8, coverage(10 to 8, 8 to 5, 4 to 3)).missingDetails())
        assertNull("a report without these lines gives the app nothing to count", report(8, listOf(Coverage(ReviewCard.RALLY_WINNER, 8, 8))).missingDetails())
    }
}
