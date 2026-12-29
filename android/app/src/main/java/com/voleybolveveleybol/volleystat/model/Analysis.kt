package com.voleybolveveleybol.volleystat.model

/** An analysis job as the server reports it (docs/API_V1.md). Nothing here is computed on the phone. */
data class AnalysisJob(
    val id: String,
    val videoId: String,
    val state: String,
    val stage: String?,
    /** Measured progress, or null when the analyzer did not measure any. */
    val progressDone: Long?,
    val progressTotal: Long?,
    val analyzerId: String,
    val analyzerKind: String,
    /** True for the demo analyzer: its rally intervals are invented. */
    val mock: Boolean,
    val failureCode: String?,
    /** The rallies on the list, which the user's corrections change. */
    val rallies: Int,
    val reviewOpen: Int,
    val reviewTotal: Int,
    /** The rallies the analyzer proposed. No correction changes this number. Null after a run that failed: nobody knows what it would have found. */
    val proposed: Int? = rallies,
    /** Moves with every correction of the rally list and every winner decision. */
    val rallyListVersion: Int = 0,
    /** The user declared the list complete, and nothing changed it since. */
    val listConfirmed: Boolean = false,
    /** Whether the server takes a new rally for this job now. A server before 0.12 does not say it, and takes one only on a list that is there. */
    val canAddRallies: Boolean = state == AnalysisSummary.NEEDS_REVIEW || state == AnalysisSummary.COMPLETE,
) {
    val summary get() = AnalysisSummary(id, state, mock, reviewOpen, reviewTotal, failureCode, listConfirmed)

    /** The server still works on it, and its state changes without anybody's doing. */
    val running get() = state == AnalysisSummary.QUEUED || state == AnalysisSummary.PROCESSING

    /** A person made every rally of this list, after the analysis had stopped without one (ADR-0124). */
    val byHand get() = summary.byHand

    /** Whether the app leads the person to the marking screen. The rallies of a demo are invented, so nobody adds real ones to them. */
    val offersMarking get() = canAddRallies && !(mock && summary.hasList)
}

/**
 * The score of the running set after a rally, as the server counted it, and the part of the video
 * the rally belongs to ([MatchPart.number]). The phone computes no score.
 */
data class SetPoint(val set: Int, val home: Int, val away: Int, val match: Int = 1)

/** One rally of the list the user can correct. Times are positions in the video. */
data class Rally(
    val id: String,
    val sequence: Int,
    val startMs: Long,
    val endMs: Long,
    /** False for a rally the user added or cut off with a split. */
    val fromAnalyzer: Boolean,
    val status: String,
    val winner: String?,
    /** Null for a rally that is not counted and for every rally from the first undecided one on. */
    val scoreAfter: SetPoint?,
) {
    companion object {
        const val PROPOSED = "PROPOSED"
        const val VERIFIED = "VERIFIED"
        const val UNRESOLVED = "UNRESOLVED"
        const val REJECTED = "REJECTED"
    }
}

/**
 * The rally list of a job, with the version every correction has to name. [matches] are the parts
 * of the video and their set scores for exactly this version, which is what the user compares with
 * the match before confirming, and [rules] is the rule of the match the server counted them with.
 */
data class RallyList(
    val rallies: List<Rally>,
    val version: Int,
    val confirmed: Boolean,
    val videoDurationMs: Long,
    val matches: List<MatchPart> = emptyList(),
    val rules: MatchRules = MatchRules.FIVB,
)

/** What a correction changed: the rallies it wrote, the ids it removed and the job after it, when the answer carries one. */
data class Correction(val affected: List<Rally>, val removed: List<String>, val job: AnalysisJob?)

data class ReviewCard(
    val id: String,
    val rallyId: String,
    val rallySequence: Int,
    val questionType: String,
    val scope: String,
    val clipStartMs: Long,
    val clipEndMs: Long,
    /** Only set when a model proposed a value. Never pre-selected in the UI. */
    val suggestedValue: String?,
    val options: List<String>,
    val status: String,
    val answer: String?,
    val version: Int,
) {
    val open get() = status == OPEN

    companion object {
        const val OPEN = "OPEN"
        const val RALLY_WINNER = "RALLY_WINNER"
        const val TERMINAL_ACTION = "TERMINAL_ACTION"
        const val SCORER = "SCORER"
        const val HOME = "HOME"
        const val AWAY = "AWAY"
        const val NOT_A_RALLY = "NOT_A_RALLY"
        const val UNSURE = "UNSURE"
        const val UNKNOWN_PLAYER = "UNKNOWN_PLAYER"
        fun jersey(number: Int) = "JERSEY:$number"
        /** The number in a [jersey] answer. Null for every other answer. */
        fun jerseyOf(answer: String?): Int? = answer?.takeIf { it.startsWith("JERSEY:") }?.removePrefix("JERSEY:")?.toIntOrNull()?.takeIf { it in 1..99 }
    }
}

