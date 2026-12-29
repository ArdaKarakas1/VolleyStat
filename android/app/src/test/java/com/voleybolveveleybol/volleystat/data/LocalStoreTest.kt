package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchKind
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.status
import com.voleybolveveleybol.volleystat.model.teamNamesValid
import com.voleybolveveleybol.volleystat.model.uploadFormat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private val unknownVideo = LocalVideo("content://picked/1", VideoSource.GALLERY, "maç.mp4", 1234, null, null, null, null, null)
    private val knownVideo = LocalVideo("/data/rec.mp4", VideoSource.CAMERA, "rec.mp4", 5_000_000_000, "video/mp4", 5_400_000, 1920, 1080, "/data/t.jpg")

    private fun check(status: String) = VideoCheck("v", status, null, null, null, null, null, null, emptyList())

    @Test fun everythingSurvivesARestartAndUnknownStaysUnknown() {
        val file = File(folder.root, "state.json")
        val state = StoredState(
            draft = Draft("Hazırlık", "2026-11-12", "Salon", MatchKind.OFFICIAL, "A Takımı", "B Takımı", "t1", null, unknownVideo, "/data/pending.mp4",
                EarlyEnd.SPACE, rules = MatchRules(2, 21, 15)),
            teams = listOf(
                Team("t1", "A Takımı", listOf(Player("p1", "Birinci Oyuncu", 7), Player("p2", "", null))),
                Team("t2", "B Takımı"),
            ),
            matches = listOf(
                MatchRecord("m1", "Ev", "Konuk", 10, knownVideo, "Final", "2026-11-01", "Salon", MatchKind.OFFICIAL, "t1", "t2",
                    UploadSession("abc", "srv", "up", 77),
                    VideoCheck("v1", VideoCheck.QUARANTINED, "VIDEO_CORRUPT", null, null, null, null, null, emptyList()), 99,
                    rules = MatchRules(2, 25, 25)),
                MatchRecord("m2", "Bir", "İki", 20, unknownVideo, check = check(VideoCheck.READY), checkedAtMs = 5,
                    analysis = AnalysisSummary("job", AnalysisSummary.NEEDS_REVIEW, mock = true, reviewOpen = 3, reviewTotal = 9, listConfirmed = true), noAccess = true),
                MatchRecord("m3", "Üç", "Dört", 30, unknownVideo),
                MatchRecord("m4", "Beş", "Altı", 40, unknownVideo, marking = marking),
            ),
        )
        LocalStore(file).save(state)
        val loaded = LocalStore(file).load()
        assertEquals(state, loaded)
        assertNull("a duration nobody read must not come back as 0", loaded.draft.video!!.durationMs)
        assertNull(loaded.matches[0].check!!.width)
        assertNull("a player without a number keeps no number", loaded.teams[0].players[1].jersey)
        assertNull(loaded.matches[2].session.uploadId)
        assertNull(loaded.matches[2].name)
        assertFalse("a match the server never refused carries no mark", loaded.matches[0].noAccess)
    }

    private val marking = Marking(
        marks = listOf(
            RallyMark(10_000, 22_000, "HOME", asked = true, jobId = "j1", rallyId = "r1", decisionKey = "k1"),
            RallyMark(40_000, 55_000, null, refused = "RALLY_OVERLAP"),
            RallyMark(60_000, 61_500, "AWAY"),
        ),
        openServeMs = 70_250, atMs = 71_000, fastPause = false, fastPlay = true, jobId = "j1", listVersion = 12, durationMs = 6_000_000,
        listed = listOf(Span(0, 9_000), Span(10_000, 22_000, rejected = true)), finished = true,
    )

    /** A match of the account that this phone knows from the server's list alone. */
    private val copy = MatchRecord(
        "srv-9", "Yedi", "Sekiz", 15, null, playedOn = "2026-12-01", session = UploadSession(serverMatchId = "srv-9", matchConfirmed = true),
        check = check(VideoCheck.READY).copy(sizeBytes = 5_000_000_000), marking = marking,
        analysis = AnalysisSummary("job-9", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 0, listConfirmed = true), rules = MatchRules(2, 21, 15),
    )

    /** What a person can lose: rosters with names, an unfinished setup, answers, and matches with their videos and marks. */
    private val ofThePerson = StoredState(
        draft = Draft("Hazırlık", "2026-11-12", "Salon", MatchKind.OFFICIAL, "A Takımı", "B Takımı", "t1", null, unknownVideo, rules = MatchRules(2, 21, 15)),
        teams = listOf(Team("t1", "A Takımı", listOf(Player("p1", "Birinci Oyuncu", 7)))), detailQuestions = false, earlyEnds = mapOf("rec.mp4" to EarlyEnd.SPACE),
        matches = listOf(
            MatchRecord("m1", "Ev", "Konuk", 30, knownVideo, "Final", "2026-11-01", "Salon", MatchKind.OFFICIAL, "t1", "t2", UploadSession("abc", "srv", "up", 77), marking = marking),
            MatchRecord("m2", "Bir", "İki", 10, unknownVideo, session = UploadSession("def", "srv-2", "up-2", 1234), check = check(VideoCheck.READY), checkedAtMs = 5, noAccess = true,
                analysis = AnalysisSummary("job", AnalysisSummary.NEEDS_REVIEW, mock = true, reviewOpen = 3, reviewTotal = 9)),
        ),
    )

    @Test fun aMatchWithoutAVideoOnThePhoneSurvivesARestartAtItsPlace() {
        val file = File(folder.root, "state.json")
        val state = ofThePerson.copy(matches = listOf(ofThePerson.matches[0], copy, ofThePerson.matches[1]))
        LocalStore(file).save(state)
        assertEquals("the newest first, as before the restart", state, LocalStore(file).load())
    }

    @Test fun whatTheServerSaidAboutAMatchSurvivesARestart() {
        val file = File(folder.root, "state.json")
        val lost = MatchRecord("m1", "Ev", "Konuk", 30, knownVideo, session = UploadSession("abc", "srv"), gone = true)
        val refused = MatchRecord("m2", "Bir", "İki", 20, unknownVideo, session = UploadSession("def", "srv-2", matchConfirmed = true))
        LocalStore(file).save(StoredState(matches = listOf(lost, refused)))
        assertEquals(listOf(lost, refused), LocalStore(file).load().matches)
    }

    @Test fun anAccountFileOfApp0103LoadsEqual() {
        val file = File(folder.root, "state.json")
        LocalStoreOf0103(file).save(ofThePerson)
        assertEquals(ofThePerson, LocalStore(file).load())
    }

    /** An older app sets a file aside whose matches it can not read, and with it every roster and every mark. */
    @Test fun app0103ReadsWhatThisAppWritesWithEverythingOfThePersonInIt() {
        val file = File(folder.root, "state.json")
        LocalStore(file).save(ofThePerson.copy(matches = listOf(ofThePerson.matches[0], copy.copy(marking = null), ofThePerson.matches[1])))
        assertEquals("it knows no match without a video, and loses nothing else", ofThePerson, LocalStoreOf0103(file).load())
        assertEquals("nothing was set aside", 0, folder.root.listFiles { f -> f.name.contains(".unreadable-") }!!.size)
    }

    @Test fun aMarkThatWaitsForThePersonWaitsForNobodyAfterARestart() {
        val file = File(folder.root, "state.json")
        val held = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME", held = true)))
        LocalStore(file).save(StoredState(matches = listOf(MatchRecord("m1", "Ev", "Konuk", 10, unknownVideo, marking = held))))
        assertEquals("a dead app can not take a mark back, so it goes to the server", listOf(RallyMark(1_000, 9_000, "HOME")), LocalStore(file).load().matches.single().marking!!.marks)
    }

    /** A file from before the marking screen has no such field, and one that is broken costs neither the match nor the file. */
    @Test fun aFileWithoutMarksOrWithBrokenOnesLosesNoMatch() {
        val file = File(folder.root, "state.json")
        LocalStore(file).save(StoredState(matches = listOf(MatchRecord("m1", "Ev", "Konuk", 10, unknownVideo, marking = marking))))
        val json = JSONObject(file.readText())
        val match = json.getJSONArray("matches").getJSONObject(0)
        match.remove("marking")
        file.writeText(json.toString())
        assertNull(LocalStore(file).load().matches.single().marking)
        match.put("marking", JSONObject().put("marks", JSONArray(listOf("no mark"))))
        file.writeText(json.toString())
        assertNull(LocalStore(file).load().matches.single().marking)
        assertEquals("m1", LocalStore(file).load().matches.single().localId)
    }

    @Test fun theAnswerAboutTheDetailQuestionsIsKeptAndAFileWithoutOneLeavesItOpen() {
        val file = File(folder.root, "state.json")
        listOf(null, true, false).forEach { answer ->
            LocalStore(file).save(StoredState(teams = listOf(Team("t1", "A Takımı")), detailQuestions = answer))
            assertEquals(answer, LocalStore(file).load().detailQuestions)
            // A file of an earlier version has no such key.
            assertEquals(answer != null, "detailQuestions" in file.readText())
        }
        // An answer this version can not read is no answer. The matches and rosters of the file stay.
        file.writeText(file.readText().replace("\"detailQuestions\":false", "\"detailQuestions\":\"SOMETIMES\""))
        assertNull(LocalStore(file).load().detailQuestions)
        assertEquals("A Takımı", LocalStore(file).load().teams.single().name)
    }

    @Test fun theEndOfARecordingIsKeptAndAnOldFileSaysNothingAboutIt() {
        val file = File(folder.root, "state.json")
        EarlyEnd.entries.forEach { reason ->
            LocalStore(file).save(StoredState(draft = Draft(video = knownVideo.copy(earlyEnd = reason), pendingCapturePath = "/data/p.mp4", pendingEarlyEnd = reason)))
            assertEquals(reason, LocalStore(file).load().draft.video!!.earlyEnd)
            assertEquals(reason, LocalStore(file).load().draft.pendingEarlyEnd)
        }
        // A reason this version does not know, from a newer app or an older one.
        LocalStore(file).save(StoredState(draft = Draft(video = knownVideo.copy(earlyEnd = EarlyEnd.SPACE), pendingCapturePath = "/data/p.mp4", pendingEarlyEnd = EarlyEnd.SPACE)))
        file.writeText(file.readText().replace("\"SPACE\"", "\"CAMERA\""))
        assertEquals(EarlyEnd.UNKNOWN, LocalStore(file).load().draft.video!!.earlyEnd)
        assertEquals(EarlyEnd.UNKNOWN, LocalStore(file).load().draft.pendingEarlyEnd)
        // What the app wrote before it knew of the mark.
        LocalStore(file).save(StoredState(draft = Draft(video = knownVideo, pendingCapturePath = "/data/p.mp4")))
        assertFalse(file.readText().contains("arlyEnd"))
        assertNull(LocalStore(file).load().draft.video!!.earlyEnd)
        assertNull(LocalStore(file).load().draft.pendingEarlyEnd)
    }

    @Test fun theMarksOfTheRecordingsAreKeptAndThoseOnTheVideosOfAnOlderFileCount() {
        val file = File(folder.root, "state.json")
        val marks = mapOf("kayit-1.mp4" to EarlyEnd.SPACE, "kayit-2.mp4" to EarlyEnd.UNKNOWN)
        LocalStore(file).save(StoredState(earlyEnds = marks))
        assertEquals(marks, LocalStore(file).load().earlyEnds)
        assertEquals(marks, LocalStore(file).load().knownEarlyEnds())

        // A file from before the list marks the video of the setup alone. A gallery video is no recording of the app.
        val recorded = knownVideo.copy(source = VideoSource.CAMERA, fileName = "kayit-3.mp4", earlyEnd = EarlyEnd.SIZE_LIMIT)
        LocalStore(file).save(StoredState(draft = Draft(video = recorded)))
        assertEquals(emptyMap<String, EarlyEnd>(), LocalStore(file).load().earlyEnds)
        assertEquals(mapOf("kayit-3.mp4" to EarlyEnd.SIZE_LIMIT), LocalStore(file).load().knownEarlyEnds())
        LocalStore(file).save(StoredState(draft = Draft(video = recorded.copy(source = VideoSource.GALLERY))))
        assertEquals(emptyMap<String, EarlyEnd>(), LocalStore(file).load().knownEarlyEnds())
        // The same version ended while its setup still waited for the recording: only the setup knows how that one ended.
        LocalStore(file).save(StoredState(draft = Draft(video = recorded, pendingCapturePath = "/data/recordings/kayit-4.mp4", pendingEarlyEnd = EarlyEnd.SPACE)))
        assertEquals(mapOf("kayit-3.mp4" to EarlyEnd.SIZE_LIMIT, "kayit-4.mp4" to EarlyEnd.SPACE), LocalStore(file).load().knownEarlyEnds())
        LocalStore(file).save(StoredState(draft = Draft(pendingCapturePath = "/data/recordings/kayit-4.mp4")))
        assertEquals("the person ended this one", emptyMap<String, EarlyEnd>(), LocalStore(file).load().knownEarlyEnds())
    }

    @Test fun aFileWrittenByVersion0_5LoadsWithTheFivbRule() {
        // What app 0.5.0 wrote: no rule on the draft and none on the match. Those matches were counted with the FIVB rule.
        val file = File(folder.root, "state.json").apply {
            writeText(
                """{"version": 2, "draft": {"homeTeam": "A Takımı"},
                   "matches": [{"localId": "m1", "homeTeam": "Ev", "awayTeam": "Konuk", "createdAtMs": 10,
                                "video": {"location": "/data/rec.mp4", "source": "CAMERA", "fileName": "rec.mp4", "sizeBytes": 10}}]}"""
            )
        }
        val loaded = LocalStore(file).load()
        assertEquals(MatchRules.FIVB, loaded.draft.rules)
        assertEquals(MatchRules.FIVB, loaded.matches.single().rules)
        assertEquals("A Takımı", loaded.draft.homeTeam)
        assertEquals("nothing was set aside", 0, folder.root.listFiles { f -> f.name.contains(".unreadable-") }!!.size)
    }

    @Test fun aRuleThatIsNotOfferedFallsBackToFivbAndCostsNoOtherMatch() {
        // A rule the server would refuse could never be sent, so the upload of that match would be stuck for good.
        val file = File(folder.root, "state.json").apply {
            writeText(
                """{"version": 2, "draft": {"rules": {"setsToWin": 2, "setTarget": 11, "decidingSetTarget": 15}},
                   "matches": [
                     {"localId": "m1", "homeTeam": "Ev", "awayTeam": "Konuk", "createdAtMs": 10,
                      "video": {"location": "/a.mp4", "source": "CAMERA", "fileName": "a.mp4", "sizeBytes": 10},
                      "rules": {"setsToWin": 2, "setTarget": 21}},
                     {"localId": "m2", "homeTeam": "Bir", "awayTeam": "İki", "createdAtMs": 20,
                      "video": {"location": "/b.mp4", "source": "CAMERA", "fileName": "b.mp4", "sizeBytes": 10},
                      "rules": {"setsToWin": 2, "setTarget": 21, "decidingSetTarget": 15}}]}"""
            )
        }
        val loaded = LocalStore(file).load()
        assertEquals(MatchRules.FIVB, loaded.draft.rules)
        assertEquals(listOf(MatchRules.FIVB, MatchRules(2, 21, 15)), loaded.matches.map { it.rules })
        assertEquals(0, folder.root.listFiles { f -> f.name.contains(".unreadable-") }!!.size)
    }

    @Test fun anUnreadableFileIsSetAsideNotDeleted() {
        val file = File(folder.root, "state.json").apply { writeText("{ not json") }
        assertEquals(StoredState(), LocalStore(file).load())
        assertFalse(file.exists())
        assertEquals(1, folder.root.listFiles { f -> f.name.startsWith("state.json.unreadable-") }!!.size)
    }

    @Test fun matchStatusFollowsTheFileCheckAndTheJob() {
        fun status(file: String?, job: String? = null) = MatchRecord(
            "m", "A1", "B1", 0, unknownVideo, check = file?.let(::check),
            analysis = job?.let { AnalysisSummary("j", it, false, 0, 0) },
        ).status
        assertEquals(MatchStatus.UPLOAD_PENDING, status(null))
        assertEquals(MatchStatus.FILE_REJECTED, status("QUARANTINED"))
        assertEquals(MatchStatus.FILE_UNVERIFIED, status("STORED_UNVALIDATED"))
        assertEquals(MatchStatus.FILE_ACCEPTED, status("READY"))
        assertEquals(MatchStatus.ANALYZING, status("READY", "QUEUED"))
        assertEquals(MatchStatus.ANALYZING, status("READY", "PROCESSING"))
        assertEquals(MatchStatus.NEEDS_REVIEW, status("READY", "NEEDS_REVIEW"))
        assertEquals(MatchStatus.REPORT_READY, status("READY", "COMPLETE"))
        assertEquals(MatchStatus.ANALYSIS_FAILED, status("READY", "FAILED"))
        assertEquals("a cancelled job started and stopped", MatchStatus.ANALYSIS_FAILED, status("READY", "CANCELLED"))
        assertEquals("a job never upgrades a rejected file", MatchStatus.FILE_REJECTED, status("QUARANTINED", "COMPLETE"))
    }

    @Test fun aMatchWithoutAVideoOnThePhoneWaitsForNoUploadHere() {
        val known = MatchRecord("srv", "A1", "B1", 0, null, session = UploadSession(serverMatchId = "srv"))
        assertEquals("another phone has begun an upload", MatchStatus.UPLOAD_UNFINISHED, known.copy(session = known.session.copy(uploadId = "up")).status)
        assertEquals("the server has neither a video nor an upload", MatchStatus.NO_SERVER_VIDEO, known.status)
        assertEquals("with a video on the server it is a match as any other", MatchStatus.FILE_ACCEPTED, known.copy(check = check(VideoCheck.READY)).status)
    }

    @Test fun aMatchTheServerNoLongerHasSaysSoUnlessItsVideoWaitsOnThePhone() {
        val sent = MatchRecord("m", "A1", "B1", 0, unknownVideo, check = check(VideoCheck.READY), gone = true,
            analysis = AnalysisSummary("j", AnalysisSummary.COMPLETE, false, 0, 0))
        assertEquals(MatchStatus.GONE, sent.status)
        assertEquals(MatchStatus.GONE, sent.copy(video = null).status)
        assertEquals("the video is here and can be sent again", MatchStatus.UPLOAD_PENDING, sent.copy(check = null).status)
    }

    @Test fun matchTitleFallsBackToTheTeams() {
        assertEquals("A1 - B1", MatchRecord("m", "A1", "B1", 0, unknownVideo).title)
        assertEquals("A1 - B1", MatchRecord("m", "A1", "B1", 0, unknownVideo, name = "  ").title)
        assertEquals("Hazırlık", MatchRecord("m", "A1", "B1", 0, unknownVideo, name = "Hazırlık").title)
    }

    @Test fun teamNamesFollowTheServerRules() {
        assertTrue(teamNamesValid(" Takım A ", "Takım B"))
        assertFalse(teamNamesValid("A ", "Takım B"))
        assertFalse(teamNamesValid("Takım A", "takım a "))
        assertFalse(teamNamesValid("x".repeat(81), "Takım B"))
    }

    @Test fun uploadFormatPrefersTheReportedTypeOverTheName() {
        assertEquals("mov", uploadFormat("video/quicktime", "clip.mp4")!!.extension)
        assertEquals("video/webm", uploadFormat(null, "Maç Videosu.WEBM")!!.mimeType)
        assertEquals("mp4", uploadFormat("application/octet-stream", "x.mp4")!!.extension)
        assertNull(uploadFormat("video/3gpp", "eski.3gp"))
        assertNull(uploadFormat(null, "adsız"))
    }
}
