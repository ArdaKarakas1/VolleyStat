package com.voleybolveveleybol.volleystat.model

/** The answer to the winner question of the rally [card] belongs to: the side whose player a "who scored" card asks for. */
fun ReviewDeck.winnerOf(card: ReviewCard): String? = cards.firstOrNull { it.rallyId == card.rallyId && it.questionType == ReviewCard.RALLY_WINNER }?.answer

/**
 * What the cards leave undecided, by what the report does with it. A rally without a winner is in no number of the
 * report ([openWinners], [unsureWinners]). A rally with a winner counts for its team whether or not the questions about
 * the type of the point and the player were answered ([openDetails], [unsureTypes]).
 */
data class ReviewTally(
    val openWinners: Int,
    val unsureWinners: Int,
    val openDetails: Int,
    val unsureTypes: Int,
    /** The winner question of the rally the set score stops at. Null when the count reaches the end of the list. */
    val stop: ReviewCard?,
)

/**
 * [ReviewTally.stop] follows the server's rule: the score is counted up to the first rally that has neither a winner nor
 * the answer that it is no rally. "Not sure" is no winner.
 */
fun ReviewDeck.tally(): ReviewTally {
    val (winners, details) = cards.partition { it.questionType == ReviewCard.RALLY_WINNER }
    fun unsure(card: ReviewCard) = !card.open && card.answer == ReviewCard.UNSURE
    return ReviewTally(
        openWinners = winners.count { it.open }, unsureWinners = winners.count(::unsure),
        openDetails = details.count { it.open }, unsureTypes = details.count(::unsure),
        stop = winners.filter { it.open || unsure(it) }.minByOrNull { it.rallySequence },
    )
}

/** Points of a report whose type, and whose player, nobody chose. An error of the opponent has no player and misses none. */
data class MissingDetails(val types: Int, val players: Int)

/** Null when the points miss nothing, or when the report does not carry the counts to tell. */
fun MatchReport.missingDetails(): MissingDetails? {
    fun of(metric: String) = coverage.firstOrNull { it.metricId == metric }
    val winner = of(ReviewCard.RALLY_WINNER) ?: return null
    val type = of(ReviewCard.TERMINAL_ACTION) ?: return null
    val scorer = of(ReviewCard.SCORER) ?: return null
    val opponentErrors = winner.eligibleN - scorer.eligibleN
    val missing = MissingDetails(types = ralliesVerified - type.verifiedN, players = ralliesVerified - opponentErrors - scorer.verifiedN)
    return missing.takeIf { it.types > 0 || it.players > 0 }
}
