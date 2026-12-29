package com.voleybolveveleybol.volleystat.ui

import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import com.voleybolveveleybol.volleystat.ui.screens.RecordingsSection
import com.voleybolveveleybol.volleystat.ui.screens.RecordingActions
import com.voleybolveveleybol.volleystat.data.HalfFile
import com.voleybolveveleybol.volleystat.data.CopyResult
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.RecordingFile
import com.voleybolveveleybol.volleystat.RecordingCopy
import com.voleybolveveleybol.volleystat.ui.screens.ScoreCheckDialog
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ActivityScenario
import com.voleybolveveleybol.volleystat.BlockedRead
import com.voleybolveveleybol.volleystat.TeamLogo
import com.voleybolveveleybol.volleystat.SourceProblem
import com.voleybolveveleybol.volleystat.model.BlockedMember
import com.voleybolveveleybol.volleystat.ui.screens.TeamBlockedScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamJerseyScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamSettingsScreen
import androidx.compose.ui.graphics.asImageBitmap
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.CorrectionProblem
import com.voleybolveveleybol.volleystat.RalliesLoad
import com.voleybolveveleybol.volleystat.model.EditTarget
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.SetPoint
import com.voleybolveveleybol.volleystat.model.gapTarget
import com.voleybolveveleybol.volleystat.model.rallyTarget
import com.voleybolveveleybol.volleystat.ui.screens.RalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.RallyEditorScreen
import com.voleybolveveleybol.volleystat.AccountChange
import com.voleybolveveleybol.volleystat.AccountUi
import com.voleybolveveleybol.volleystat.LegacyQuestion
import com.voleybolveveleybol.volleystat.data.AttemptScope
import com.voleybolveveleybol.volleystat.data.AuthProblem
import com.voleybolveveleybol.volleystat.data.PasswordRule
import com.voleybolveveleybol.volleystat.data.SignupClosedReason
import com.voleybolveveleybol.volleystat.data.SignupMode
import com.voleybolveveleybol.volleystat.ui.screens.DeleteAccountScreen
import com.voleybolveveleybol.volleystat.ui.screens.LegacyScreen
import com.voleybolveveleybol.volleystat.ui.screens.PasswordChangeScreen
import com.voleybolveveleybol.volleystat.ui.screens.LoginScreen
import com.voleybolveveleybol.volleystat.ui.screens.RegisterScreen
import com.voleybolveveleybol.volleystat.ui.screens.ServerSection
import com.voleybolveveleybol.volleystat.ui.screens.StartScreen
import com.voleybolveveleybol.volleystat.AppUiState
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.MatchList
import com.voleybolveveleybol.volleystat.MarkTrouble
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.ReportLoad
import com.voleybolveveleybol.volleystat.UploadProgress
import com.voleybolveveleybol.volleystat.UploadRefusal
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.data.AccountUser
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.model.AnalysisJob
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Coverage
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.MatchPart
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchKind
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.PlayerLine
import com.voleybolveveleybol.volleystat.model.RecordingRoom
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewDeck
import com.voleybolveveleybol.volleystat.model.RoomLimit
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.Settings
import com.voleybolveveleybol.volleystat.model.StatValue
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.TeamStats
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.ui.screens.ClipPlaceholder
import com.voleybolveveleybol.volleystat.ui.screens.GuideScreen
import com.voleybolveveleybol.volleystat.ui.screens.HomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.ConfirmDialog
import com.voleybolveveleybol.volleystat.ui.screens.MarkRalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchTeamsScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchesScreen
import com.voleybolveveleybol.volleystat.ui.screens.PlayersScreen
import com.voleybolveveleybol.volleystat.ui.screens.ProfileScreen
import com.voleybolveveleybol.volleystat.ui.screens.RecordOverlay
import com.voleybolveveleybol.volleystat.ui.screens.RecordPermissionScreen
import com.voleybolveveleybol.volleystat.ui.screens.RecordUi
import com.voleybolveveleybol.volleystat.ui.screens.MatchRulesScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReportScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReviewScreen
import com.voleybolveveleybol.volleystat.ui.screens.StatusScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamRosterScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamsScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamSeatsScreen
import com.voleybolveveleybol.volleystat.TeamsUi
import com.voleybolveveleybol.volleystat.data.TeamProblem
import com.voleybolveveleybol.volleystat.model.Schedule
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.SeatCount
import com.voleybolveveleybol.volleystat.model.SeatCounts
import com.voleybolveveleybol.volleystat.model.TeamInfo
import com.voleybolveveleybol.volleystat.model.TeamMember
import com.voleybolveveleybol.volleystat.model.TeamRole
import com.voleybolveveleybol.volleystat.ui.screens.VideoCheckScreen
import com.voleybolveveleybol.volleystat.ui.screens.VideoSourceScreen
import com.voleybolveveleybol.volleystat.ui.screens.WelcomeScreen
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.voleybolveveleybol.volleystat.part

