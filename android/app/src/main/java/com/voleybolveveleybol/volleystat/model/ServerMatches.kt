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

/** The records after an answer, and the matches (by local id) that the answer does not name and the app asks for one by one. */
class MergedMatches(val matches: List<MatchRecord>, val ask: List<String>)

/**
 * Brings the records of this phone together with the server's list. [now] are the records at the moment, and [asked] those at the
 * time of the question.
 *
 * A record without a video is a copy: the answer replaces it, and it goes with the match. It stays when it holds a rally that is on
 * no list, because that is the person's work, and while a screen of it is [open], because no screen closes by itself. A record with
 * a video keeps everything of the phone and takes the check it lacks and the analysis.
 *
 * What changed after the question is newer than the answer, and so is the match whose video goes up ([uploading]). The next round
 * looks at them again.
 */
fun mergeServerMatches(now: List<MatchRecord>, asked: List<MatchRecord>, answer: List<ServerMatch>, uploading: String?, open: String?): MergedMatches {
    val records = now.foldCopies()
    val listed = answer.associateBy { it.id }
    val before = asked.associateBy { it.localId }
    fun settled(record: MatchRecord) = record.localId != uploading && before[record.localId] == record
    val kept = records.mapNotNull { record ->
        val match = listed[record.session.serverMatchId]
        when {
            !settled(record) -> record
            match == null -> record.takeUnless { it.video == null && it.marking?.left != true && it.localId != open }
            record.video == null -> match.copyWith(record.localId, record.marking)
            else -> record.taking(match)
        }
    }
    // A match the phone knew and no longer has was removed by the person while the question was on its way.
    val known = (records + asked).mapNotNull { it.session.serverMatchId }.toSet()
    val unknown = answer.filter { it.id !in known }.map { it.copyWith(it.id, null) }
    return MergedMatches(
        unknown.fold(kept) { all, record -> all.placed(record) },
        kept.filter { settled(it) && it.session.serverMatchId !in listed && it.onServer && !it.gone }.map { it.localId },
    )
}

/** The record of a match without a video on this phone. The marks are the person's, and everything else is the server's. */
private fun ServerMatch.copyWith(localId: String, marking: Marking?) = MatchRecord(
    localId, homeTeam, awayTeam, createdAtMs, video = null, name = name, playedOn = playedOn, venue = venue, kind = kind,
    session = UploadSession(serverMatchId = id, uploadId = uploadId, sentBytes = sentBytes, matchConfirmed = true), check = check, rules = rules, marking = marking,
).withAnalysis(analysis)

private fun MatchRecord.taking(match: ServerMatch): MatchRecord {
    val shown = copy(check = check ?: match.check, session = session.copy(matchConfirmed = true), noAccess = false, gone = false)
    return if (shown.check?.videoId == match.check?.videoId) shown.withAnalysis(match.analysis) else shown
}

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
