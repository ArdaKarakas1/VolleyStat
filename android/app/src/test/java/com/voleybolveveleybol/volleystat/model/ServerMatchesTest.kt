package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What becomes of the phone's records when the server names the matches of the account (ADR-0126). One group of tests for each rule. */
class ServerMatchesTest {
    private val video = LocalVideo("/data/rec.mp4", VideoSource.CAMERA, "rec.mp4", 5_000, "video/mp4", null, null, null, "/data/t.jpg")
    private fun check(id: String) = VideoCheck(id, VideoCheck.READY, null, 1920, 1080, 30.0, 60_000, "h264", emptyList(), sizeBytes = 5_000)
    private fun analysis(state: String, confirmed: Boolean = false) = AnalysisSummary("j1", state, mock = false, reviewOpen = 0, reviewTotal = 3, listConfirmed = confirmed)

    /** A match the server knows, as its list names it. */
    private val listed = ServerMatch("s1", "Ev", "Konuk", 100, "Final", "2026-12-01", "Salon", MatchKind.OFFICIAL, MatchRules(2, 21, 15))
    /** The same match on the phone that sends its video. */
    private val own = MatchRecord(
        "m1", "Ev Takımı", "Konuk Takım", 90, video, homeTeamId = "t1", awayTeamId = "t2", session = UploadSession("abc", "s1", "u1", 1_000), marking = Marking(atMs = 7_000),
    )
    /** The same match on a phone that has it from the list alone. */
    private val copy = merge(emptyList(), listOf(listed)).single()

    private val marked = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME")))

    /** An answer that came while nothing changed on the phone. */
    private fun merge(now: List<MatchRecord>, answer: List<ServerMatch>, uploading: String? = null, open: String? = null) =
        mergeServerMatches(now, now, answer, uploading, open).matches

    private fun asks(now: List<MatchRecord>, answer: List<ServerMatch> = emptyList(), uploading: String? = null) = mergeServerMatches(now, now, answer, uploading, null).ask

    // ----- A phone that does not know the match -----

    @Test fun aMatchThePhoneDoesNotKnowBecomesACopyOfTheServers() {
        assertEquals(
            MatchRecord(
                "s1", "Ev", "Konuk", 100, null, "Final", "2026-12-01", "Salon", MatchKind.OFFICIAL,
                session = UploadSession(serverMatchId = "s1", matchConfirmed = true), rules = MatchRules(2, 21, 15),
            ),
            copy,
        )
        val sent = merge(emptyList(), listOf(listed.copy(check = check("v1"), analysis = analysis(AnalysisSummary.COMPLETE)))).single()
        assertEquals(check("v1"), sent.check)
        assertEquals(MatchStatus.REPORT_READY, sent.status)
        assertNull("the server names no day, so the phone names none", merge(emptyList(), listOf(listed.copy(playedOn = null))).single().playedOn)
    }

    @Test fun theNewestMatchStandsFirstWhereverItComesFrom() {
        val now = listOf(own.copy(localId = "new", createdAtMs = 300, session = UploadSession()), own.copy(localId = "old", createdAtMs = 50, session = UploadSession()))
        val answer = listOf(listed.copy(id = "s4", createdAtMs = 400), listed.copy(id = "s2", createdAtMs = 200), listed.copy(id = "s3", createdAtMs = 200), listed.copy(id = "s0", createdAtMs = 10))
        assertEquals(listOf("s4", "new", "s2", "s3", "old", "s0"), merge(now, answer).map { it.localId })
    }

    // ----- Rule 1: a record without a video is a copy -----

    @Test fun everyServerFieldOfACopyIsTheServers() {
        val sending = merge(emptyList(), listOf(listed.copy(uploadId = "u1", sentBytes = 4_000)))
        assertEquals(MatchStatus.UPLOAD_UNFINISHED, sending.single().status)
        assertEquals(UploadSession(serverMatchId = "s1", uploadId = "u1", sentBytes = 4_000, matchConfirmed = true), sending.single().session)
        assertEquals("the server gave the upload up after its day", MatchStatus.NO_SERVER_VIDEO, merge(sending, listOf(listed)).single().status)

        val changed = listed.copy(homeTeam = "Yeni Ad", name = null, venue = null, check = check("v2"), analysis = analysis(AnalysisSummary.PROCESSING), rules = MatchRules.FIVB)
        val after = merge(sending.map { it.copy(marking = marked, noAccess = true, gone = true) }, listOf(changed)).single()
        assertEquals("only the marks are the person's", merge(emptyList(), listOf(changed)).single().copy(marking = marked), after)
        assertNull("an analysis the server no longer has", merge(listOf(after), listOf(changed.copy(analysis = null))).single().analysis)
    }