data class ReviewDeck(val cards: List<ReviewCard>, val answered: Int, val total: Int)

/** A reported number together with what it means: measured, a lower bound, or unknown (then value is null). */
data class StatValue(val value: Int?, val status: String) {
    companion object {
        const val MEASURED = "MEASURED"
        const val PARTIAL = "PARTIAL"
        const val UNKNOWN = "UNKNOWN"
    }
}

data class TeamStats(
    val points: StatValue,
    val attackPoints: StatValue,
    val blockPoints: StatValue,
    val aces: StatValue,
    val opponentErrors: StatValue,
)

data class SetScore(val number: Int, val home: Int, val away: Int, val complete: Boolean)

/**
 * One part of a video as the server counted it (ADR-0118): a finished match ([MATCH]), the sets
 * after the last finished match ([AFTER_MATCH]), the sets of a video in which no match finished
 * ([UNFINISHED]), or the part the count stopped in ([STOPPED]), which may still become a match.
 * The statistics are null on the rally list, which carries none.
 */
data class MatchPart(
    val number: Int,
    val kind: String,
    /** HOME or AWAY for a finished match, null for every other part. */
    val winner: String?,
    val setsWonHome: Int,
    val setsWonAway: Int,
    val sets: List<SetScore>,
    val firstRally: Int,
    val lastRally: Int,
    val home: TeamStats? = null,
    val away: TeamStats? = null,
    val players: List<PlayerLine> = emptyList(),
    val unattributedHome: Int? = null,
    val unattributedAway: Int? = null,
) {
    companion object {
        const val MATCH = "MATCH"
        const val AFTER_MATCH = "AFTER_MATCH"
        const val UNFINISHED = "UNFINISHED"
        const val STOPPED = "STOPPED"
    }
}

data class PlayerLine(val home: Boolean, val jersey: Int, val points: Int, val attackPoints: Int, val blockPoints: Int, val aces: Int)

data class Coverage(val metricId: String, val eligibleN: Int, val verifiedN: Int)

data class MatchReport(
    val jobId: String,
    val analyzerId: String,
    val analyzerKind: String,
    val mock: Boolean,
    val verificationStatus: String,
    /** Null when the analysis failed and a person made the list: nobody knows what the analyzer would have proposed. */
    val ralliesProposed: Int?,
    /** Every interval on the list: decided, open, unsure and "not a rally" together. */
    val ralliesTotal: Int = ralliesProposed ?: 0,
    val ralliesVerified: Int,
    val ralliesRejected: Int,
    val ralliesUnresolved: Int,
    val ralliesOpen: Int,
    val scoreStatus: String,
    /** The parts of the video, each with its sets and its own statistics. Empty while nothing is counted. */
    val matches: List<MatchPart>,
    /** Sequence number of the first rally without a winner. Set scores stop there; null when none. */
    val scoreStoppedAtRally: Int? = null,
    /** Rallies from the first one without a winner to the end: no part holds them, the video totals count the verified ones. */
    val unplacedRallies: Int = 0,
    /**
     * True until the user confirmed that the rally list holds every rally of the video. Every
     * count is then a lower bound, however many cards are answered.
     */
    val ralliesMayBeMissing: Boolean = false,
    /** The user declared the rally list complete and nothing changed it since. */
    val listConfirmed: Boolean = false,
    /** Rallies of the list that the user made: added, or cut off by a split. */
    val ralliesUserCreated: Int = 0,
    /** How many times the user added, moved, split or merged. Above zero the intervals are not the analyzer's alone. */
    val corrections: Int = 0,
    val home: TeamStats,
    val away: TeamStats,
    val players: List<PlayerLine>,
    /** Points of a side that no player was chosen for. Null while that side's points are unknown. */
    val unattributedHome: Int?,
    val unattributedAway: Int?,
    val coverage: List<Coverage>,
    /** The rule the server counted the set score with. Null when the answer named none the app could read. */
    val rules: MatchRules? = null,
    /** Why the analysis behind this report failed. A report beside a failure counts a list that only a person made. */
    val failureCode: String? = null,
) {
    /** A person made every rally of this report's list (ADR-0124). */
    val byHand get() = failureCode != null
}
