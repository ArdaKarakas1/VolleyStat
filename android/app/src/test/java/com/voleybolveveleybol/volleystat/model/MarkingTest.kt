package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rules of the marking screen: which button may do what at a moment of the video, and what a tap changes. */
class MarkingTest {
    private val home = ReviewCard.HOME
    private val away = ReviewCard.AWAY

    /** A video of 100 s with a listed rally from 20 to 30 s and an interval from 50 to 60 s that is no rally. */
    private val listed = Marking(jobId = "j", listVersion = 2, durationMs = 100_000, listed = listOf(Span(20_000, 30_000), Span(50_000, 60_000, rejected = true)))
    private val empty = Marking(durationMs = 100_000)

    private fun Marking.step(at: Long, ended: Boolean = false) = stateAt(at, ended).step

    @Test fun betweenTwoRalliesOnlyTheServeIsOn() {
        val first = empty.stateAt(5_000)
        assertEquals(MarkState(MarkStep.FIRST, serve = true), first)
        val after = empty.serve(5_000)!!.finish(9_000, home)!!.stateAt(9_000)
        assertEquals(MarkState(MarkStep.BETWEEN, number = 1, serve = true, undo = true, change = true), after)
        // A rally without a winner has none to turn around.
        assertEquals(MarkState(MarkStep.BETWEEN, number = 1, serve = true, undo = true), empty.serve(5_000)!!.finish(9_000, null)!!.stateAt(9_000))
    }

    @Test fun anOpenRallyWaitsForItsWinnerOnceThePictureHasMoved() {
        val open = empty.serve(5_000)!!
        assertEquals(5_000L, open.openServeMs)
        assertEquals("a rally has a length, so the picture has to move first", MarkState(MarkStep.OPEN, number = 1, drop = true), open.stateAt(5_000))
        assertEquals(MarkState(MarkStep.OPEN, number = 1, finish = true, drop = true), open.stateAt(5_001))
        assertFalse(open.stateAt(65_000).long)
        assertTrue("more than a minute of video", open.stateAt(65_001).long)
        assertEquals(MarkState(MarkStep.BEFORE_SERVE, number = 1, serve = true, drop = true), open.stateAt(4_999))
        assertEquals("the tap moves the serve", 4_000L, open.serve(4_000)!!.openServeMs)
        assertNull("no rally swallows the next one", open.serve(9_000))
    }

    @Test fun aListedRallyIsAnnouncedTenSecondsAhead() {
        assertEquals(MarkStep.FIRST, listed.step(9_999))
        assertEquals(MarkState(MarkStep.NEAR, number = 1, span = Span(20_000, 30_000), serve = true), listed.stateAt(10_000))
        assertEquals("a rally can end where the next one starts", 20_000L, listed.serve(19_000)!!.finish(25_000, home)!!.last!!.endMs)
        assertEquals("nobody has to leave an interval alone that is no rally", MarkStep.FIRST, listed.step(45_000))
    }

    @Test fun nothingCanBeMarkedInsideAListedInterval() {
        assertEquals(MarkStep.NEAR, listed.step(19_999))
        assertEquals(MarkState(MarkStep.INSIDE, number = 1, span = Span(20_000, 30_000)), listed.stateAt(20_000))
        assertEquals(MarkStep.INSIDE, listed.step(29_999))
        assertEquals("the end belongs to nobody", MarkStep.FIRST, listed.step(30_000))
        assertTrue(listed.stateAt(50_000).span!!.rejected)
        assertNull(listed.serve(25_000))
        val back = listed.serve(35_000)!!
        assertEquals(MarkStep.BEFORE_SERVE, back.step(25_000))
        assertNull("the serve does not move into a listed rally either", back.serve(25_000))
    }

    @Test fun anOpenRallyStopsAtTheNextListedOne() {
        val open = listed.serve(17_000)!!
        assertEquals(MarkStep.OPEN, open.step(19_999))
        assertEquals(MarkState(MarkStep.CLASH, span = Span(20_000, 30_000), finish = true, drop = true), open.stateAt(20_000))
        assertEquals("the picture ran on a little", RallyMark(17_000, 20_000, away, held = true), open.finish(20_180, away)!!.last)
        assertEquals("a step does not jump over it", 20_000L, open.step(17_500, 10_000))
        assertEquals("without an open rally it does", 27_500L, listed.step(17_500, 10_000))
    }

    @Test fun theEndOfTheVideoEndsTheLastRally() {
        val open = empty.serve(95_000)!!
        assertEquals(MarkStep.OPEN, open.step(99_999))
        assertEquals(MarkState(MarkStep.ENDED_OPEN, number = 1, finish = true, drop = true), open.stateAt(100_000))
        // The player says that it is over a little before the length the server measured.
        assertEquals(MarkStep.ENDED_OPEN, open.step(99_900, ended = true))
        val last = open.finish(100_040, home)!!
        assertEquals(100_000L, last.last!!.endMs)
        assertEquals(MarkState(MarkStep.ENDED, number = 1, undo = true, change = true), last.stateAt(100_000))
        assertNull("there is no picture left for another serve", last.serve(100_000))
    }