    @Test fun aCopyGoesWithTheMatch() {
        assertEquals(emptyList<MatchRecord>(), merge(listOf(copy), emptyList()))
        assertEquals("an unfinished upload too", emptyList<MatchRecord>(), merge(listOf(copy.copy(session = copy.session.copy(uploadId = "u1"))), emptyList()))
        assertEquals("a place in the video is no work", emptyList<MatchRecord>(), merge(listOf(copy.copy(marking = Marking(atMs = 5_000))), emptyList()))
    }

    /** Neither an open serve nor a mark the server refused counts as waiting, and the person would lose both. */
    @Test fun aCopyWithARallyThatIsOnNoListStays() {
        listOf(marked, Marking(openServeMs = 1_000), Marking(marks = listOf(RallyMark(1_000, 9_000, null, refused = "RALLY_OVERLAP")))).forEach { marking ->
            assertEquals(listOf(copy.copy(marking = marking)), merge(listOf(copy.copy(marking = marking)), emptyList()))
        }
    }

    @Test fun aCopyStaysWhileOneOfItsScreensIsOpen() {
        assertEquals(listOf(copy), merge(listOf(copy), emptyList(), open = "s1"))
        assertEquals("the next round finds no screen", emptyList<MatchRecord>(), merge(listOf(copy), emptyList(), open = null))
    }

    // ----- Rule 2: a record with a video keeps what is the phone's -----

    @Test fun aRecordWithAVideoTakesTheCheckItLacksAndNothingElseOfTheMatch() {
        val after = merge(listOf(own), listOf(listed.copy(uploadId = "u9", sentBytes = 9, check = check("v1"), analysis = analysis(AnalysisSummary.QUEUED)))).single()
        assertEquals(own.copy(session = own.session.copy(matchConfirmed = true), check = check("v1"), analysis = analysis(AnalysisSummary.QUEUED)), after)
    }

    @Test fun aRecordWithAVideoTakesTheAnalysisOfTheSameVideoAlone() {
        val sent = own.copy(session = own.session.copy(matchConfirmed = true), check = check("v1"), analysis = analysis(AnalysisSummary.PROCESSING))
        assertEquals(AnalysisSummary.COMPLETE, merge(listOf(sent), listOf(listed.copy(check = check("v1"), analysis = analysis(AnalysisSummary.COMPLETE)))).single().analysis!!.state)
        assertEquals("the analysis of another video", sent, merge(listOf(sent), listOf(listed.copy(check = check("v2"), analysis = analysis(AnalysisSummary.COMPLETE)))).single())
    }

    @Test fun aListConfirmedOnAnotherPhoneFinishesTheMarkingHere() {
        val sent = own.copy(check = check("v1"), analysis = analysis(AnalysisSummary.COMPLETE), marking = Marking(atMs = 5_000))
        val answer = listed.copy(check = check("v1"), analysis = analysis(AnalysisSummary.COMPLETE, confirmed = true))
        assertTrue(merge(listOf(sent), listOf(answer)).single().marking!!.finished)
        assertTrue("on a copy too", merge(listOf(copy.copy(marking = Marking(atMs = 5_000))), listOf(answer)).single().marking!!.finished)
        val corrected = answer.copy(analysis = analysis(AnalysisSummary.COMPLETE))
        assertTrue("a later correction does not open it again", merge(merge(listOf(sent), listOf(answer)), listOf(corrected)).single().marking!!.finished)
    }

    @Test fun aMatchTheServerShowsAgainLosesBothMarks() {
        val after = merge(listOf(own.copy(noAccess = true, gone = true, check = check("v1"))), listOf(listed.copy(check = check("v1")))).single()
        assertFalse(after.noAccess)
        assertFalse(after.gone)
    }

    // ----- Rule 3: the phone knows more than the answer -----

    @Test fun aRecordThatChangedSinceTheQuestionWaitsForTheNextRound() {
        val answer = listOf(listed.copy(analysis = analysis(AnalysisSummary.PROCESSING), check = check("v1")))
        val before = own.copy(check = check("v1"), analysis = analysis(AnalysisSummary.PROCESSING))
        val now = before.copy(analysis = analysis(AnalysisSummary.COMPLETE))
        assertEquals("the status screen has read the end meanwhile", listOf(now), mergeServerMatches(listOf(now), listOf(before), answer, null, null).matches)
        val removed = mergeServerMatches(listOf(copy.copy(marking = Marking(atMs = 1))), listOf(copy), emptyList(), null, null)
        assertEquals("a copy that changed does not go either", 1, removed.matches.size)
        assertEquals("and nobody asks about it", emptyList<String>(), removed.ask)
    }

