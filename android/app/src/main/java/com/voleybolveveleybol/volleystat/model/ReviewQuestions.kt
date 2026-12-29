package com.voleybolveveleybol.volleystat.model

/** The answer to the winner question of the rally [card] belongs to: the side whose player a "who scored" card asks for. */
fun ReviewDeck.winnerOf(card: ReviewCard): String? = cards.firstOrNull { it.rallyId == card.rallyId && it.questionType == ReviewCard.RALLY_WINNER }?.answer

/** A jersey as a person typed it: at most two digits, without a leading zero (1 to 99, or empty). The server refuses JERSEY:07 and JERSEY:0. */
fun typedJersey(typed: String) = typed.filter(Char::isDigit).take(2).trimStart('0')

/** One number the "who scored" question offers. [name] is the roster's, null when the roster has none for this number. */
data class ScorerChoice(val jersey: Int, val name: String? = null)

/**
 * The numbers to offer for a point of [side]: the roster's, and the ones a person already chose for this team in this
 * match. The second kind is read from the answers of the cards and kept nowhere else, so it survives a restart of the
 * app, and a number that was typed wrong and corrected is not offered again. One number is one entry: the roster names it.
 */
fun scorerChoices(roster: List<Player>, deck: ReviewDeck, side: String?): List<ScorerChoice> {
    val won = deck.cards.filter { it.questionType == ReviewCard.RALLY_WINNER && side != null && it.answer == side }.map { it.rallyId }.toSet()
    val chosen = deck.cards.filter { it.questionType == ReviewCard.SCORER && it.rallyId in won }.mapNotNull { ReviewCard.jerseyOf(it.answer) }
    val named = roster.mapNotNull { player -> player.jersey?.let { ScorerChoice(it, player.name.ifBlank { null }) } }
    return (named + chosen.map { ScorerChoice(it) }).distinctBy { it.jersey }.sortedBy { it.jersey }
}

/**
 * What the cards leave undecided, by what the report does with it. A rally without a winner is in no number of the
 * report ([openWinners], [unsureWinners]). A rally with a winner counts for its team whether or not the questions about
 * the type of the point and the player were answered ([openDetails], [unsureTypes], [unknownPlayers]). The last two are
 * answers, so no card is open for them, and the report still misses what they leave out.
 */
data class ReviewTally(
    val openWinners: Int,
    val unsureWinners: Int,
    val openDetails: Int,
    val unsureTypes: Int,
    val unknownPlayers: Int,
    /** The first card that was answered with "not sure" about the type, and the first one whose player nobody knows. */
    val unsureType: ReviewCard?,
    val unknownPlayer: ReviewCard?,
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
    val unsureTypes = details.filter(::unsure)
    val unknownPlayers = details.filter { it.answer == ReviewCard.UNKNOWN_PLAYER }
    return ReviewTally(
        openWinners = winners.count { it.open }, unsureWinners = winners.count(::unsure),
        openDetails = details.count { it.open }, unsureTypes = unsureTypes.size, unknownPlayers = unknownPlayers.size,
        unsureType = unsureTypes.minByOrNull { it.rallySequence }, unknownPlayer = unknownPlayers.minByOrNull { it.rallySequence },
        stop = winners.filter { it.open || unsure(it) }.minByOrNull { it.rallySequence },
    )
}

/** Points of a report whose type, and whose player, the report does not know: nobody answered, or the answer was "not sure". An error of the opponent has no player and misses none. */
data class MissingDetails(val types: Int, val players: Int)

/** Null when the points miss nothing, or when the report does not carry the counts to tell. Counts that contradict each other tell nothing. */
fun MatchReport.missingDetails(): MissingDetails? {
    fun of(metric: String) = coverage.firstOrNull { it.metricId == metric }
    val winner = of(ReviewCard.RALLY_WINNER) ?: return null
    val type = of(ReviewCard.TERMINAL_ACTION) ?: return null
    val scorer = of(ReviewCard.SCORER) ?: return null
    val opponentErrors = winner.eligibleN - scorer.eligibleN
    val missing = MissingDetails(types = ralliesVerified - type.verifiedN, players = ralliesVerified - opponentErrors - scorer.verifiedN)
    return missing.takeIf { minOf(it.types, it.players) >= 0 && maxOf(it.types, it.players) > 0 }
}