    @Test fun twoQuickTapsMakeOneMark() {
        val open = empty.serve(5_000)!!
        assertNull(open.serve(5_100))
        val marked = open.finish(9_000, home)!!
        assertNull(marked.finish(9_100, home))
        assertNull(marked.finish(9_100, away))
        assertEquals(listOf(RallyMark(5_000, 9_000, home, held = true)), marked.marks)
    }

    @Test fun theLastRallyCanBeTakenBackAndTurnedUntilItWasAskedFor() {
        val marked = empty.serve(5_000)!!.finish(15_000, home)!!
        assertEquals(away, marked.changeWinner()!!.last!!.winner)
        assertEquals(home, marked.changeWinner()!!.changeWinner()!!.last!!.winner)
        val undone = marked.undo()!!
        assertEquals(5_000L, undone.openServeMs)
        assertEquals("the person sees the end again", 12_000L, undone.atMs)
        assertTrue(undone.marks.isEmpty())
        assertEquals("a short rally starts again at its serve", 5_000L, empty.serve(5_000)!!.finish(6_000, home)!!.undo()!!.atMs)

        val asked = marked.changeMark(5_000) { it.copy(asked = true) }
        assertNull(asked.undo())
        assertNull(asked.changeWinner())
        assertEquals(MarkState(MarkStep.BETWEEN, number = 1, serve = true), asked.stateAt(15_000))
        // While the next rally is open, its serve goes first.
        assertNull(marked.serve(20_000)!!.undo())
        assertEquals(marked.marks, marked.serve(20_000)!!.dropServe()!!.marks)
    }

    @Test fun theNumberIsTheOneTheServerWillGive() {
        assertEquals(listOf(1, 2, 3), listOf(10_000L, 40_000, 70_000).map { listed.serve(it)!!.stateAt(it + 1).number })
        // A rally marked out of order moves the ones after it.
        val later = listed.serve(70_000)!!.finish(75_000, home)!!
        assertEquals(3, later.stateAt(76_000).number)
        val before = later.serve(5_000)!!.finish(8_000, away)!!
        assertEquals(1, before.stateAt(8_000).number)
        assertEquals(4, before.numberAt(70_000))
    }

    @Test fun onlyTheLastMarkWaitsForThePerson() {
        val one = empty.serve(5_000)!!.finish(9_000, home)!!
        assertNull("it can still be taken back", one.next)
        assertEquals(0, one.waiting)
        val two = one.serve(12_000)!!.finish(18_000, away)!!
        assertEquals(5_000L, two.next!!.startMs)
        assertEquals(1, two.waiting)
        assertEquals("an open serve holds nothing up", 5_000L, two.serve(20_000)!!.next!!.startMs)
        assertEquals(2, two.released().waiting)
    }

    @Test fun aRefusedMarkHoldsNoOtherUpAndTakesNoPlace() {
        val marked = listed.serve(35_000)!!.finish(40_000, home)!!.serve(62_000)!!.finish(66_000, away)!!.released()
        val refused = marked.changeMark(35_000) { it.copy(refused = "RALLY_OVERLAP") }
        assertEquals(62_000L, refused.next!!.startMs)
        assertEquals(1, refused.waiting)
        assertNull("nothing is taken there", refused.spanAt(36_000))
        val mark = refused.refused.single()
        assertNull("the list the phone knows shows no rally there", refused.blockerOf(mark))
        val newer = refused.withList("j", list(3, 20_000L to 30_000L, 38_000L to 45_000L))
        assertEquals(2, newer.blockerOf(mark))
        assertEquals(1, newer.deleteRefused(mark).marks.size)
        // The same place can be marked again, and the two are told apart.
        val again = refused.serve(35_000)!!.finish(37_000, home)!!
        assertEquals(listOf("RALLY_OVERLAP", null), again.changeMark(35_000) { it.copy(asked = true) }.marks.filter { it.startMs == 35_000L }.map { it.refused })
    }

    private fun list(version: Int, vararg spans: Pair<Long, Long>) = RallyList(
        spans.mapIndexed { index, (start, end) -> Rally("r$index", index + 1, start, end, false, Rally.PROPOSED, null, null) }, version, false, 100_000, emptyList(),
    )