    @Test fun aMatchWhoseUploadRunsIsLeftAlone() {
        val answer = listOf(listed.copy(check = check("v1")))
        assertEquals(listOf(own), merge(listOf(own), answer, uploading = "m1"))
        assertEquals(emptyList<String>(), asks(listOf(own), uploading = "m1"))
    }

    @Test fun aMatchThePersonRemovedDuringTheQuestionDoesNotComeBack() {
        assertEquals(emptyList<MatchRecord>(), mergeServerMatches(emptyList(), listOf(own), listOf(listed), null, null).matches)
        assertEquals("nor does a copy", emptyList<MatchRecord>(), mergeServerMatches(emptyList(), listOf(copy), listOf(listed), null, null).matches)
        val begun = own.copy(session = UploadSession("abc", "s1"))
        assertEquals("a match begun during the question is no unknown one", listOf(begun), mergeServerMatches(listOf(begun), emptyList(), listOf(listed), null, null).matches)
    }

    // ----- Rule 4: a match that stays and is not in the answer -----

    @Test fun theAppAsksByNameForEveryMatchTheServerOnceConfirmed() {
        val sent = own.copy(check = check("v1"))
        val refused = own.copy(localId = "m2", session = UploadSession("abc", "s2", matchConfirmed = true))
        val left = copy.copy(localId = "s3", session = copy.session.copy(serverMatchId = "s3"), marking = marked)
        val hidden = own.copy(localId = "m4", session = UploadSession("abc", "s4"), check = check("v4"), noAccess = true)
        val now = listOf(sent, refused, left, hidden)
        val merged = mergeServerMatches(now, now, emptyList(), null, null)
        assertEquals("nothing is guessed", now, merged.matches)
        assertEquals(listOf("m1", "m2", "s3", "m4"), merged.ask)
        assertEquals("the list names it", emptyList<String>(), asks(listOf(sent), listOf(listed)))
    }

    @Test fun nobodyAsksAboutAMatchTheServerNeverConfirmedOrIsKnownToHaveLost() {
        assertEquals("never sent", emptyList<String>(), asks(listOf(own.copy(session = UploadSession()))))
        assertEquals("the phone chose the id and got no answer", emptyList<String>(), asks(listOf(own.copy(session = UploadSession("abc", "s1")))))
        assertEquals(emptyList<String>(), asks(listOf(own.copy(check = check("v1")).lost(), own.copy(localId = "m2").lost())))
    }

    @Test fun aLostMatchKeepsWhatIsThePersonsAndNamesNoByteOnTheServer() {
        val lost = own.copy(noAccess = true, marking = marked).lost()
        assertEquals(own.copy(marking = marked, gone = true, session = UploadSession("abc", "s1")), lost)
        assertFalse("the next tap makes the match again without a question", lost.onServer)
    }

    // ----- Rule 5: one record for each match -----

    @Test fun aCopyGivesWayToTheRecordWithTheVideoAndLeavesItsMarks() {
        val answer = listOf(listed)
        val after = merge(listOf(copy.copy(marking = marked), own.copy(marking = null)), answer)
        assertEquals("m1", after.single().localId)
        assertEquals("t1", after.single().homeTeamId)
        assertEquals(marked, after.single().marking)

        val both = merge(listOf(copy.copy(marking = Marking(marks = marked.marks, openServeMs = 20_000)), own.copy(marking = Marking(marks = listOf(RallyMark(11_000, 12_000, null)), atMs = 3))), answer).single().marking!!
        assertEquals("no rally of either is lost", setOf(1_000L, 11_000L), both.marks.map { it.startMs }.toSet())
        assertEquals(20_000L, both.openServeMs)
    }

    @Test fun twoRecordsWithAVideoBothStay() {
        val other = own.copy(localId = "m2", video = video.copy(location = "/data/other.mp4"))
        assertEquals(listOf("m1", "m2"), merge(listOf(own, other), listOf(listed)).map { it.localId })
    }

    // ----- Every answer -----

    @Test fun theSameAnswerTwiceChangesNothing() {
        val answer = listOf(
            listed.copy(id = "s9", createdAtMs = 900, uploadId = "u9", sentBytes = 9), listed.copy(check = check("v1"), analysis = analysis(AnalysisSummary.COMPLETE, confirmed = true)),
            listed.copy(id = "s8", createdAtMs = 100),
        )
        val once = merge(listOf(own, own.copy(localId = "m7", session = UploadSession("x", "s7"), check = check("v7"))), answer)
        assertEquals(4, once.size)
        assertEquals(once, merge(once, answer))
    }
}