/**
 * Renders every screen in its main states with fixed, invented data. The images are the visual
 * record of the design; names and numbers here are placeholders and mean nothing.
 *
 * Record with: ./gradlew :app:testDebugUnitTest -Proborazzi.test.record=true
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    /**
     * A screenshot is a still. With animations on, a screen that shows a spinner asks for a new frame
     * after every frame, and the test runtime, which serves every frame at once, never comes to rest.
     * Whether that happens depended on which test ran before, so the screenshots turn animations off.
     */
    @Before fun noAnimations() {
        val global = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        android.provider.Settings.Global.putFloat(ApplicationProvider.getApplicationContext<Context>().contentResolver, global, 0f)
    }

    /** 83 minutes at the rate the app asks its recorder for. */
    private val video = LocalVideo("/data/kayit.mp4", VideoSource.CAMERA, "kayit-1731400000.mp4", 3_110_000_000, "video/mp4", 4_980_000, 1920, 1080, null)
    private val accepted = VideoCheck("v1", VideoCheck.READY, null, 1920, 1080, 30.0, 4_980_000, "h264", emptyList())
    private val players = listOf(Player("p1", "Birinci Oyuncu", 4), Player("p2", "İkinci Oyuncu", 7), Player("p3", "", 9), Player("p4", "Dördüncü Oyuncu", 12))
    private val teams = listOf(Team("t1", "A Takımı", players), Team("t2", "B Takımı", listOf(Player("p5", "Beşinci Oyuncu", 3))))

    private fun match(id: String, check: VideoCheck? = accepted, analysis: AnalysisSummary? = null, name: String? = null, session: UploadSession = UploadSession()) =
        MatchRecord(id, "A Takımı", "B Takımı", 1_731_400_000_000, video, name, "2026-11-12", "Örnek Salon", MatchKind.TRAINING, "t1", "t2", session, check, 1_731_403_000_000, analysis)

    private val uploading = match("m1", check = null, session = UploadSession("abc", "srv", "up", 1_337_000_000))
    private val reviewing = match("m2", analysis = AnalysisSummary("j1", AnalysisSummary.NEEDS_REVIEW, mock = true, reviewOpen = 11, reviewTotal = 18), name = "Hazırlık Maçı")
    private val finished = match("m3", analysis = AnalysisSummary("j2", AnalysisSummary.COMPLETE, mock = false, reviewOpen = 0, reviewTotal = 42))
    private fun teamMember(id: String, name: String, seat: Seat, jersey: Int?, role: TeamRole = TeamRole.MEMBER, joined: String = "2026-11-20T10:00:00Z") =
        TeamMember(id, name, jersey, role, seat, joined)

    private val squad = listOf(
        teamMember("u1", "Deniz Kaptan", Seat.STARTER, 7, TeamRole.CAPTAIN),
        teamMember("u2", "Ece Yıldız", Seat.STARTER, 9),
        teamMember("u3", "Fatma Er", Seat.STARTER, 11),
        teamMember("u4", "Gül Ak", Seat.STARTER, null, joined = "2026-11-22T18:00:00Z"),
        teamMember("u5", "Hale Su", Seat.SUBSTITUTE, 14, joined = "2026-11-22T19:00:00Z"),
    )

    /** A team as the server shows it; the seat counts follow [members]. */
    private fun serverTeam(
        id: String, name: String, role: TeamRole = TeamRole.CAPTAIN, members: List<TeamMember> = squad, substitutes: Int = 2, newJoins: Int? = 2,
        schedule: Schedule? = Schedule(2, "20:00"), tag: String = "K7Q2",
    ): TeamInfo {
        fun count(seats: Int, seat: Seat) = members.count { it.seat == seat }.let { SeatCount(seats, it, seats - it, 0) }
        return TeamInfo(
            id, "p-$id", name, tag, schedule, null, role, Seat.STARTER, 7, if (role == TeamRole.CAPTAIN) newJoins else null, members,
            SeatCounts(count(6, Seat.STARTER), count(substitutes, Seat.SUBSTITUTE)), if (role == TeamRole.CAPTAIN) 0 else null,
        )
    }

    private val captainTeam = serverTeam("s1", "Kuzey Spor")
    private val memberTeam = serverTeam("s2", "Güney Gençlik", role = TeamRole.MEMBER, tag = "M3XR", schedule = null)
    private val aloneTeam = serverTeam("s3", "Batı Voleybol", members = squad.take(1), newJoins = 0, tag = "B9TZ")

    private val state = AppUiState(
        serverTeams = TeamsUi(teams = listOf(captainTeam, memberTeam)),
        matches = listOf(uploading, reviewing, finished), teams = teams, settings = Settings(welcomeSeen = true, accountSeen = true, legacyHandled = true),
        account = AccountUi(user = AccountUser("user-1", "deneme", "Deneme")),
        upload = UploadProgress("m1", UploadPhase.SENDING, 1_337_000_000, 3_110_000_000, running = true),
    )

    private fun job(state: String, mock: Boolean = true, open: Int = 11, done: Long? = null, total: Long? = null, failure: String? = null) =
        AnalysisJob("j1", "v1", state, "DETECTING_RALLIES", done, total, if (mock) "demo" else "motion-baseline", if (mock) "MOCK" else "BASELINE", mock, failure, 18, open, 18)

    private fun card(type: String, options: List<String>, answer: String? = null, sequence: Int = 8) =
        ReviewCard("c$sequence$type", "r$sequence", sequence, type, if (type == ReviewCard.RALLY_WINNER) "SCORE" else "DETAIL", 441_000, 449_000, null, options, if (answer == null) "OPEN" else "ANSWERED", answer, 1)

    private val winnerOptions = listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE")
    private val report = MatchReport(
        "j1", "motion-baseline", "BASELINE", mock = false, verificationStatus = "PARTIALLY_VERIFIED",
        ralliesProposed = 42, ralliesVerified = 30, ralliesRejected = 2, ralliesUnresolved = 1, ralliesOpen = 9,
        scoreStatus = "PARTIAL", matches = listOf(part(SetScore(1, 25, 21, true), SetScore(2, 3, 4, false))),
        ralliesMayBeMissing = true,
        home = TeamStats(StatValue(28, "PARTIAL"), StatValue(11, "PARTIAL"), StatValue(3, "PARTIAL"), StatValue(2, "PARTIAL"), StatValue(null, "UNKNOWN")),
        away = TeamStats(StatValue(25, "PARTIAL"), StatValue(9, "PARTIAL"), StatValue(null, "UNKNOWN"), StatValue(1, "PARTIAL"), StatValue(4, "PARTIAL")),
        players = listOf(PlayerLine(true, 4, 6, 5, 1, 0), PlayerLine(true, 7, 4, 2, 1, 1), PlayerLine(true, 9, 3, 3, 0, 0), PlayerLine(false, 3, 5, 4, 0, 1)),
        unattributedHome = 15, unattributedAway = 20,
        coverage = listOf(Coverage("RALLY_WINNER", 40, 30), Coverage("TERMINAL_ACTION", 40, 22), Coverage("SCORER", 36, 18)),
        rules = MatchRules.FIVB,
    )

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        captureRoboImage("build/outputs/roborazzi/$name.png") { VolleyStatTheme(dark = dark) { content() } }
    }

    /**
     * A screen with a dialog open. A dialog has a window of its own, so the picture is taken of the whole screen with
     * every window, in an activity of its own.
     */
    private fun dialogShot(name: String, dark: Boolean = false, qualifiers: String? = null, fontScale: Float = 1f, content: @Composable () -> Unit) {
        qualifiers?.let { RuntimeEnvironment.setQualifiers(it) }
        RuntimeEnvironment.setFontScale(fontScale)
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { it.setContent { VolleyStatTheme(dark = dark) { content() } } }
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                captureScreenRoboImage("build/outputs/roborazzi/$name.png")
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("+w411dp-h891dp-port")
        }
    }

    /** An invented logo: a gradient with a ball and two letters, drawn in the test. No real picture. */
    private val fakeLogo: android.graphics.Bitmap by lazy {
        android.graphics.Bitmap.createBitmap(256, 256, android.graphics.Bitmap.Config.ARGB_8888).apply {
            val canvas = android.graphics.Canvas(this)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
            paint.shader = android.graphics.LinearGradient(0f, 0f, 256f, 256f, android.graphics.Color.rgb(48, 30, 120), android.graphics.Color.rgb(140, 90, 230), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, 256f, 256f, paint)
            paint.shader = null
            paint.color = android.graphics.Color.rgb(250, 200, 40)
            canvas.drawCircle(128f, 110f, 62f, paint)
            paint.color = android.graphics.Color.WHITE
            paint.textSize = 64f
            paint.textAlign = android.graphics.Paint.Align.CENTER
            paint.isFakeBoldText = true
            canvas.drawText("KS", 128f, 228f, paint)
        }
    }

    /** One screen on another device shape or text size, then back to the default phone. */
    private fun shotOn(name: String, qualifiers: String, fontScale: Float = 1f, dark: Boolean = false, content: @Composable () -> Unit) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(fontScale)
        try {
            shot(name, dark = dark, content = content)
        } finally {
            RuntimeEnvironment.setFontScale(1f)
            RuntimeEnvironment.setQualifiers("+w411dp-h891dp-port")
        }
    }

    @Test fun s01_welcome() = shot("01_acilis") { WelcomeScreen {} }

    @Test fun s02_home() {
        shot("02_ana_ekran") { HomeScreen(state, {}, {}, {}, {}, {}) }
        // The connection of the upload is lost, and a file the server accepted has no analysis yet.
        shot("02_ana_ekran_baglanti_bekliyor") {
            HomeScreen(state.copy(upload = state.upload!!.copy(connectionLost = true), matches = listOf(uploading, match("m4"), finished)), {}, {}, {}, {}, {})
        }
        shot("02_ana_ekran_bos") { HomeScreen(AppUiState(matchList = MatchList.READ), {}, {}, {}, {}, {}) }
        shot("02_ana_ekran_koyu", dark = true) { HomeScreen(state, {}, {}, {}, {}, {}) }
        // The keystore could not seal the session.
        shot("02_ana_ekran_oturum_saklanamadi") { HomeScreen(state.copy(account = state.account.copy(sessionNotKept = true)), {}, {}, {}, {}, {}) }
        // A setup the user left with nothing but a rule: its card names the rule.
        shot("02_ana_ekran_yarim_kurulum_kural") { HomeScreen(AppUiState(draft = Draft(rules = MatchRules(2, 21, 15))), {}, {}, {}, {}, {}) }
    }

    @Test fun tabs() {
        shot("maclar") { MatchesScreen(state, {}, {}) }
        // Slice B3: the server answered 403 for two matches, and their cards show that instead of
        // the analysis state the phone remembered before.
        val refused = state.copy(matches = state.matches.mapIndexed { index, match -> if (index < 2) match.copy(noAccess = true) else match })
        shot("maclar_erisim_yok") { MatchesScreen(refused, {}, {}) }
        shot("maclar_erisim_yok_koyu", dark = true) { MatchesScreen(refused, {}, {}) }
        shotOn("kucuk_buyuk_yazi_maclar_erisim_yok", "+w320dp-h568dp-port", fontScale = 1.5f) { MatchesScreen(refused, {}, {}) }
        shot("takim_kadro") { TeamRosterScreen(teams[0], { _, _ -> true }, {}, {}, {}) }
        shot("profil") { ProfileScreen(state, "0.10.0", {}, {}, {}, { true }) }
        // The privacy lines sit below the first screen; a tall window keeps all of them in one picture.
        shotOn("profil_gizlilik", "+w411dp-h2600dp-port") { ProfileScreen(state, "0.10.0", {}, {}, {}, { true }) }
    }

    /** The matches of the account on a phone that sent none of them, and what the app says while it has no answer. */
    @Test fun theMatchesOnAnotherPhone() {
        fun copy(of: MatchRecord, homeTeam: String) = of.copy(localId = homeTeam, homeTeam = homeTeam, video = null)
        val started = copy(match("s1", check = null, session = UploadSession("abc", "srv", "up", 1_337_000_000)), "Kuzey Gençlik")
        val empty = copy(match("s2", check = null, session = UploadSession("abc", "srv", null, 0, matchConfirmed = true)), "Sahil Spor")
        val gone = match("s3", analysis = finished.analysis, name = "Hazırlık Maçı").lost()
        val matches = state.copy(upload = null, matchList = MatchList.READ, matches = listOf(copy(finished, "A Takımı"), started, empty, gone))
        fun screen(match: MatchRecord): @Composable () -> Unit = { StatusScreen(match, null, AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}) }
        listOf(false, true).forEach { dark ->
            val suffix = if (dark) "_koyu" else ""
            shot("maclar_ikinci_telefon$suffix", dark = dark) { MatchesScreen(matches, {}, {}) }
            shot("maclar_alinamadi$suffix", dark = dark) { MatchesScreen(AppUiState(matchList = MatchList.FAILED), {}, {}) }
            shot("07_yukleme_bitmedi_video_yok$suffix", dark = dark, content = screen(started))
            shot("07_mac_sunucuda_yok$suffix", dark = dark, content = screen(gone))
            shot("07_yukleme_sunucuda_yok$suffix", dark = dark, content = screen(uploading.lost()))
        }
        shot("maclar_aliniyor") { MatchesScreen(AppUiState(), {}, {}) }
        shot("02_ana_ekran_yanit_yok") { HomeScreen(AppUiState(), {}, {}, {}, {}, {}) }
        shotOn("kucuk_buyuk_yazi_maclar_ikinci_telefon", "+w320dp-h568dp-port", fontScale = 1.5f) { MatchesScreen(matches, {}, {}) }
        shotOn("kucuk_buyuk_yazi_maclar_alinamadi", "+w320dp-h568dp-port", fontScale = 1.5f) { MatchesScreen(AppUiState(matchList = MatchList.FAILED), {}, {}) }
        // A tall window of the same width shows all of what a small phone scrolls through.
        listOf("07_yukleme_bitmedi_video_yok" to started, "07_mac_sunucuda_yok" to gone, "07_yukleme_sunucuda_yok" to uploading.lost()).forEach { (name, match) ->
            shotOn("kucuk_buyuk_yazi_$name", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(match))
            shotOn("kucuk_buyuk_yazi_${name}_tamami", "+w320dp-h1300dp-port", fontScale = 1.5f, content = screen(match))
        }
    }

    /** The recordings of the app's camera: free, in a setup, with a match, unreadable, and a copy on its way or at its end. */
    @Test fun recordings() {
        fun file(number: Int, bytes: Long) = RecordingFile("kayit-179600000000$number.mp4", "/files/recordings/$number.mp4", bytes, 1_796_000_000_000 - number * 90_000_000L)
        val files = listOf(file(1, 3_110_000_000), file(2, 2_480_000_000), file(3, 2_900_000_000), file(4, 640_000_000))
        val lengths = mapOf(files[0].path to 5_400_000L, files[1].path to 4_300_000L, files[2].path to 5_060_000L, files[3].path to null)
        val recorded = state.copy(
            recordings = files, recordingLengths = lengths, earlyEnds = mapOf(files[0].name to EarlyEnd.SPACE),
            matches = listOf(finished.copy(video = finished.video!!.copy(location = files[2].path))), draft = Draft(homeTeam = "A Takımı", video = video.copy(location = files[1].path)),
        )
        val half = RecordingCopy(files[0].name, files[0].sizeBytes, files[0].sizeBytes * 42 / 100)
        val section: @Composable (AppUiState) -> Unit = { shown -> Column(Modifier.background(MaterialTheme.colorScheme.background).padding(16.dp)) { RecordingsSection(shown, RecordingActions(), {}) } }
        listOf(false, true).forEach { dark ->
            val suffix = if (dark) "_koyu" else ""
            shotOn("kayitlar$suffix", "+w411dp-h1100dp-port", dark = dark) { section(recorded) }
            shotOn("kayitlar_kopya$suffix", "+w411dp-h1200dp-port", dark = dark) { section(recorded.copy(recordingCopy = half)) }
        }
        shotOn("kayitlar_kopya_yarim", "+w411dp-h1200dp-port") { section(recorded.copy(recordingCopy = half.copy(result = CopyResult(CopyEnd.FAILED, HalfFile.LEFT)))) }
        shotOn("kucuk_buyuk_yazi_kayitlar_kopya", "+w320dp-h1800dp-port", fontScale = 1.5f) { section(recorded.copy(recordings = files.take(2), recordingCopy = half)) }
        shot("02_ana_ekran_yarim_kurulum") { HomeScreen(AppUiState(draft = Draft(homeTeam = "A Takımı", awayTeam = "B Takımı", video = video)), {}, {}, {}, {}, {}) }
        val large = video.copy(sizeBytes = 4_400_000_000)
        listOf(false, true).forEach { dark ->
            shotOn("05_video_kontrol_cok_buyuk" + if (dark) "_koyu" else "", "+w411dp-h1100dp-port", dark = dark) {
                VideoCheckScreen(
                    large, rightsAccepted = false, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {},
                    copy = RecordingCopy(large.fileName, large.sizeBytes, large.sizeBytes / 5),
                )
            }
        }
    }

    /**
     * Slice B4: the Teams tab, Takım Kur, the team screen and As ve Yedek Yerleri with their loading, empty, error
     * and full states.
     */
    @Test fun s16_s18_teams() {
        val list = TeamsUi(teams = listOf(captainTeam, memberTeam, aloneTeam))
        shot("16_takimlar") { TeamsScreen(list, {}, {}, {}) }
        shot("16_takimlar_bos") { TeamsScreen(TeamsUi(teams = emptyList()), {}, {}, {}) }
        shot("16_takimlar_yukleniyor") { TeamsScreen(TeamsUi(loading = true), {}, {}, {}) }
        shot("16_takimlar_eski_sunucu") { TeamsScreen(TeamsUi(loadProblem = TeamProblem.ServerOutdated), {}, {}, {}) }
        shot("16_takimlar_baglanti_yok") { TeamsScreen(TeamsUi(loadProblem = TeamProblem.Unreachable), {}, {}, {}) }
        shot("16_takimlar_koyu", dark = true) { TeamsScreen(list, {}, {}, {}) }
        shotOn("kucuk_buyuk_yazi_16_takimlar", "+w320dp-h900dp-port", fontScale = 1.5f) { TeamsScreen(list, {}, {}, {}) }

        // A tall window keeps Takım Kur's whole form in one picture.
        shotOn("16b_takim_kur", "+w411dp-h1400dp-port") { TeamCreateScreen(busy = false, problem = null, onCreate = {}, onEdit = {}, onBack = {}) }
        shotOn("16b_takim_kur_koyu", "+w411dp-h1400dp-port", dark = true) { TeamCreateScreen(busy = false, problem = null, onCreate = {}, onEdit = {}, onBack = {}) }
        shotOn("16b_takim_kur_sinir", "+w411dp-h1400dp-port") {
            TeamCreateScreen(busy = false, problem = TeamProblem.Limit(com.voleybolveveleybol.volleystat.data.TeamLimitScope.CAPTAIN, 3), onCreate = {}, onEdit = {}, onBack = {})
        }
        shotOn("16b_takim_kur_bekle", "+w411dp-h1400dp-port") { TeamCreateScreen(busy = false, problem = TeamProblem.TooMany(5400), onCreate = {}, onEdit = {}, onBack = {}) }

        // The team screens carry the account's id, as the app passes it: the captain's menus show on the other members' rows.
        shotOn("17_takim", "+w411dp-h1400dp-port") { TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }
        shotOn("17_takim_uye", "+w411dp-h1400dp-port") { TeamScreen(memberTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u2") }
        shotOn("17_takim_tek", "+w411dp-h1100dp-port") { TeamScreen(aloneTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }
        shot("17_takim_yukleniyor") { TeamScreen(null, loading = true, problem = null, onSeats = {}, onRetry = {}, onBack = {}) }
        shot("17_takim_yok") { TeamScreen(null, loading = false, problem = TeamProblem.Gone, onSeats = {}, onRetry = {}, onBack = {}) }
        shotOn("17_takim_koyu", "+w411dp-h1400dp-port", dark = true) { TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }
        shotOn("kucuk_buyuk_yazi_17_takim", "+w320dp-h2000dp-port", fontScale = 1.5f) { TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }
        // A name of 40 characters, the most the server takes, on a small phone with large text and at 1.3 on a usual phone:
        // the title shows two lines and ends with an ellipsis. A name of two lines shows whole.
        val longName = serverTeam("s9", "Kuzeydoğu Anadolu Gençlik ve Spor Kulübü")
        shotOn("kucuk_buyuk_yazi_17_takim_uzun_ad", "+w320dp-h568dp-port", fontScale = 1.5f) { TeamScreen(longName, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }
        shotOn("kucuk_buyuk_yazi_17_takim_iki_satir_ad", "+w320dp-h568dp-port", fontScale = 1.5f) {
            TeamScreen(serverTeam("s9", "Çankaya Gençlik Spor"), loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1")
        }
        shotOn("buyuk_yazi_17_takim_uzun_ad", "+w411dp-h891dp-port", fontScale = 1.3f) { TeamScreen(longName, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1") }

        shotOn("18a_as_yedek", "+w411dp-h1200dp-port") { TeamSeatsScreen(captainTeam, busy = false, problem = null, onSave = { _, _ -> }, onEdit = {}, onBack = {}) }
        shot("18a_as_yedek_tek") { TeamSeatsScreen(aloneTeam, busy = false, problem = null, onSave = { _, _ -> }, onEdit = {}, onBack = {}) }
        shotOn("18a_as_yedek_ret", "+w411dp-h1400dp-port") {
            TeamSeatsScreen(captainTeam, busy = false, problem = TeamProblem.SeatsBelowHolders(Seat.SUBSTITUTE, 3, 2, movedStarterDown = true), onSave = { _, _ -> }, onEdit = {}, onBack = {})
        }
        shotOn("18a_as_yedek_koyu", "+w411dp-h1200dp-port", dark = true) { TeamSeatsScreen(captainTeam, busy = false, problem = null, onSave = { _, _ -> }, onEdit = {}, onBack = {}) }
        shotOn("kucuk_buyuk_yazi_18a_as_yedek", "+w320dp-h1800dp-port", fontScale = 1.5f) {
            TeamSeatsScreen(captainTeam, busy = false, problem = null, onSave = { _, _ -> }, onEdit = {}, onBack = {})
        }
        // The longest refusal on a small phone with large text scrolls in its own part, and the form stays in reach.
        shotOn("kucuk_buyuk_yazi_18a_as_yedek_ret", "+w320dp-h568dp-port", fontScale = 1.5f) {
            TeamSeatsScreen(captainTeam, busy = false, problem = TeamProblem.SeatsBelowHolders(Seat.SUBSTITUTE, 3, 2, movedStarterDown = true), onSave = { _, _ -> }, onEdit = {}, onBack = {})
        }

        // The logo on the Teams tab and the team screen, the member menus, Takım Ayarları, Forma Numaran,
        // Çıkarılanlar and the dialogs of removal, transfer, leaving and deletion.
        val logo = fakeLogo.asImageBitmap()
        val withLogo = captainTeam.copy(logoVersion = 3)
        shot("16_takimlar_logo") { TeamsScreen(list.copy(teams = listOf(withLogo, memberTeam, aloneTeam), logos = mapOf("s1" to TeamLogo(3, fakeLogo))), {}, {}, {}) }
        shotOn("17_takim_logo", "+w411dp-h1400dp-port") {
            TeamScreen(withLogo, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", logo = logo)
        }
        dialogShot("17_takim_cikar") { TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "remove:u4") }
        dialogShot("17_takim_cikar_koyu", dark = true) {
            TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "remove:u4")
        }
        dialogShot("17_takim_devret") { TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "transfer:u2") }
        dialogShot("17_takim_devret_sinir") {
            TeamScreen(
                captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "transfer:u2",
                actionProblem = TeamProblem.Limit(com.voleybolveveleybol.volleystat.data.TeamLimitScope.CAPTAIN, 3, "u2", "Ece Yıldız"),
            )
        }
        dialogShot("17_takim_ayril") { TeamScreen(memberTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u2", initialDialog = "leave") }
        dialogShot("17_takim_sil") { TeamScreen(aloneTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "delete") }
        dialogShot("kucuk_buyuk_yazi_17_takim_cikar", qualifiers = "+w320dp-h568dp-port", fontScale = 1.5f) {
            TeamScreen(captainTeam, loading = false, problem = null, onSeats = {}, onRetry = {}, onBack = {}, myUserId = "u1", initialDialog = "remove:u4")
        }

        fun settings(problem: TeamProblem? = null, shownLogo: Boolean = true, preparing: Boolean = false): @Composable () -> Unit = {
            TeamSettingsScreen(
                if (shownLogo) withLogo else captainTeam, logo = if (shownLogo) logo else null, busy = false, problem = problem,
                onSave = { _, _ -> }, onPickLogo = {}, onRemoveLogo = {}, onEdit = {}, onBack = {}, preparingLogo = preparing,
            )
        }
        shotOn("18_takim_ayarlari", "+w411dp-h1200dp-port", content = settings())
        shotOn("18_takim_ayarlari_logosuz", "+w411dp-h1200dp-port", content = settings(shownLogo = false))
        shotOn("18_takim_ayarlari_koyu", "+w411dp-h1200dp-port", dark = true, content = settings())
        shotOn("18_takim_ayarlari_logo_ret", "+w411dp-h1200dp-port", content = settings(TeamProblem.LogoInvalid("large")))
        shotOn("18_takim_ayarlari_logo_buyuk", "+w411dp-h1200dp-port", content = settings(TeamProblem.LogoTooLarge))
        shotOn("18_takim_ayarlari_logo_hazirlaniyor", "+w411dp-h1200dp-port", content = settings(preparing = true))
        shotOn("kucuk_buyuk_yazi_18_takim_ayarlari", "+w320dp-h1600dp-port", fontScale = 1.5f, content = settings())

        shot("18c_forma_numaran") { TeamJerseyScreen(7, busy = false, problem = null, onSave = {}, onEdit = {}, onBack = {}) }
        shot("18c_forma_numaran_ret") { TeamJerseyScreen(9, busy = false, problem = TeamProblem.JerseyTaken(9), onSave = {}, onEdit = {}, onBack = {}) }
        shot("18c_forma_numaran_koyu", dark = true) { TeamJerseyScreen(7, busy = false, problem = null, onSave = {}, onEdit = {}, onBack = {}) }

        val blocked = BlockedRead("s1", listOf(BlockedMember("u8", "Irmak Çınar", "2026-11-22T18:30:00Z"), BlockedMember("u9", "Jale Öz", "2026-11-24T09:15:00Z")))
        fun cikarilanlar(read: BlockedRead?, problem: TeamProblem? = null): @Composable () -> Unit = {
            TeamBlockedScreen(read, busy = false, problem = problem, onUnblock = {}, onRetry = {}, onBack = {})
        }
        shot("18b_cikarilanlar", content = cikarilanlar(blocked))
        shot("18b_cikarilanlar_bos", content = cikarilanlar(BlockedRead("s1", emptyList())))
        shot("18b_cikarilanlar_yukleniyor", content = cikarilanlar(BlockedRead("s1", loading = true)))
        shot("18b_cikarilanlar_baglanti_yok", content = cikarilanlar(BlockedRead("s1", problem = TeamProblem.Unreachable)))
        shot("18b_cikarilanlar_ret", content = cikarilanlar(blocked, TeamProblem.CaptainOnly))
        shot("18b_cikarilanlar_koyu", dark = true, content = cikarilanlar(blocked))
        shotOn("kucuk_buyuk_yazi_18b_cikarilanlar", "+w320dp-h568dp-port", fontScale = 1.5f, content = cikarilanlar(blocked))

        // Takım Kur with a logo picked.
        shotOn("16b_takim_kur_logo", "+w411dp-h1500dp-port") {
            TeamCreateScreen(busy = false, problem = null, onCreate = {}, onEdit = {}, onBack = {}, logo = logo)
        }
    }

    @Test fun s03_s04_s05_newMatch() {
        shot("03_mac_olustur") { MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon"), "2026-11-12", {}, {}, {}) }
        shot("03_mac_olustur_kural") { MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon", rules = MatchRules(2, 21, 15)), "2026-11-12", {}, {}, {}) }
        shot("03_mac_olustur_koyu", dark = true) { MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon"), "2026-11-12", {}, {}, {}) }
        shotOn("kucuk_03_mac_olustur", "+w320dp-h568dp-port") { MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon"), "2026-11-12", {}, {}, {}) }
        shotOn("buyuk_yazi_03_mac_olustur", "+w411dp-h891dp-port", fontScale = 1.5f) { MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon"), "2026-11-12", {}, {}, {}) }
        // The narrowest phone with large text: the date card and the rule card put their action under the choice.
        // A tall window keeps both cards in the picture.
        shotOn("kucuk_buyuk_yazi_03_mac_olustur_kural", "+w320dp-h1200dp-port", fontScale = 1.5f) {
            MatchCreateScreen(Draft(name = "Hazırlık Maçı", venue = "Örnek Salon", rules = MatchRules(2, 21, 15)), "2026-11-12", {}, {}, {})
        }
        shot("04_takim_kadro") { MatchTeamsScreen(Draft(homeTeam = "A Takımı", awayTeam = "B Takımı", homeTeamId = "t1", awayTeamId = "t2"), teams, { _, _ -> }, { null }, {}, {}, {}) }
        shot("04_takim_kadro_bos") { MatchTeamsScreen(Draft(), emptyList(), { _, _ -> }, { null }, {}, {}, {}) }
        shot("05_video_kaynagi") { VideoSourceScreen(cameraSelected = true, reading = false, problem = null, onSelect = {}, onGo = {}, onOpenGuide = {}, onBack = {}) }
        shot("05_video_kontrol") { VideoCheckScreen(video, rightsAccepted = true, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {}) }
        // A recording that broke off after twelve minutes, with what the app knows about the reason.
        val check: @Composable (EarlyEnd) -> Unit = { end ->
            VideoCheckScreen(
                video.copy(sizeBytes = 450_000_000, durationMs = 720_000, earlyEnd = end), rightsAccepted = false, serverConfigured = true,
                onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {},
            )
        }
        shot("05_video_kontrol_erken_bitti") { check(EarlyEnd.UNKNOWN) }
        shot("05_video_kontrol_erken_bitti_koyu", dark = true) { check(EarlyEnd.UNKNOWN) }
        shot("05_video_kontrol_erken_bitti_yer") { check(EarlyEnd.SPACE) }
        shot("05_video_kontrol_erken_bitti_boyut") { check(EarlyEnd.SIZE_LIMIT) }
        shotOn("kucuk_buyuk_yazi_05_video_kontrol_erken_bitti", "+w320dp-h1200dp-port", fontScale = 1.5f) { check(EarlyEnd.UNKNOWN) }
        shot("05_video_kaynagi_yer_yok") { VideoSourceScreen(cameraSelected = true, reading = false, problem = SourceProblem.CAMERA_NO_SPACE, onSelect = {}, onGo = {}, onOpenGuide = {}, onBack = {}) }
        // The rule card stands above the rights box at the end of the screen, so a tall window keeps it in the picture.
        shotOn("05_video_kontrol_kural", "+w411dp-h1500dp-port") {
            VideoCheckScreen(video, rightsAccepted = false, serverConfigured = true, onRights = {}, onStart = {}, onChangeVideo = {}, onBack = {}, rules = MatchRules(2, 21, 15))
        }
        shot("05_video_kaynagi_galeri") { VideoSourceScreen(cameraSelected = false, reading = false, problem = null, onSelect = {}, onGo = {}, onOpenGuide = {}, onBack = {}) }
        shot("cekim_rehberi") { GuideScreen {} }
        shotOn("cekim_rehberi_tam_koyu", "+w411dp-h1300dp-port", dark = true) { GuideScreen {} }
    }

    @Test fun s06_record() {
        val preview: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A3F4B), Color(0xFF8A6A45))))) }
        val running = RecordUi(recording = true, elapsedMs = 756_000, room = RecordingRoom(94, RoomLimit.SIZE, short = false))
        val sizeEnds = RecordUi(recording = true, elapsedMs = 5_310_000, room = RecordingRoom(17, RoomLimit.SIZE, short = true))
        val spaceEnds = RecordUi(recording = true, elapsedMs = 756_000, room = RecordingRoom(43, RoomLimit.SPACE, short = true))
        val ready = RecordUi(room = RecordingRoom(107, RoomLimit.SIZE, short = false))
        val short = RecordUi(room = RecordingRoom(43, RoomLimit.SPACE, short = true))
        val record: @Composable (RecordUi) -> Unit = { RecordOverlay(it, {}, {}, {}, {}, {}, preview = preview) }
        shot("06_mac_kaydi") { record(running) }
        shot("06_mac_kaydi_az_kaldi") { record(sizeEnds) }
        shot("06_mac_kaydi_hazir") { record(ready) }
        shot("06_mac_kaydi_hazir_az_yer") { record(short) }
        shot("06_kamera_izni") { RecordPermissionScreen(denied = true, {}, {}, {}, {}) }
        // A match is filmed with the phone on its side, so this is the layout that matters most.
        shot("06_mac_kaydi_genis_aci") { record(ready.copy(smallestZoom = 0.6f)) }
        val wide = "+w891dp-h411dp-land"
        shotOn("06_mac_kaydi_genis_aci_yatay", wide) { record(ready.copy(smallestZoom = 0.6f)) }
        shotOn("06_mac_kaydi_genis_aci_secili_yatay", wide) { record(ready.copy(smallestZoom = 0.6f, wide = true)) }
        shotOn("06_mac_kaydi_genis_aci_secili_yatay_koyu", wide, dark = true) { record(ready.copy(smallestZoom = 0.6f, wide = true)) }
        shotOn("06_mac_kaydi_genis_aci_yok_yatay", wide) { record(ready.copy(smallestZoom = 1f)) }
        // A phone with a lower screen: the switch and both buttons stand above each other.
        shotOn("kucuk_06_mac_kaydi_genis_aci_yatay", "+w640dp-h320dp-land") { record(short.copy(smallestZoom = 0.5f)) }
        shotOn("06_mac_kaydi_yatay", wide) { record(running) }
        shotOn("06_mac_kaydi_az_kaldi_yatay", wide) { record(sizeEnds) }
        shotOn("06_mac_kaydi_az_kaldi_yatay_koyu", wide, dark = true) { record(sizeEnds) }
        shotOn("06_mac_kaydi_yer_bitiyor_yatay", wide) { record(spaceEnds) }
        shotOn("06_mac_kaydi_birazdan_biter_yatay", wide) { record(spaceEnds.copy(room = RecordingRoom(0, RoomLimit.SPACE, short = true))) }
        // The person followed the advice to pause.
        shotOn("06_mac_kaydi_duraklamada_az_kaldi_yatay", wide) { record(sizeEnds.copy(paused = true)) }
        shotOn("06_mac_kaydi_duraklamada_birazdan_biter_yatay", wide) { record(spaceEnds.copy(paused = true, room = RecordingRoom(0, RoomLimit.SPACE, short = true))) }
        // The first seconds, before the recorder has written enough for a number.
        shotOn("06_mac_kaydi_yeni_basladi_yatay", wide) { record(RecordUi(recording = true, elapsedMs = 4_000)) }
        shotOn("06_mac_kaydi_dikey_tutuluyor_yatay", wide) { record(ready.copy(heldUpright = true, smallestZoom = 1f)) }
        shotOn("06_mac_kaydi_kamera_durdu_yatay", wide) { record(short.copy(failed = true)) }
        // The low screens of small phones on their side, with the most the screen can say before a recording.
        listOf("800x360" to "+w800dp-h360dp-land", "568x320" to "+w568dp-h320dp-land").forEach { (size, phone) ->
            shotOn("06_mac_kaydi_hazir_$size", phone) { record(ready.copy(smallestZoom = 0.6f)) }
            shotOn("06_mac_kaydi_genis_aci_yok_$size", phone) { record(short.copy(smallestZoom = 1f)) }
        }
        shotOn("06_mac_kaydi_hazir_yatay", wide) { record(ready) }
        shotOn("06_mac_kaydi_hazir_yer_var_yatay", wide) { record(RecordUi(room = RecordingRoom(98, RoomLimit.SPACE, short = false))) }
        shotOn("06_mac_kaydi_hazir_az_yer_yatay", wide) { record(short) }
        shotOn("06_mac_kaydi_hazir_az_yer_yatay_koyu", wide, dark = true) { record(short) }
        shotOn("06_mac_kaydi_hazir_yer_yok_yatay", wide) { record(RecordUi(room = RecordingRoom(0, RoomLimit.SPACE, short = true))) }
    }

    @Test fun smallPhoneAndLargeText() {
        val review: @Composable () -> Unit = {
            val deck = ReviewDeck(List(18) { card(ReviewCard.RALLY_WINNER, winnerOptions, null, it + 1) }, 0, 18)
            ReviewScreen(reviewing, AnalysisUi("m2", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, cursor = 7), false, players, {}, {}, {}, {}, {}) { ClipPlaceholder() }
        }
        shotOn("kucuk_02_ana_ekran", "+w320dp-h568dp-port") { HomeScreen(state, {}, {}, {}, {}, {}) }
        shotOn("kucuk_08_dogrulama", "+w320dp-h568dp-port", content = review)
        shotOn("kucuk_09_mac_raporu", "+w320dp-h568dp-port") { ReportScreen(finished, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        shotOn("kucuk_10_oyuncu", "+w320dp-h568dp-port") { PlayersScreen(finished, report, players, teams[1].players) {} }
        shotOn("buyuk_yazi_02_ana_ekran", "+w411dp-h891dp-port", fontScale = 1.5f) { HomeScreen(state, {}, {}, {}, {}, {}) }
        shotOn("buyuk_yazi_08_dogrulama", "+w411dp-h891dp-port", fontScale = 1.5f, content = review)
        shotOn("buyuk_yazi_09_mac_raporu", "+w411dp-h891dp-port", fontScale = 1.5f) { ReportScreen(finished, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        shotOn("buyuk_yazi_10_oyuncu", "+w411dp-h891dp-port", fontScale = 1.5f) { PlayersScreen(finished, report, players, teams[1].players) {} }
    }

    @Test fun s07_status() {
        fun screen(match: MatchRecord, upload: UploadProgress?, analysis: AnalysisUi): @Composable () -> Unit = { StatusScreen(match, upload, analysis, null, {}, {}, {}, {}, {}, {}, {}) }
        shot("07_yukleme", content = screen(uploading, state.upload, AnalysisUi()))
        // The connection is lost and the upload tries again on its own: on its own screen and on the cards of the match.
        val lost = state.upload!!.copy(connectionLost = true)
        shot("07_yukleme_baglanti_bekliyor", content = screen(uploading, lost, AnalysisUi()))
        shot("07_yukleme_baglanti_bekliyor_koyu", dark = true, content = screen(uploading, lost, AnalysisUi()))
        shotOn("kucuk_buyuk_yazi_07_yukleme_baglanti_bekliyor", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(uploading, lost, AnalysisUi()))
        // Lost while the server reads the whole file, and a wait that is long enough for the display to go dark.
        shot("07_kontrol_baglanti_bekliyor", content = screen(uploading, lost.copy(phase = UploadPhase.VERIFYING, doneBytes = lost.totalBytes), AnalysisUi()))
        shot("07_yukleme_baglanti_uzun_bekliyor", content = screen(uploading, lost.copy(waitingLong = true), AnalysisUi()))
        shot("maclar_baglanti_bekliyor") { MatchesScreen(state.copy(upload = lost), {}, {}) }
        shot("07_analiz_modeli_yok", content = screen(match("m4"), null, AnalysisUi("m4", JobLoad.NO_ANALYZER)))
        shot("07_analiz_suruyor", content = screen(match("m4"), null, AnalysisUi("m4", JobLoad.READY, job(AnalysisSummary.PROCESSING, mock = false, done = 3100, total = 5400))))
        shot("07_dogrulama_bekliyor", content = screen(reviewing, null, AnalysisUi("m2", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW))))
        shot("07_analiz_durdu", content = screen(match("m4"), null, AnalysisUi("m4", JobLoad.READY, job(AnalysisSummary.FAILED, mock = false, failure = "NO_RALLIES_FOUND"))))

        // Slice B3: the server's limits, worded with the numbers it sent, and a match it does not show to this account.
        val gib = 1024L * 1024 * 1024
        fun refused(refusal: UploadRefusal?, code: String, sent: Long = 0) = match("m1", check = null, session = UploadSession("abc", "srv", "up", sent)) to
            UploadProgress("m1", failure = UploadFailure.SERVER_REFUSED, serverCode = code, refusal = refusal)
        val (quotaMatch, quota) = refused(UploadRefusal.PersonalQuota(6 * gib, 8 * gib), "QUOTA_EXCEEDED")
        val (poolMatch, pool) = refused(UploadRefusal.ServerQuota(40 * gib), "QUOTA_EXCEEDED")
        val (diskMatch, disk) = refused(UploadRefusal.StorageFull(10 * gib), "STORAGE_FULL", sent = 1_337_000_000)
        val (strangerMatch, stranger) = refused(UploadRefusal.NoAccess, "NOT_A_MEMBER", sent = 1_337_000_000)
        shot("07_yukleme_kota", content = screen(quotaMatch, quota, AnalysisUi()))
        shot("07_yukleme_kota_koyu", dark = true, content = screen(quotaMatch, quota, AnalysisUi()))
        shotOn("kucuk_buyuk_yazi_07_yukleme_kota", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(quotaMatch, quota, AnalysisUi()))
        shot("07_yukleme_sunucu_kotasi", content = screen(poolMatch, pool, AnalysisUi()))
        shot("07_yukleme_disk_dolu", content = screen(diskMatch, disk, AnalysisUi()))
        shot("07_yukleme_disk_dolu_koyu", dark = true, content = screen(diskMatch, disk, AnalysisUi()))
        shotOn("kucuk_buyuk_yazi_07_yukleme_disk_dolu", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(diskMatch, disk, AnalysisUi()))
        // Slice B4: the one-unfinished-upload rule in its own words.
        val (unfinishedMatch, unfinished) = refused(UploadRefusal.OneUnfinished, "QUOTA_EXCEEDED")
        shot("07_yukleme_tek_yarim", content = screen(unfinishedMatch, unfinished, AnalysisUi()))
        shot("07_yukleme_tek_yarim_maclarda") { StatusScreen(unfinishedMatch, unfinished, AnalysisUi(), null, {}, {}, {}, {}, {}, {}, {}, listRead = true) }
        shot("07_erisim_yok", content = screen(strangerMatch, stranger, AnalysisUi()))
        shot("07_erisim_yok_koyu", dark = true, content = screen(strangerMatch, stranger, AnalysisUi()))
        shotOn("kucuk_buyuk_yazi_07_erisim_yok", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(strangerMatch, stranger, AnalysisUi()))
        // The same width and text size in a tall window: the whole notice, below the fold of a small phone.
        // An uploaded match whose job the server does not show looks the same, so it has no picture of its own.
        shotOn("kucuk_buyuk_yazi_07_erisim_yok_tamami", "+w320dp-h1100dp-port", fontScale = 1.5f, content = screen(match("m4"), null, AnalysisUi("m4", JobLoad.NO_ACCESS)))
    }

    @Test fun s08_review() {
        fun screen(card: ReviewCard, detail: Boolean = false): @Composable () -> Unit = {
            val deck = ReviewDeck(List(7) { card("RALLY_WINNER", winnerOptions, "HOME", it + 1) } + card + List(10) { card("RALLY_WINNER", winnerOptions, null, it + 9) }, 7, 18)
            ReviewScreen(reviewing, AnalysisUi("m2", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW), deck, cursor = 7), detail, players, {}, {}, {}, {}, {}) { ClipPlaceholder() }
        }
        shot("08_dogrulama_kazanan", content = screen(card(ReviewCard.RALLY_WINNER, winnerOptions)))
        shot("08_dogrulama_aksiyon", content = screen(card(ReviewCard.TERMINAL_ACTION, listOf("ATTACK", "BLOCK", "ACE", "OPPONENT_ERROR", "UNSURE"), answer = "ATTACK"), detail = true))
        shot("08_dogrulama_oyuncu", content = screen(card(ReviewCard.SCORER, listOf("UNKNOWN_PLAYER")), detail = true))
    }

    /** Who scored: with a roster, without one, and with numbers typed earlier in the match. The open field is in SmallScreenTest. */
    @Test fun s08_review_who_scored() {
        val jerseys = (1..99).map { ReviewCard.jersey(it) } + ReviewCard.UNKNOWN_PLAYER
        fun screen(roster: List<Player>, earlier: List<Int>, answer: String? = null): @Composable () -> Unit = {
            val before = earlier.flatMapIndexed { index, number -> listOf(card(ReviewCard.RALLY_WINNER, winnerOptions, "AWAY", index + 1), card(ReviewCard.SCORER, jerseys, ReviewCard.jersey(number), index + 1)) }
            val cards = before + card(ReviewCard.RALLY_WINNER, winnerOptions, "AWAY") + card(ReviewCard.SCORER, jerseys, answer) + List(6) { card(ReviewCard.RALLY_WINNER, winnerOptions, null, it + 9) }
            val deck = ReviewDeck(cards, cards.count { !it.open }, cards.size)
            ReviewScreen(reviewing, AnalysisUi("m2", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW, mock = false), deck, cursor = before.size + 1), true, roster, {}, {}, {}, {}, {}) { ClipPlaceholder() }
        }
        val full = players + listOf(Player("n1", "Zeynep Naz", 1), Player("n2", "", 5), Player("n3", "Ayşe Karamanoğlu", 11), Player("n4", "Ece", 18), Player("n5", "Selin", 21))
        listOf(false to "", true to "_koyu").forEach { (dark, ending) ->
            shot("08_dogrulama_oyuncu_kadrosuz$ending", dark = dark, content = screen(emptyList(), emptyList()))
            shot("08_dogrulama_oyuncu_yazilan_numaralar$ending", dark = dark, content = screen(emptyList(), listOf(14, 3, 8, 14, 10), answer = ReviewCard.jersey(8)))
            shot("08_dogrulama_oyuncu_kadro$ending", dark = dark, content = screen(full, listOf(14, 7)))
            shotOn("kucuk_buyuk_yazi_08_dogrulama_oyuncu$ending", "+w320dp-h568dp-port", fontScale = 1.5f, dark = dark, content = screen(full, listOf(14)))
        }
        shotOn("yatay_08_dogrulama_oyuncu", "+w891dp-h411dp-land", content = screen(full, listOf(14)))
    }

    /** The question before the first card, and the end of the review in each of its states. */
    @Test fun s08_review_first_question_and_end() {
        fun winner(sequence: Int, answer: String?) = card(ReviewCard.RALLY_WINNER, winnerOptions, answer, sequence)
        fun type(sequence: Int, answer: String?) = card(ReviewCard.TERMINAL_ACTION, listOf("ATTACK", "UNSURE"), answer, sequence)
        fun screen(cards: List<ReviewCard>, detail: Boolean?, cursor: Int = cards.size): @Composable () -> Unit = {
            val deck = ReviewDeck(cards, cards.count { !it.open }, cards.size)
            ReviewScreen(finished, AnalysisUi("m3", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW, mock = false), deck, cursor = cursor), detail, players, {}, {}, {}, {}, {}) { ClipPlaceholder() }
        }
        val first = screen(List(18) { winner(it + 1, null) }, detail = null, cursor = 0)
        val decided = List(6) { winner(it + 1, "HOME") }
        // Rally 3 stops the score, rally 5 was skipped, two detail questions are open and one type is unsure.
        val mixed = screen(
            listOf(winner(1, "HOME"), type(1, null), winner(2, "AWAY"), type(2, "UNSURE"), winner(3, "UNSURE"), winner(4, "HOME"), type(4, null), winner(5, null), winner(6, "AWAY"), type(6, "ATTACK")), detail = true,
        )
        val details = screen(decided + listOf(type(5, null), type(6, null)), detail = true)
        listOf(false to "", true to "_koyu").forEach { (dark, ending) ->
            shot("08_dogrulama_ilk_soru$ending", dark = dark, content = first)
            shot("08_dogrulama_sonu$ending", dark = dark, content = screen(decided, detail = false))
            shot("08_dogrulama_sonu_karisik$ending", dark = dark, content = mixed)
            shot("08_dogrulama_sonu_ayrintilar$ending", dark = dark, content = details)
            shotOn("kucuk_buyuk_yazi_08_dogrulama_ilk_soru$ending", "+w320dp-h568dp-port", fontScale = 1.5f, dark = dark, content = first)
            shotOn("kucuk_buyuk_yazi_08_dogrulama_sonu_karisik$ending", "+w320dp-h568dp-port", fontScale = 1.5f, dark = dark, content = mixed)
        }
        // The whole end screen of a small phone with large text, below its fold.
        shotOn("kucuk_buyuk_yazi_08_dogrulama_sonu_karisik_tamami", "+w320dp-h1500dp-port", fontScale = 1.5f, content = mixed)
    }

    /** Two teams of one club that differ in their last letter: the head of the report, its cards, the question about the set scores and the players. */
    @Test fun s09_s11_long_team_names() {
        val clubs = finished.copy(homeTeam = "Karşıyaka Gençlik A", awayTeam = "Karşıyaka Gençlik B")
        val video = report.copy(
            matches = listOf(
                part(SetScore(1, 25, 20, true), SetScore(2, 25, 18, true), SetScore(3, 25, 10, true), kind = MatchPart.MATCH, winner = "HOME"),
                part(SetScore(1, 25, 22, true), SetScore(2, 24, 23, false), number = 2, kind = MatchPart.STOPPED),
            ),
            scoreStoppedAtRally = 131,
        )
        fun question(match: MatchRecord, parts: List<MatchPart>): @Composable () -> Unit = { ScoreCheckDialog(match, parts, MatchRules.FIVB, {}, {}, {}) }
        val sets = listOf(part(SetScore(1, 25, 21, true), SetScore(2, 23, 25, true), SetScore(3, 3, 1, false)))
        listOf(false to "", true to "_koyu").forEach { (dark, ending) ->
            shotOn("09_mac_raporu_uzun_adlar$ending", "+w411dp-h1200dp-port", dark = dark) { ReportScreen(clubs, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
            shotOn("kucuk_buyuk_yazi_09_mac_raporu_uzun_adlar$ending", "+w320dp-h2600dp-port", fontScale = 1.5f, dark = dark) { ReportScreen(clubs, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
            shotOn("kucuk_buyuk_yazi_09_mac_raporu_uzun_adlar_coklu_mac$ending", "+w320dp-h2600dp-port", fontScale = 1.5f, dark = dark) { ReportScreen(clubs, ReportLoad.READY, video, {}, {}, {}, {}, {}) }
            shotOn("kucuk_buyuk_yazi_10_oyuncu_istatistik_uzun_adlar$ending", "+w320dp-h568dp-port", fontScale = 1.5f, dark = dark) { PlayersScreen(clubs, report, players, emptyList()) {} }
            dialogShot("11_skor_sorusu$ending", dark = dark, content = question(finished, sets))
            dialogShot("11_skor_sorusu_coklu_mac$ending", dark = dark, content = question(finished, video.matches))
            dialogShot("kucuk_buyuk_yazi_11_skor_sorusu_uzun_adlar$ending", dark = dark, qualifiers = "+w320dp-h568dp-port", fontScale = 1.5f, content = question(clubs, sets))
        }
        shotOn("kucuk_09_mac_raporu_uzun_adlar", "+w320dp-h568dp-port") { ReportScreen(clubs, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        shotOn("09_mac_raporu_yok_uzun_adlar", "+w411dp-h891dp-port") { ReportScreen(match("m4").copy(homeTeam = clubs.homeTeam, awayTeam = clubs.awayTeam), ReportLoad.NONE, null, {}, {}, {}, {}, {}) }
    }

    /** The report where it asks for something: the rally the score stops at, the confirmation of the list, the missing details. */
    @Test fun s09_report_next_steps() {
        val stopped = report.copy(scoreStoppedAtRally = 29)
        // Every winner is chosen and the list waits for its confirmation. 22 points have a type and 18 a player.
        val unconfirmed = report.copy(verificationStatus = "VERIFIED", ralliesOpen = 0, ralliesUnresolved = 0, ralliesVerified = 40, coverage = listOf(Coverage("RALLY_WINNER", 40, 40), Coverage("TERMINAL_ACTION", 40, 22), Coverage("SCORER", 36, 18)))
        listOf(false to "", true to "_koyu").forEach { (dark, ending) ->
            shot("09_mac_raporu_skor_duruyor$ending", dark = dark) { ReportScreen(finished, ReportLoad.READY, stopped, {}, {}, {}, {}, {}) }
            shotOn("09_mac_raporu_ayrintilar_eksik$ending", "+w411dp-h1500dp-port", dark = dark) { ReportScreen(finished, ReportLoad.READY, unconfirmed, {}, {}, {}, {}, {}) }
            shotOn("09_mac_raporu_ayrintilar_soruluyor$ending", "+w411dp-h1500dp-port", dark = dark) { ReportScreen(finished, ReportLoad.READY, unconfirmed, {}, {}, {}, {}, {}, detail = true) }
            shotOn("kucuk_buyuk_yazi_09_mac_raporu_skor_duruyor$ending", "+w320dp-h2600dp-port", fontScale = 1.5f, dark = dark) { ReportScreen(finished, ReportLoad.READY, stopped, {}, {}, {}, {}, {}, detail = true) }
        }
    }

    private fun rally(sequence: Int, startMs: Long, endMs: Long, winner: String? = "HOME", status: String = Rally.VERIFIED, after: SetPoint? = null, fromAnalyzer: Boolean = true) =
        Rally("r$sequence", sequence, startMs, endMs, fromAnalyzer, status, winner, after)

    /** Six rallies: one called no rally, one added by the user, and two that still wait for their winner. */
    private val waitingList = RallyList(
        listOf(
            rally(1, 62_000, 71_000, after = SetPoint(1, 1, 0)),
            rally(2, 84_000, 97_000, winner = "AWAY", after = SetPoint(1, 1, 1)),
            rally(3, 109_000, 112_000, winner = null, status = Rally.REJECTED),
            rally(4, 131_000, 143_000, after = SetPoint(1, 2, 1), fromAnalyzer = false),
            rally(5, 190_000, 204_000, winner = null, status = Rally.PROPOSED),
            rally(6, 221_000, 229_000, winner = null, status = Rally.UNRESOLVED),
        ),
        version = 12, confirmed = false, videoDurationMs = 4_980_000, matches = listOf(part(SetScore(1, 2, 1, false))),
    )
    private val decidedList = waitingList.copy(
        rallies = waitingList.rallies.map {
            when (it.sequence) {
                5 -> it.copy(status = Rally.VERIFIED, winner = "AWAY", scoreAfter = SetPoint(1, 2, 2))
                6 -> it.copy(status = Rally.VERIFIED, winner = "HOME", scoreAfter = SetPoint(1, 3, 2))
                else -> it
            }
        },
        matches = listOf(part(SetScore(1, 3, 2, false))),
    )

    private fun listState(list: RallyList, mock: Boolean = false) =
        AnalysisUi("m3", JobLoad.READY, job(AnalysisSummary.NEEDS_REVIEW, mock = mock).copy(rallyListVersion = list.version), rallies = list, ralliesLoad = RalliesLoad.READY)

    @Test fun s11_rallies() {
        fun screen(analysis: AnalysisUi): @Composable () -> Unit = { RalliesScreen(finished, analysis, {}, {}, {}, {}, {}, {}) }
        shot("11_ralli_listesi", content = screen(listState(waitingList)))
        shot("11_ralli_listesi_skor_hazir", content = screen(listState(decidedList)))
        shot("11_ralli_listesi_onayli", content = screen(listState(decidedList.copy(confirmed = true))))
        shot("11_ralli_listesi_demo", content = screen(listState(decidedList, mock = true)))
        shot("11_ralli_listesi_koyu", dark = true, content = screen(listState(waitingList)))
        // The server counts this list with a best of three to 21, and the card names that rule.
        shot("11_ralli_listesi_kural", content = screen(listState(decidedList.copy(rules = MatchRules(2, 21, 15)))))
        shotOn("kucuk_11_ralli_listesi", "+w320dp-h568dp-port", content = screen(listState(waitingList)))
        shotOn("buyuk_yazi_11_ralli_listesi", "+w411dp-h891dp-port", fontScale = 1.5f, content = screen(listState(waitingList)))
        shotOn("kucuk_buyuk_yazi_11_ralli_listesi_kural", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(listState(decidedList.copy(rules = MatchRules(2, 21, 15)))))
        // The same phone after a confirmation: RallyScreensTest keeps those two pictures, because the list moves there.
    }

    @Test fun s12_editor() {
        val picture: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A3F4B), Color(0xFF8A6A45))))) }
        fun screen(target: EditTarget, positionMs: Long, analysis: AnalysisUi = listState(waitingList), failed: Boolean = false): @Composable () -> Unit = {
            RallyEditorScreen(target, analysis, FakeControl(positionMs, picture).also { it.failed = failed }.video, { _, _ -> }, {}, {}, { _, _ -> }, {})
        }
        val second = rallyTarget(waitingList, "r2")!!
        val pause = gapTarget(waitingList, 143_000)!!
        shot("12_ralli_duzelt", content = screen(second, 92_400))
        shot("12_ralli_duzelt_cakisma", content = screen(second, 92_400, listState(waitingList).copy(correctionProblem = CorrectionProblem.OVERLAP, overlapsRally = 3)))
        shot("12_ralli_duzelt_video_yok", content = screen(second, 92_400, failed = true))
        shot("12_ralli_duzelt_koyu", dark = true, content = screen(second, 92_400))
        shot("12_ralli_ekle", content = screen(pause, 151_200))
        shot("12_ralli_duzelt_gonderiliyor", content = screen(second, 92_400, listState(waitingList).copy(correcting = true)))
        shotOn("kucuk_12_ralli_duzelt", "+w320dp-h568dp-port", content = screen(second, 92_400))
        // The demo analyzer is the only one a server has today, so this is the editor every user sees first.
        shotOn("kucuk_12_ralli_duzelt_demo", "+w320dp-h568dp-port", content = screen(second, 92_400, listState(waitingList, mock = true)))
        shotOn("kucuk_12_ralli_duzelt_cakisma", "+w320dp-h568dp-port", content = screen(second, 92_400, listState(waitingList).copy(correctionProblem = CorrectionProblem.OVERLAP, overlapsRally = 3)))
        shotOn("kucuk_12_ralli_duzelt_gonderiliyor", "+w320dp-h568dp-port", content = screen(second, 92_400, listState(waitingList).copy(correcting = true)))
        shotOn("kucuk_12_ralli_ekle", "+w320dp-h568dp-port", content = screen(pause, 151_200))
        shotOn("buyuk_yazi_12_ralli_duzelt", "+w411dp-h891dp-port", fontScale = 1.5f, content = screen(second, 92_400))
    }

    /** The marking screen in every state a person meets, on the usual phone in light and dark, and the hard ones on small phones. */
    @Test fun s19_marking() {
        val picture: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A3F4B), Color(0xFF8A6A45))))) }
        val watched = match("m3").copy(homeTeam = "Kuzey Gençlik", awayTeam = "Güney Spor")
        val longNames = watched.copy(homeTeam = "Karşıyaka Belediyesi Voleybol", awayTeam = "Karşıyaka Belediyesi Gençlik")
        // Eleven rallies of a list that a person makes. Every number is invented.
        val listed = List(11) { Span(30_000L * it + 20_000, 30_000L * it + 32_000) }
        val base = Marking(jobId = "j1", listVersion = 22, durationMs = 5_530_000, listed = listed)
        val between = base.copy(listed = listed.dropLast(1), marks = listOf(RallyMark(listed.last().startMs, listed.last().endMs, "AWAY", held = true)))
        val scores = AnalysisUi("m3", rallies = RallyList(List(10) { rally(it + 1, listed[it].startMs, listed[it].endMs, after = SetPoint(1, minOf(it + 1, 7), maxOf(0, it - 6)), fromAnalyzer = false) }, 22, false, 5_530_000), ralliesLoad = RalliesLoad.READY)
        fun screen(
            marking: Marking, atMs: Long, analysis: AnalysisUi = scores, plays: Boolean = true, ended: Boolean = false, failed: Boolean = false, of: MatchRecord = watched,
            fromServer: Boolean = false, checking: Boolean = false,
        ): @Composable () -> Unit = {
            val control = FakeControl(atMs, picture).also { it.playing = plays; it.ended = ended; it.failed = failed }
            MarkRalliesScreen(of, marking, analysis, control.video.takeUnless { checking }, onMark = { it(marking) }, onOpenList = {}, onBack = {}, checkingCopy = checking, fromServer = fromServer)
        }
        val first = base.copy(listed = emptyList(), listVersion = 0)
        val open = base.copy(openServeMs = 361_000)
        val clash = base.copy(listed = listed + Span(370_000, 380_000), openServeMs = 361_000)
        val refused = between.copy(marks = between.marks + RallyMark(140_000, 146_000, "HOME", asked = true, refused = "RALLY_OVERLAP"))
        val waits = between.copy(marks = List(4) { RallyMark(20_000L + it, 21_000L + it, "HOME", asked = it == 0) } + between.marks)
        shot("19_isaretle_ilk", content = screen(first, 0, plays = false))
        shot("19_isaretle_ilk_koyu", dark = true, content = screen(first, 0, plays = false))
        shot("19_isaretle_sunucudan", content = screen(first, 0, plays = false, fromServer = true))
        shot("19_isaretle_donus", content = screen(base, 352_000, plays = false))
        shot("19_isaretle_donus_koyu", dark = true, content = screen(base, 352_000, plays = false))
        shot("19_isaretle_donus_oynuyor", content = screen(base, 352_000))
        shot("19_isaretle_donus_acik_servis", content = screen(open, 368_000, plays = false))
        shot("19_isaretle_kopya_denetimi", content = screen(first, 0, plays = false, checking = true))
        shot("19_isaretle_arada", content = screen(between, 340_000))
        shot("19_isaretle_arada_koyu", dark = true, content = screen(between, 340_000))
        shot("19_isaretle_acik", content = screen(open, 368_000))
        shot("19_isaretle_acik_koyu", dark = true, content = screen(open, 368_000))
        shot("19_isaretle_uzun_ralli", content = screen(open, 425_000))
        shot("19_isaretle_servisten_once", content = screen(open, 358_000, plays = false))
        shot("19_isaretle_cakisma", content = screen(clash, 370_000, plays = false))
        shot("19_isaretle_cakisma_koyu", dark = true, content = screen(clash, 370_000, plays = false))
        shot("19_isaretle_yakin", content = screen(base, 105_000))
        shot("19_isaretle_ralli_icinde", content = screen(base, 115_000))
        shot("19_isaretle_ralli_sayilmayan", content = screen(base.copy(listed = listed.map { it.copy(rejected = true) }), 115_000))
        shot("19_isaretle_bekleyen", content = screen(waits, 340_000, scores.copy(markTrouble = MarkTrouble.RETRYING)))
        shot("19_isaretle_alinmiyor", content = screen(waits, 340_000, scores.copy(markTrouble = MarkTrouble.NOT_TAKEN)))
        shot("19_isaretle_video_silinmis", content = screen(waits, 340_000, scores.copy(markTrouble = MarkTrouble.VIDEO_GONE)))
        shot("19_isaretle_reddedilen", content = screen(refused, 340_000))
        shot("19_isaretle_reddedilen_koyu", dark = true, content = screen(refused, 340_000))
        shot("19_isaretle_bitti_acik", content = screen(open.copy(openServeMs = 5_520_000), 5_529_000, plays = false, ended = true))
        shot("19_isaretle_bitti", content = screen(between, 5_530_000, plays = false, ended = true))
        shot("19_isaretle_video_yok", content = screen(open, 368_000, plays = false, failed = true))
        // The video comes from the server: a rally that is still open, the end of the match, a serve inside a listed rally, and no video any more.
        shot("19_isaretle_sunucudan_acik_servis", content = screen(open, 368_000, plays = false, fromServer = true))
        shot("19_isaretle_sunucudan_bitti", content = screen(base, 5_530_000, plays = false, ended = true, fromServer = true))
        shot("19_isaretle_servis_ralli_icinde", content = screen(base.copy(openServeMs = 325_000), 326_000, plays = false))
        shot("19_isaretle_sunucudan_video_silinmis", content = screen(waits, 340_000, AnalysisUi("m3", JobLoad.VIDEO_MISSING), plays = false, fromServer = true))
        shot("19_isaretle_erisim_yok", content = screen(waits, 340_000, AnalysisUi("m3", JobLoad.NO_ACCESS), plays = false, of = watched.copy(noAccess = true)))
        // A phone on its side, and small phones with large text.
        shotOn("yan_19_isaretle_acik", "+w891dp-h411dp-land", content = screen(open, 368_000))
        shotOn("yan_19_isaretle_arada_koyu", "+w891dp-h411dp-land", dark = true, content = screen(between, 340_000))
        shotOn("yan_kucuk_19_isaretle_arada", "+w568dp-h320dp-land", content = screen(between, 340_000))
        shotOn("yan_kucuk_buyuk_yazi_19_isaretle_cakisma", "+w568dp-h320dp-land", fontScale = 1.5f, content = screen(clash, 370_000, plays = false))
        shotOn("yan_kucuk_buyuk_yazi_19_isaretle_sunucudan", "+w568dp-h320dp-land", fontScale = 1.5f, content = screen(first, 0, plays = false, fromServer = true))
        shotOn("kucuk_buyuk_yazi_19_isaretle_sunucudan", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(first, 0, plays = false, fromServer = true))
        shotOn("yan_kucuk_buyuk_yazi_19_isaretle_donus_acik_servis", "+w568dp-h320dp-land", fontScale = 1.5f, content = screen(open, 368_000, plays = false))
        shotOn("kucuk_buyuk_yazi_19_isaretle_cakisma", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(clash, 370_000, plays = false))
        shotOn("kucuk_buyuk_yazi_19_isaretle_donus_acik_servis", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(open, 368_000, plays = false))
        shotOn("kucuk_19_isaretle_acik", "+w320dp-h568dp-port", content = screen(open, 368_000))
        shotOn("kucuk_buyuk_yazi_19_isaretle_acik", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(open, 368_000))
        shotOn("kucuk_buyuk_yazi_19_isaretle_uzun_adlar", "+w320dp-h568dp-port", fontScale = 1.5f, content = screen(open, 368_000, of = longNames))
        shotOn("buyuk_yazi_19_isaretle_arada", "+w411dp-h891dp-port", fontScale = 1.5f, content = screen(between, 340_000))
        dialogShot("19_isaret_sil") {
            ConfirmDialog(
                stringResource(R.string.mark_delete_title), stringResource(R.string.mark_delete_body),
                stringResource(R.string.mark_refused_delete), {}, {},
            )
        }
    }

    /** What the other screens of the match say on the way into the marking screen, and while marks wait on the phone. */
    @Test fun s19_marking_on_other_screens() {
        val waiting = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME"), RallyMark(20_000, 29_000, "AWAY")), atMs = 30_000)
        val refused = Marking(marks = listOf(RallyMark(1_000, 9_000, "HOME", refused = "RALLY_OVERLAP")), atMs = 30_000)
        val byHand = job(AnalysisSummary.COMPLETE, mock = false, open = 0, failure = "NO_RALLIES_FOUND").copy(proposed = null)
        val failed = AnalysisSummary("j1", AnalysisSummary.FAILED, mock = false, reviewOpen = 0, reviewTotal = 0)
        val openServe = Marking(jobId = "j1", openServeMs = 60_000, atMs = 65_000)
        fun status(marking: Marking?, job: AnalysisJob?, load: JobLoad = JobLoad.READY): @Composable () -> Unit = {
            StatusScreen(match("m3", analysis = failed).copy(marking = marking), null, AnalysisUi("m3", load, job), null, {}, {}, {}, {}, {}, {}, {}, onMark = {})
        }
        fun stopped(code: String) = job(AnalysisSummary.FAILED, mock = false, open = 0, failure = code).copy(canAddRallies = true)
        shot("07_analiz_durdu_isaretle", content = status(null, stopped("NO_RALLIES_FOUND")))
        shot("07_analiz_durdu_isaretle_koyu", dark = true, content = status(null, stopped("NO_RALLIES_FOUND")))
        shot("07_analiz_durdu_isaretle_ikinci", content = status(null, stopped("JOB_TIMEOUT")))
        shot("07_analiz_durdu_bekleyen", content = status(waiting, stopped("NO_RALLIES_FOUND")))
        shot("07_isaretleme_suruyor", content = status(Marking(jobId = "j1", atMs = 30_000), byHand))
        shot("07_isaretleme_suruyor_koyu", dark = true, content = status(Marking(jobId = "j1", atMs = 30_000), byHand))
        shot("07_isaretleme_suruyor_acik_servis", content = status(openServe, byHand))
        shot("07_isaretler_alinmiyor", content = status(waiting, job(AnalysisSummary.CANCELLED, mock = false, open = 0)))
        shot("07_isaretler_yalniz_telefonda", content = status(waiting, null, JobLoad.VIDEO_MISSING))
        shot("07_isaretler_baglanti_yok", content = status(waiting.copy(jobId = "j1"), null, JobLoad.UNREACHABLE))
        shot("07_isaretler_erisim_yok", content = status(waiting, null, JobLoad.NO_ACCESS))
        shot("07_isaretler_erisim_yok_koyu", dark = true, content = status(waiting, null, JobLoad.NO_ACCESS))
        dialogShot("07_isaretler_telefondan_kaldir") {
            ConfirmDialog(
                stringResource(R.string.remove_from_phone_title), stringResource(R.string.remove_from_phone_body) + " " + stringResource(R.string.mark_only_here_no_access, 2),
                stringResource(R.string.action_remove_from_phone), {}, {},
            )
        }
        // The person has seen the match to its end, or has confirmed the list.
        shot("07_elle_liste", content = status(Marking(jobId = "j1", atMs = 30_000, finished = true), byHand))
        shot("07_elle_liste_koyu", dark = true, content = status(Marking(jobId = "j1", atMs = 30_000, finished = true), byHand))
        shotOn("kucuk_buyuk_yazi_07_analiz_durdu_isaretle", "+w320dp-h568dp-port", fontScale = 1.5f, content = status(null, stopped("NO_RALLIES_FOUND")))
        fun list(rallies: RallyList, marking: Marking?): @Composable () -> Unit = { RalliesScreen(finished.copy(marking = marking), listState(rallies), {}, {}, {}, {}, {}, {}, onMark = {}) }
        val empty = decidedList.copy(rallies = emptyList(), matches = emptyList(), version = 0)
        shot("11_ralli_listesi_bos", content = list(empty, null))
        shot("11_ralli_listesi_bos_koyu", dark = true, content = list(empty, null))
        shot("11_ralli_listesi_isaretle", content = list(decidedList, null))
        shot("11_ralli_listesi_bekleyen", content = list(decidedList, waiting))
        shot("11_ralli_listesi_bekleyen_koyu", dark = true, content = list(decidedList, waiting))
        shot("11_ralli_listesi_reddedilen", content = list(decidedList, refused))
        shot("11_ralli_listesi_acik_servis", content = list(decidedList, openServe))
        shot("11_ralli_listesi_baglanti_yok_isaretler") {
            RalliesScreen(finished.copy(marking = waiting.copy(jobId = "j1")), AnalysisUi("m1", JobLoad.UNREACHABLE), {}, {}, {}, {}, {}, {}, onMark = {})
        }
        shot("11_ralli_listesi_erisim_yok_isaretler") {
            RalliesScreen(finished.copy(marking = waiting.copy(jobId = "j1")), AnalysisUi("m1", JobLoad.NO_ACCESS), {}, {}, {}, {}, {}, {}, onMark = {})
        }
        shotOn("12_ralli_ekle_uzun_bosluk", "+w411dp-h1100dp-port") {
            RallyEditorScreen(EditTarget.OfGap(300_000, 420_000), listState(waitingList), FakeControl(300_000).video, { _, _ -> }, {}, {}, { _, _ -> }, {}, onMark = {})
        }
        val made = report.copy(ralliesProposed = null, ralliesTotal = 42, ralliesUserCreated = 42, failureCode = "NO_RALLIES_FOUND", corrections = 42)
        shotOn("09_mac_raporu_elle_liste", "+w411dp-h2400dp-port") { ReportScreen(finished.copy(marking = Marking(atMs = 5)), ReportLoad.READY, made, {}, {}, {}, {}, {}, onMark = {}) }
        shotOn("09_mac_raporu_elle_liste_bekleyen_koyu", "+w411dp-h2400dp-port", dark = true) { ReportScreen(finished.copy(marking = waiting), ReportLoad.READY, made, {}, {}, {}, {}, {}, onMark = {}) }
        shotOn("09_mac_raporu_elle_liste_acik_servis", "+w411dp-h2400dp-port") { ReportScreen(finished.copy(marking = openServe), ReportLoad.READY, made, {}, {}, {}, {}, {}, onMark = {}) }
        shot("09_mac_raporu_baglanti_yok_isaretler") { ReportScreen(finished.copy(marking = waiting.copy(jobId = "j1")), ReportLoad.UNREACHABLE, null, {}, {}, {}, {}, {}, onMark = {}) }
        val marked = state.copy(matches = listOf(match("m5", analysis = failed).copy(marking = waiting), match("m6", analysis = failed)))
        shot("maclar_isaretleme_suruyor") { MatchesScreen(marked, {}, {}) }
        shot("maclar_isaretleme_suruyor_koyu", dark = true) { MatchesScreen(marked, {}, {}) }
        shot("02_ana_ekran_isaretleme_suruyor") { HomeScreen(marked, {}, {}, {}, {}, {}) }
    }

    @Test fun s09_s10_report() {
        shot("09_mac_raporu") { ReportScreen(finished, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        // The user confirmed the list, so no number carries a plus sign, and the user's corrections are named as a source.
        shot("09_mac_raporu_liste_onayli") {
            val exact = report.copy(
                verificationStatus = "VERIFIED", scoreStatus = "MEASURED", ralliesMayBeMissing = false, listConfirmed = true, ralliesOpen = 0, ralliesUnresolved = 0,
                ralliesVerified = 40, ralliesUserCreated = 2, corrections = 5,
                home = report.home.copy(points = StatValue(28, "MEASURED")), away = report.away.copy(points = StatValue(25, "MEASURED")),
            )
            ReportScreen(finished, ReportLoad.READY, exact, {}, {}, {}, {}, {})
        }
        shot("09_mac_raporu_yok") { ReportScreen(match("m4"), ReportLoad.NONE, null, {}, {}, {}, {}, {}) }
        shot("09_mac_raporu_kararsiz_ralli") { ReportScreen(finished, ReportLoad.READY, report.copy(scoreStoppedAtRally = 29), {}, {}, {}, {}, {}) }
        shot("09_mac_raporu_koyu", dark = true) { ReportScreen(finished, ReportLoad.READY, report, {}, {}, {}, {}, {}) }
        shot("09_mac_raporu_demo") { ReportScreen(finished, ReportLoad.READY, report.copy(mock = true, analyzerId = "demo", analyzerKind = "MOCK"), {}, {}, {}, {}, {}) }
        // The rule line closes the last card of the report, so a tall window keeps it in the picture.
        shotOn("09_mac_raporu_kural", "+w411dp-h2400dp-port") {
            // Set scores a server counting to 21 could give.
            ReportScreen(finished, ReportLoad.READY, report.copy(rules = MatchRules(2, 21, 15), matches = listOf(part(SetScore(1, 21, 18, true), SetScore(2, 3, 4, false)))), {}, {}, {}, {}, {})
        }
        shot("10_oyuncu_istatistik") { PlayersScreen(finished, report, players, teams[1].players) {} }
        shot("09_mac_raporu_eski_sunucu") { ReportScreen(finished, ReportLoad.OUTDATED, null, {}, {}, {}, {}, {}) }
        // Slice B3: the server does not show the match to this account.
        shot("09_mac_raporu_erisim_yok") { ReportScreen(finished, ReportLoad.NO_ACCESS, null, {}, {}, {}, {}, {}) }
        shot("09_mac_raporu_erisim_yok_koyu", dark = true) { ReportScreen(finished, ReportLoad.NO_ACCESS, null, {}, {}, {}, {}, {}) }
        shotOn("kucuk_buyuk_yazi_09_mac_raporu_erisim_yok", "+w320dp-h568dp-port", fontScale = 1.5f) { ReportScreen(finished, ReportLoad.NO_ACCESS, null, {}, {}, {}, {}, {}) }
        // Home wins two matches and away one; the count stops in a fourth part. Every number is invented.
        val severalMatches = report.copy(
            matches = listOf(
                part(SetScore(1, 25, 20, true), SetScore(2, 25, 18, true), SetScore(3, 25, 10, true), kind = MatchPart.MATCH, winner = "HOME"),
                part(SetScore(1, 18, 25, true), SetScore(2, 20, 25, true), SetScore(3, 23, 25, true), number = 2, kind = MatchPart.MATCH, winner = "AWAY"),
                part(SetScore(1, 25, 21, true), SetScore(2, 25, 19, true), SetScore(3, 25, 17, true), number = 3, kind = MatchPart.MATCH, winner = "HOME"),
                part(SetScore(1, 25, 22, true), SetScore(2, 24, 23, false), number = 4, kind = MatchPart.STOPPED),
            ),
            scoreStoppedAtRally = 431,
        )
        shotOn("09_mac_raporu_coklu_mac", "+w411dp-h2400dp-port") { ReportScreen(finished, ReportLoad.READY, severalMatches, {}, {}, {}, {}, {}) }
        // On a confirmed list only the part the count stopped in keeps the plus.
        shotOn("09_mac_raporu_coklu_mac_onayli_koyu", "+w411dp-h2400dp-port", dark = true) {
            ReportScreen(finished, ReportLoad.READY, severalMatches.copy(ralliesMayBeMissing = false, listConfirmed = true), {}, {}, {}, {}, {})
        }
    }

    @Test fun s13_rules() {
        val chosen = MatchRules(2, 21, 15)
        shot("13_mac_kurali") { MatchRulesScreen(MatchRules.FIVB, {}, {}) }
        shot("13_mac_kurali_secim") { MatchRulesScreen(MatchRules.FIVB, {}, {}, initial = chosen) }
        shot("13_mac_kurali_liste_onayli") { MatchRulesScreen(MatchRules.FIVB, {}, {}, onList = true, listConfirmed = true, initial = chosen) }
        shot("13_mac_kurali_gonderiliyor") { MatchRulesScreen(MatchRules.FIVB, {}, {}, onList = true, sending = true, initial = chosen) }
        shot("13_mac_kurali_ret") { MatchRulesScreen(MatchRules.FIVB, {}, {}, onList = true, problem = CorrectionProblem.REFUSED, initial = chosen) }
        shot("13_mac_kurali_eski_kural") { MatchRulesScreen(MatchRules(2, 25, 25), {}, {}, onList = true, problem = CorrectionProblem.STALE, initial = chosen) }
        shot("13_mac_kurali_koyu", dark = true) { MatchRulesScreen(MatchRules.FIVB, {}, {}) }
        shotOn("kucuk_13_mac_kurali_liste_onayli", "+w320dp-h568dp-port") {
            MatchRulesScreen(MatchRules.FIVB, {}, {}, onList = true, listConfirmed = true, initial = chosen)
        }
        shotOn("buyuk_yazi_13_mac_kurali_secim", "+w411dp-h891dp-port", fontScale = 1.5f) { MatchRulesScreen(MatchRules.FIVB, {}, {}, initial = chosen) }
        // The longest notice of the screen where it has the least room: the narrowest phone with large text.
        shotOn("kucuk_buyuk_yazi_13_mac_kurali_eski_kural", "+w320dp-h568dp-port", fontScale = 1.5f) {
            MatchRulesScreen(MatchRules(2, 25, 15), {}, {}, onList = true, problem = CorrectionProblem.STALE, initial = chosen)
        }
    }

    // ----- accounts (slice B2). The fields hold invented values; a password shows as dots. -----

    @Test fun s14_s15_accounts() {
        val signedOut = state.copy(account = AccountUi())
        val server: @Composable () -> Unit = { ServerSection(signedOut, {}, {}) }
        // The server choice of the login screen follows its account call: it waits while one is on its way.
        fun login(account: AccountUi = AccountUi()): @Composable () -> Unit = {
            LoginScreen(account, { _, _ -> }, {}, server = { ServerSection(signedOut.copy(account = account), {}, {}) }, initialUsername = "deneme", initialPassword = "uzun bir şifre 42")
        }
        // Slice B4: the form follows health's sign-up mode. Under OPEN the code field hides behind Kayıt Kodum Var; a form
        // that holds a code shows it, with the open-only sentence below the hint.
        val code = "ABCD-EFGH-JKMN-PQRS"
        fun register(account: AccountUi = AccountUi(), username: String? = null, signup: SignupMode? = SignupMode.OPEN, initialCode: String = ""): @Composable () -> Unit = {
            RegisterScreen(
                account, { _, _, _, _ -> }, {}, {}, server = server, initialDisplayName = "Çağrı Öztürk", initialUsername = username, initialPassword = "uzun bir şifre 42",
                initialCode = initialCode, signup = signup,
            )
        }
        // The start text by health's sign-up mode: OPEN, LINK and unread.
        shot("14a_baslangic") { StartScreen({}, {}, signup = SignupMode.OPEN) }
        shot("14a_baslangic_koyu", dark = true) { StartScreen({}, {}, signup = SignupMode.OPEN) }
        shot("14a_baslangic_link") { StartScreen({}, {}, signup = SignupMode.LINK) }
        shot("14a_baslangic_okunmadi") { StartScreen({}, {}, signup = null) }
        // A build without a server address (a release build) can neither open an account nor log in.
        shot("14a_baslangic_sunucusuz") { StartScreen({}, {}, serverConfigured = false) }
        shot("14a_baslangic_sunucusuz_koyu", dark = true) { StartScreen({}, {}, serverConfigured = false) }
        shotOn("kucuk_buyuk_yazi_14a_baslangic_sunucusuz", "+w320dp-h568dp-port", fontScale = 1.5f) { StartScreen({}, {}, serverConfigured = false) }
        // The same width and text size in a tall window: the whole text, below the fold of a small phone.
        shotOn("kucuk_buyuk_yazi_14a_baslangic_sunucusuz_tamami", "+w320dp-h900dp-port", fontScale = 1.5f) { StartScreen({}, {}, serverConfigured = false) }
        shot("14_giris", content = login())
        shot("14_giris_koyu", dark = true, content = login())
        shot("14_giris_hata", content = login(AccountUi(problem = AuthProblem.LoginFailed)))
        shot("14_giris_oturum_kapandi", content = login(AccountUi(sessionEnded = true)))
        shot("14_giris_bekliyor", content = login(AccountUi(busy = true)))
        // The server choice waits while the login is on its way; a tall window shows it below the form.
        shotOn("14_giris_bekliyor_sunucu", "+w411dp-h1300dp-port", content = login(AccountUi(busy = true)))
        shot("14_giris_sunucu_degisti", content = login(AccountUi(problem = AuthProblem.ServerChanged)))
        // The app waits out a SERVER_BUSY answer before its next try.
        val retrying = AccountUi(busy = true, retryingAfterBusy = true)
        shot("14_giris_sunucu_mesgul", content = login(retrying))
        shotOn("kucuk_buyuk_yazi_14_giris_sunucu_mesgul", "+w320dp-h568dp-port", fontScale = 1.5f, content = login(retrying))
        // A deletion whose answer was lost: the offer, its question and its outcome.
        val doubt = AccountUi(unconfirmedDeletion = com.voleybolveveleybol.volleystat.UnconfirmedDeletion("user-1", "deneme"))
        shot("14_giris_silme_belirsiz", content = login(doubt))
        shot("14_giris_silme_belirsiz_koyu", dark = true, content = login(doubt))
        shotOn("kucuk_buyuk_yazi_14_giris_silme_belirsiz", "+w320dp-h568dp-port", fontScale = 1.5f, content = login(doubt))
        val deleted = com.voleybolveveleybol.volleystat.AccountChange.PHONE_DATA_DELETED
        shot("14_giris_telefondan_silindi", content = login(AccountUi(confirmed = deleted, deletedFromPhone = doubt.unconfirmedDeletion)))
        // The same when the phone can no longer read the username (a new keystore key, a damaged deletions.bin).
        val unnamed = com.voleybolveveleybol.volleystat.UnconfirmedDeletion("user-1", null)
        shot("14_giris_silme_belirsiz_adsiz", content = login(AccountUi(unconfirmedDeletion = unnamed)))
        shotOn("kucuk_buyuk_yazi_14_giris_silme_belirsiz_adsiz", "+w320dp-h568dp-port", fontScale = 1.5f, content = login(AccountUi(unconfirmedDeletion = unnamed)))
        shot("14_giris_telefondan_silindi_adsiz", content = login(AccountUi(confirmed = deleted, deletedFromPhone = unnamed)))
        shotOn("kucuk_buyuk_yazi_14_giris", "+w320dp-h568dp-port", fontScale = 1.5f, content = login(AccountUi(problem = AuthProblem.TooManyAttempts(AttemptScope.DEVICE, 120))))
        shot("15_hesap_olustur", content = register())
        shot("15_hesap_olustur_koyu", dark = true, content = register())
        // The whole form in one picture: Kayıt Kodum Var, the open sign-up sentence and the server choice sit below the first screen.
        shotOn("15_hesap_olustur_tamami", "+w411dp-h1500dp-port", content = register())
        // The field Kayıt Kodum Var opened, with B2's hint and the sentence that holds only under OPEN.
        shotOn("15_hesap_olustur_kod_acik", "+w411dp-h1500dp-port", content = register(initialCode = code))
        shotOn("kucuk_buyuk_yazi_15_hesap_olustur_kod_acik", "+w320dp-h1900dp-port", fontScale = 1.5f, content = register(initialCode = code))
        // A server started with `link`: B2's layout, the field at once.
        shotOn("15_hesap_olustur_link", "+w411dp-h1500dp-port", content = register(signup = SignupMode.LINK, initialCode = code))
        // NO_LINK switched the form to the LINK layout.
        val closed = AccountUi(problem = AuthProblem.SignupClosed(SignupClosedReason.NO_LINK), signup = SignupMode.LINK)
        shot("15_hesap_olustur_kapali", content = register(closed, signup = SignupMode.LINK))
        shot("15_hesap_olustur_alinmis_ad", content = register(AccountUi(problem = AuthProblem.UsernameTaken), username = "cagri.ozturk42"))
        shotOn("kucuk_buyuk_yazi_15_hesap_olustur", "+w320dp-h568dp-port", fontScale = 1.5f, content = register())
        // The refusals whose texts name the server's whole rule.
        shot("15_hesap_olustur_tekrarli_sifre", content = register(AccountUi(problem = AuthProblem.PasswordRejected(PasswordRule.REPETITIVE))))
        shot("15_hesap_olustur_gecersiz_ad", content = register(AccountUi(problem = AuthProblem.DisplayNameInvalid)))
        shotOn("kucuk_buyuk_yazi_15_hesap_olustur_gecersiz_ad", "+w320dp-h568dp-port", fontScale = 1.5f, content = register(AccountUi(problem = AuthProblem.DisplayNameInvalid)))
        val old = LegacyQuestion(listOf("Hazırlık Maçı", "A Takımı - B Takımı", "Lig Maçı"), teams = 2, recordings = 3, draft = true)
        shot("15b_eski_veriler") { LegacyScreen(old, saveFailed = false, moving = false) {} }
        shot("15b_eski_veriler_koyu", dark = true) { LegacyScreen(old, saveFailed = false, moving = false) {} }
        // One team has one roster.
        shot("15b_eski_veriler_tek_takim") { LegacyScreen(LegacyQuestion(listOf("Hazırlık Maçı"), teams = 1, recordings = 0, draft = false), saveFailed = false, moving = false) {} }
        val signedIn = AccountUi(user = AccountUser("user-1", "deneme", "Deneme"))
        shot("15c_sifre_degistir") { PasswordChangeScreen(signedIn.copy(problem = AuthProblem.PasswordWrong), { _, _ -> }, {}) }
        // The list holds matches that went to a server, so the screen names those an older server stored.
        shot("15d_hesabi_sil") { DeleteAccountScreen(signedIn, holdsUploadedMatches = true, onDelete = {}, onBack = {}) }
        shot("15d_hesabi_sil_koyu", dark = true) { DeleteAccountScreen(signedIn, holdsUploadedMatches = true, onDelete = {}, onBack = {}) }
        shotOn("kucuk_buyuk_yazi_15d_hesabi_sil", "+w320dp-h568dp-port", fontScale = 1.5f) {
            DeleteAccountScreen(signedIn, holdsUploadedMatches = true, onDelete = {}, onBack = {})
        }
        // The same width and text size in a tall window: the notice sits below the fold of a small phone. B4's team
        // sentences made the notice longer, so the window holds the whole notice and the password field.
        shotOn("kucuk_buyuk_yazi_15d_hesabi_sil_tamami", "+w320dp-h1700dp-port", fontScale = 1.5f) {
            DeleteAccountScreen(signedIn, holdsUploadedMatches = true, onDelete = {}, onBack = {})
        }
        // The account card at the top of the profile.
        shotOn("profil_hesap", "+w411dp-h1100dp-port") { ProfileScreen(state, "0.10.0", {}, {}, {}, { true }) }
        // While someone is signed in, the server choice is read-only.
        shotOn("profil_sunucu_oturum_acik", "+w411dp-h500dp-port") {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(androidx.compose.material3.MaterialTheme.colorScheme.background)) { ServerSection(state, {}, {}) }
        }
        shotOn("profil_hesap_koyu", "+w411dp-h1100dp-port", dark = true) { ProfileScreen(state, "0.10.0", {}, {}, {}, { true }) }
        // A password change confirmed after Android rebuilt its screen: the password manager did not get it.
        val notHandedOver = state.copy(account = state.account.copy(confirmed = AccountChange.PASSWORD, newPasswordNotHandedOver = com.voleybolveveleybol.volleystat.PasswordNotHandedOver.SCREEN_REBUILT))
        shotOn("profil_sifre_iletilemedi", "+w411dp-h1300dp-port") { ProfileScreen(notHandedOver, "0.10.0", {}, {}, {}, { true }) }
        shotOn("profil_sifre_iletilemedi_koyu", "+w411dp-h1300dp-port", dark = true) { ProfileScreen(notHandedOver, "0.10.0", {}, {}, {}, { true }) }
        shotOn("kucuk_buyuk_yazi_profil_sifre_iletilemedi", "+w320dp-h1900dp-port", fontScale = 1.5f) { ProfileScreen(notHandedOver, "0.10.0", {}, {}, {}, { true }) }
        // The user left the screen while the change was on its way, or edited the new password meanwhile.
        fun notHandedOver(reason: com.voleybolveveleybol.volleystat.PasswordNotHandedOver) =
            state.copy(account = state.account.copy(confirmed = AccountChange.PASSWORD, newPasswordNotHandedOver = reason))
        val left = notHandedOver(com.voleybolveveleybol.volleystat.PasswordNotHandedOver.SCREEN_LEFT)
        val edited = notHandedOver(com.voleybolveveleybol.volleystat.PasswordNotHandedOver.PASSWORD_EDITED)
        shotOn("profil_sifre_iletilemedi_cikildi", "+w411dp-h1300dp-port") { ProfileScreen(left, "0.10.0", {}, {}, {}, { true }) }
        shotOn("profil_sifre_iletilemedi_degistirildi", "+w411dp-h1300dp-port") { ProfileScreen(edited, "0.10.0", {}, {}, {}, { true }) }
        shotOn("profil_sifre_iletilemedi_degistirildi_koyu", "+w411dp-h1300dp-port", dark = true) { ProfileScreen(edited, "0.10.0", {}, {}, {}, { true }) }
        shotOn("kucuk_buyuk_yazi_profil_sifre_iletilemedi_degistirildi", "+w320dp-h2200dp-port", fontScale = 1.5f) { ProfileScreen(edited, "0.10.0", {}, {}, {}, { true }) }
        // The user left the screen while the change was on its way, and its answer was lost.
        val unknown = state.copy(
            account = state.account.copy(
                afterLeave = com.voleybolveveleybol.volleystat.OutcomeAfterLeave(AccountChange.PASSWORD, com.voleybolveveleybol.volleystat.data.AuthProblem.Unreachable, outcomeUnknown = true),
            ),
        )
        shotOn("profil_sifre_sonucu_bilinmiyor", "+w411dp-h1300dp-port") { ProfileScreen(unknown, "0.10.0", {}, {}, {}, { true }) }
        shotOn("profil_sifre_sonucu_bilinmiyor_koyu", "+w411dp-h1300dp-port", dark = true) { ProfileScreen(unknown, "0.10.0", {}, {}, {}, { true }) }
        shotOn("kucuk_buyuk_yazi_profil_sifre_sonucu_bilinmiyor", "+w320dp-h2200dp-port", fontScale = 1.5f) { ProfileScreen(unknown, "0.10.0", {}, {}, {}, { true }) }
    }
}
