package com.voleybolveveleybol.volleystat.model

/*
 * A person marks the rallies of a match while watching it (ADR-0124). Two taps make a rally: the first one at the serve, the
 * second one on the team that won, which also ends the rally. Everything here is plain logic: which button may do what at a
 * moment of the video, and what a tap changes. No number and no winner comes from the app.
 */

/** A listed rally that starts this soon is announced, so that nobody marks it a second time. */
const val NEAR_MS = 10_000L
/** After this much video an open rally says that its end may have been missed. */
const val LONG_RALLY_MS = 60_000L
/** Taking the end of a rally back shows this much of the rally again. */
const val UNDO_BACK_MS = 3_000L

/** An interval of the video that is taken: a rally of the server's list, "not a rally" ([rejected]) included, or a mark on the phone. */
data class Span(val startMs: Long, val endMs: Long, val rejected: Boolean = false) {
    operator fun contains(positionMs: Long) = positionMs in startMs until endMs
    fun overlaps(other: Span) = startMs < other.endMs && other.startMs < endMs
}

/** A finished rally on the phone that the server does not have completely. */
data class RallyMark(
    val startMs: Long,
    val endMs: Long,
    /** HOME or AWAY. Null when the person was not sure: the review asks later. */
    val winner: String?,
    /** A request for this mark has left the phone. The server can not delete a rally, so from here on it is not taken back here. */
    val asked: Boolean = false,
    /** The rally the server made of this mark, and its job. The winner is still missing there. */
    val jobId: String? = null,
    val rallyId: String? = null,
    /** The idempotency key of the winner decision: the same decision sent again is answered from the server's record. */
    val decisionKey: String? = null,
    /** The server's code when it did not take the interval. The person decides what becomes of the mark. */
    val refused: String? = null,
    /**
     * The last mark waits on the phone until the next rally is finished or the person leaves the screen, so that they can take
     * it back. Not stored: after the end of the process nobody stands on the screen any more, and the mark may go.
     */
    val held: Boolean = false,
) {
    val span get() = Span(startMs, endMs)
}

