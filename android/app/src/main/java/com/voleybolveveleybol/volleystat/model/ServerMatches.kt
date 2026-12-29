package com.voleybolveveleybol.volleystat.model

/*
 * The matches of the account that the server holds, and the records of this phone (ADR-0126). Everything here is plain logic: which
 * records there are after an answer of the server, and what the app still has to ask.
 */

/** A match of the account as the server's list names it. A null part says that the server has none. */
data class ServerMatch(
    val id: String,
    val homeTeam: String,
    val awayTeam: String,
    val createdAtMs: Long,
    val name: String? = null,
    val playedOn: String? = null,
    val venue: String? = null,
    val kind: MatchKind = MatchKind.TRAINING,
    val rules: MatchRules = MatchRules.FIVB,
    /** The upload that has begun and not ended, and what the server holds of it. */
    val uploadId: String? = null,
    val sentBytes: Long = 0,
    val check: VideoCheck? = null,
    val analysis: AnalysisSummary? = null,
)

/** Whoever confirms a list is through with marking. A later correction takes the confirmation back, and it does not take that back. */
fun MatchRecord.withAnalysis(summary: AnalysisSummary?) =
    copy(analysis = summary, marking = if (summary?.listConfirmed == true) marking?.copy(finished = true) else marking)

/** The list keeps the newest match first. */
fun List<MatchRecord>.placed(record: MatchRecord): List<MatchRecord> {
    val at = indexOfFirst { it.createdAtMs < record.createdAtMs }.let { if (it < 0) size else it }
    return take(at) + record + drop(at)
}

/**
 * One record for each match of the server. A copy without a video gives way to the record that has the video, the rosters and the
 * names, and leaves its marks to it. Two records with a video both stay: each of them holds something the person put there.
 */
fun List<MatchRecord>.foldCopies(): List<MatchRecord> {
    val twins = filter { it.session.serverMatchId != null }.groupBy { it.session.serverMatchId }.values.filter { it.size > 1 }
    return twins.fold(this) { list, same ->
        val kept = same.firstOrNull { it.video != null } ?: same.first()
        val copies = same.filter { it !== kept && it.video == null }
        list.filterNot { record -> copies.any { it === record } }
            .map { record -> if (record === kept) kept.copy(marking = copies.fold(kept.marking) { all, copy -> all.with(copy.marking) }) else record }
    }
}

/** The marks of two records of one match. No rally a person has marked is lost, and the place in the video is the one of the first. */
private fun Marking?.with(other: Marking?): Marking? = when {
    this == null || !started -> other ?: this
    other == null || !other.left -> this
    else -> copy(marks = marks + other.marks.filter { it !in marks }, openServeMs = openServeMs ?: other.openServeMs)
}