    @Test fun theNewestListOfTheJobStands() {
        val read = listed.withList("j", list(3, 70_000L to 75_000L))
        assertEquals(listOf(Span(70_000, 75_000)), read.listed)
        assertEquals("an answer that comes late", read, read.withList("j", list(2)))
        assertEquals("another job starts at 0 again", 0, read.withList("k", list(0)).listVersion)
        // A mark is an interval of the video, so it outlives the job. The list that already shows it counts it once.
        val marked = empty.serve(70_000)!!.finish(75_000, home)!!.withList("j", list(3, 70_000L to 75_000L))
        assertEquals(1, marked.spans.size)
        val known = marked.changeMark(70_000) { it.copy(jobId = "j", rallyId = "r0") }.withList("j", list(4, 70_000L to 77_000L))
        assertEquals("somebody moved its end meanwhile", listOf(Span(70_000, 77_000)), known.spans)
        assertEquals("the rally belongs to its job", 2, known.withList("k", list(1, 10_000L to 12_000L)).spans.size)
    }

    /** Whoever has seen the match to its end is through with it, until another job starts another list. */
    @Test fun aMatchThatIsMarkedToItsEndStaysFinishedForItsJob() {
        val finished = listed.copy(finished = true)
        assertTrue(finished.withList("j", list(3, 20_000L to 30_000L)).finished)
        assertTrue("a serve after it is a correction", finished.serve(5_000)!!.finished)
        assertFalse(finished.withList("k", list(1)).finished)
        // The same when the list could not be read after a mark went through.
        assertTrue(finished.withSpan("j", Span(1_000, 9_000)).finished)
        assertFalse(finished.withSpan("k", Span(1_000, 9_000)).finished)
    }

    /** The first rallies of a match are on the server a moment after the person leaves. That makes no whole list. */
    @Test fun aListAPersonMakesGoesOnUntilTheyHaveSeenTheEndOrConfirmedIt() {
        fun match(state: String, marking: Marking?, failure: String? = "NO_RALLIES_FOUND", confirmed: Boolean = false) = MatchRecord(
            "m", "Ev", "Konuk", 1, LocalVideo("/none", VideoSource.CAMERA, "m.mp4", 1, null, null, null, null, null), check = VideoCheck("v", VideoCheck.READY, null, null, null, null, 100_000, null, emptyList()),
            analysis = AnalysisSummary("j", state, mock = false, reviewOpen = 0, reviewTotal = 0, failureCode = failure, listConfirmed = confirmed), marking = marking,
        )
        val stopped = listed.copy(atMs = 60_000)
        listOf(AnalysisSummary.NEEDS_REVIEW, AnalysisSummary.COMPLETE).forEach { state ->
            assertTrue(state, match(state, stopped).marksOpen)
            assertTrue("the list was made on another phone, in $state", match(state, null).marksOpen)
            assertFalse("the person has seen the end, in $state", match(state, stopped.copy(finished = true)).marksOpen)
            assertFalse("the person has confirmed it, in $state", match(state, stopped, confirmed = true).marksOpen)
            assertFalse("the analysis made this list, in $state", match(state, stopped, failure = null).marksOpen)
            assertTrue("a mark waits, in $state", match(state, stopped.serve(70_000)!!.finish(75_000, home)!!.copy(finished = true), confirmed = true).marksOpen)
            assertTrue("a serve has no end, in $state", match(state, stopped.serve(70_000), failure = null).marksOpen)
        }
        assertFalse("nothing is marked yet", match(AnalysisSummary.FAILED, stopped).marksOpen)
        assertFalse("another analysis runs", match(AnalysisSummary.PROCESSING, stopped.serve(70_000)).marksOpen)
    }

    @Test fun theSpeedBelongsToThePartOfTheMatchThatPlays() {
        assertTrue("between two rallies nothing is marked by the second", empty.fast)
        val open = empty.serve(5_000)!!
        assertFalse(open.fast)
        val quick = open.withSpeed(true)
        assertTrue(quick.fastPlay && quick.fastPause)
        assertFalse(quick.finish(9_000, home)!!.withSpeed(false).fastPause)
        assertTrue(quick.finish(9_000, home)!!.withSpeed(false).fastPlay)
    }

    @Test fun stepsStayInsideTheVideo() {
        assertEquals(0L, empty.step(3_000, -10_000))
        assertEquals(100_000L, empty.step(70_000, 60_000))
        assertEquals("the length is not known yet", 130_000L, Marking().step(70_000, 60_000))
    }

    @Test fun theScoreIsTheServersCountOfTheRalliesBefore() {
        fun rally(sequence: Int, start: Long, score: SetPoint?) = Rally("r$sequence", sequence, start, start + 5_000, false, Rally.VERIFIED, home, score)
        val list = RallyList(listOf(rally(1, 10_000, SetPoint(1, 1, 0)), rally(2, 30_000, SetPoint(1, 2, 0)), rally(3, 50_000, null)), 1, false, 100_000, emptyList())
        assertNull(list.scoreBefore(10_000))
        assertEquals(1, list.scoreBefore(30_000)!!.sequence)
        assertEquals("a rally without a winner ends the count", 2, list.scoreBefore(90_000)!!.sequence)
    }
}