/** What a person has marked in one match and the server does not have yet, and where they stopped. It lives in the match on this phone. */
data class Marking(
    /** In the order in which the person made them. */
    val marks: List<RallyMark> = emptyList(),
    /** The serve that has no end yet. */
    val openServeMs: Long? = null,
    /** Where the picture stands. */
    val atMs: Long = 0,
    /** Double speed between two rallies, and during a rally. */
    val fastPause: Boolean = true,
    val fastPlay: Boolean = false,
    /** The newest list the phone has read, so that the screen opens and marks without a connection. */
    val jobId: String? = null,
    val listVersion: Int = 0,
    val durationMs: Long = 0,
    val listed: List<Span> = emptyList(),
    /**
     * The person has seen the match to its end, or has confirmed the list of [jobId]. A rally that is missing after that is a
     * correction, and nobody is in the middle of marking any more.
     */
    val finished: Boolean = false,
) {
    /** Everything that is taken, in the order of the video. A mark the server refused takes no place on the list. */
    val spans: List<Span> by lazy {
        val here = marks.filter { it.refused == null && !(it.rallyId != null && it.jobId == jobId) }.map { it.span }
        // The list can already show a mark whose answer the app has not worked through.
        (listed + here).distinctBy { it.startMs to it.endMs }.sortedBy { it.startMs }
    }

    /** The mark made last. */
    val last get() = marks.lastOrNull { it.refused == null }
    /** The mark that may go to the server now. */
    val next get() = marks.firstOrNull { it.refused == null && !it.held }
    /** How many marks may go and are not through. */
    val waiting get() = marks.count { it.refused == null && !it.held }
    /** How many marks lie on this phone alone and may still reach the list: those that wait and the one that is held for the person. */
    val onlyHere get() = marks.count { it.refused == null }
    val refused get() = marks.filter { it.refused != null }
    /** Something a person would lose by starting over. */
    val started get() = left || atMs > 0
    /** A rally the person has seen is on this phone and on no list: one that is marked, or one whose serve has no end. */
    val left get() = marks.isNotEmpty() || openServeMs != null
    /** Whether the picture plays at double speed now. */
    val fast get() = if (openServeMs != null) fastPlay else fastPause

    private val end get() = if (durationMs > 0) durationMs else Long.MAX_VALUE

    /** The number the server gives a rally that starts here: it counts the rallies in the order of the video. */
    fun numberAt(startMs: Long) = 1 + spans.count { it.startMs < startMs }

    fun spanAt(positionMs: Long) = spans.firstOrNull { positionMs in it }

    /** The first rally that an open rally from [serveMs] on would run into. */
    private fun ahead(serveMs: Long) = spans.firstOrNull { it.endMs > serveMs }

    /** The end of the open rally when it is finished at [hereMs]. It never reaches into the next one. */
    private fun endAt(serveMs: Long, hereMs: Long) = minOf(hereMs, ahead(serveMs)?.startMs ?: Long.MAX_VALUE, end)

    /** The listed rally a refused mark overlaps, as the list stands now. */
    fun blockerOf(mark: RallyMark) = listed.firstOrNull { it.overlaps(mark.span) }?.let { numberAt(it.startMs) }

    /** What the screen offers while the picture stands at [hereMs]. [ended] is what the player says about the end of the video. */
    fun stateAt(hereMs: Long, ended: Boolean = false): MarkState {
        val over = ended || hereMs >= end
        val serve = openServeMs
        if (serve != null) {
            val ahead = ahead(serve)
            val step = when {
                over -> MarkStep.ENDED_OPEN
                ahead != null && hereMs >= ahead.startMs -> MarkStep.CLASH
                hereMs < serve -> MarkStep.BEFORE_SERVE
                else -> MarkStep.OPEN
            }
            val finish = step != MarkStep.BEFORE_SERVE && endAt(serve, hereMs) > serve
            return MarkState(
                // The rally in the way gets no number: the open one is on no list yet, so any number would be another one than the list shows.
                step, number = numberAt(serve).takeIf { step != MarkStep.CLASH }, span = ahead.takeIf { step == MarkStep.CLASH },
                serve = step == MarkStep.BEFORE_SERVE && spanAt(hereMs) == null, finish = finish,
                long = step == MarkStep.OPEN && hereMs - serve > LONG_RALLY_MS, drop = true,
            )
        }
        val undo = last?.takeIf { !it.asked }
        val inside = spanAt(hereMs)
        val near = spans.firstOrNull { it.startMs > hereMs }?.takeIf { !it.rejected && it.startMs - hereMs <= NEAR_MS }
        val step = when {
            over -> MarkStep.ENDED
            inside != null -> MarkStep.INSIDE
            near != null -> MarkStep.NEAR
            last != null -> MarkStep.BETWEEN
            else -> MarkStep.FIRST
        }
        val span = when (step) {
            MarkStep.INSIDE -> inside
            MarkStep.NEAR -> near
            else -> null
        }
        return MarkState(
            step, number = (span?.startMs ?: last?.startMs)?.let(::numberAt), span = span,
            serve = step == MarkStep.FIRST || step == MarkStep.BETWEEN || step == MarkStep.NEAR,
            undo = undo != null, change = step != MarkStep.INSIDE && undo?.winner != null,
        )
    }

    // ----- What a tap changes. Null means that the tap does nothing: the picture has moved on since the button was offered. -----

    /** Servis: the rally starts with the picture shown now. Before an open serve the same tap moves that serve. */
    fun serve(hereMs: Long, ended: Boolean = false) = takeIf { stateAt(hereMs, ended).serve }?.copy(openServeMs = hereMs, atMs = hereMs)

    /** The rally ends here, and [winner] won it. The mark before it may go to the server now. */
    fun finish(hereMs: Long, winner: String?, ended: Boolean = false): Marking? {
        val serve = openServeMs?.takeIf { stateAt(hereMs, ended).finish } ?: return null
        return copy(marks = released().marks + RallyMark(serve, endAt(serve, hereMs), winner, held = true), openServeMs = null, atMs = hereMs)
    }

    /** Servisi Sil: nothing has gone to the server, and nothing goes. */
    fun dropServe() = takeIf { openServeMs != null }?.copy(openServeMs = null)

    /** Geri Al: the last rally is open again, and the picture goes back to just before its end ([atMs]). */
    fun undo(): Marking? {
        val mark = last?.takeIf { openServeMs == null && !it.asked } ?: return null
        return copy(marks = marks - mark, openServeMs = mark.startMs, atMs = maxOf(mark.startMs, mark.endMs - UNDO_BACK_MS))
    }

    /** Kazananı Değiştir: the other team won the last rally. Its end stays. */
    fun changeWinner(): Marking? {
        val mark = last?.takeIf { openServeMs == null && !it.asked && it.winner != null } ?: return null
        val other = if (mark.winner == ReviewCard.HOME) ReviewCard.AWAY else ReviewCard.HOME
        return copy(marks = marks.map { if (it === mark) it.copy(winner = other) else it })
    }

    /** The person leaves the screen: the last mark may go too. */
    fun released() = if (marks.any { it.held }) copy(marks = marks.map { if (it.held) it.copy(held = false) else it }) else this

    /** The switch "2x hız" speaks about the part of the match that plays now, and changes only that one. */
    fun withSpeed(fast: Boolean) = if (openServeMs != null) copy(fastPlay = fast) else copy(fastPause = fast)

    /** Where a step of [byMs] ends: inside the video, and with an open serve not past the start of the next rally. */
    fun step(hereMs: Long, byMs: Long): Long {
        val limit = openServeMs?.takeIf { byMs > 0 }?.let { ahead(it)?.startMs } ?: Long.MAX_VALUE
        return minOf(hereMs + byMs, limit, end).coerceAtLeast(0)
    }

    // ----- What the queue and the server change -----

    /** Takes the list the server holds now. An older read of the same job changes nothing. */
    fun withList(job: String, list: RallyList): Marking = when {
        job == jobId && list.version < listVersion -> this
        else -> copy(
            jobId = job, listVersion = list.version, durationMs = list.videoDurationMs, listed = list.rallies.map { Span(it.startMs, it.endMs, it.status == Rally.REJECTED) },
            finished = finished && job == jobId,
        )
    }

    /** [span] is on the list of [job] now, and that list could not be read. */
    fun withSpan(job: String, span: Span) = copy(jobId = job, listed = listed + span, finished = finished && job == jobId)

    /** Changes the mark that starts at [startMs] and is on its way. A refused mark of the same place is another one. */
    fun changeMark(startMs: Long, change: (RallyMark) -> RallyMark?) =
        copy(marks = marks.mapNotNull { if (it.startMs == startMs && it.refused == null) change(it) else it })

    fun deleteRefused(mark: RallyMark) = copy(marks = marks.filterNot { it == mark && it.refused != null })
}

/** What the screen is about at one moment of the video. */
enum class MarkStep {
    /** Between two rallies, and nothing marked yet. */
    FIRST,
    BETWEEN,
    /** Between two rallies, shortly before one that the list already holds. */
    NEAR,
    /** The picture stands in a rally that is on the list. */
    INSIDE,
    /** The serve is marked, and the rally has no end yet. */
    OPEN,
    /** The picture went back to before the marked serve. */
    BEFORE_SERVE,
    /** The open rally reached the start of one that the list already holds. */
    CLASH,
    /** The video is over, and a rally is still open. */
    ENDED_OPEN,
    ENDED,
}

/** What the person can do at one moment of the video (Marking.stateAt). A field that is false belongs to a button that is off. */
data class MarkState(
    val step: MarkStep,
    /** The number of the rally the first line names. None on CLASH. */
    val number: Int? = null,
    /** The interval the first line speaks about, on NEAR, INSIDE and CLASH. */
    val span: Span? = null,
    val serve: Boolean = false,
    /** The team buttons, and "Kazananı Sonra Seç". */
    val finish: Boolean = false,
    val long: Boolean = false,
    val drop: Boolean = false,
    val undo: Boolean = false,
    val change: Boolean = false,
)

/**
 * The server's own count after the last counted rally that starts before [positionMs]. The phone counts nothing. A rally that
 * was missed shows here while the person still remembers it.
 */
fun RallyList.scoreBefore(positionMs: Long): Rally? = rallies.lastOrNull { it.scoreAfter != null && it.startMs < positionMs }
