package com.voleybolveveleybol.volleystat

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.voleybolveveleybol.volleystat.model.EditTarget
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.PlaybackSource
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.gapTarget
import com.voleybolveveleybol.volleystat.model.keepPlaying
import com.voleybolveveleybol.volleystat.model.playbackSource
import com.voleybolveveleybol.volleystat.model.rallyTarget
import com.voleybolveveleybol.volleystat.model.marksOpen
import com.voleybolveveleybol.volleystat.model.status
import com.voleybolveveleybol.volleystat.model.winnerOf
import com.voleybolveveleybol.volleystat.ui.screens.Clip
import com.voleybolveveleybol.volleystat.ui.screens.ClipPlayer
import com.voleybolveveleybol.volleystat.ui.screens.DeleteAccountScreen
import com.voleybolveveleybol.volleystat.ui.screens.EditorVideo
import com.voleybolveveleybol.volleystat.ui.screens.GuideScreen
import com.voleybolveveleybol.volleystat.ui.screens.HomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.LegacyScreen
import com.voleybolveveleybol.volleystat.ui.screens.LoginScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchTeamsScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchesScreen
import com.voleybolveveleybol.volleystat.ui.screens.PasswordChangeScreen
import com.voleybolveveleybol.volleystat.ui.screens.PlayersScreen
import com.voleybolveveleybol.volleystat.ui.screens.ProfileAccountActions
import com.voleybolveveleybol.volleystat.ui.screens.ProfileScreen
import com.voleybolveveleybol.volleystat.ui.screens.RalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.RallyEditorScreen
import com.voleybolveveleybol.volleystat.ui.screens.RallyEditorWaiting
import com.voleybolveveleybol.volleystat.ui.screens.RecordRoute
import com.voleybolveveleybol.volleystat.ui.screens.RecordingActions
import com.voleybolveveleybol.volleystat.ui.screens.RegisterScreen
import com.voleybolveveleybol.volleystat.ui.screens.ServerSection
import com.voleybolveveleybol.volleystat.ui.screens.StartScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReportScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReviewScreen
import com.voleybolveveleybol.volleystat.ui.screens.StatusScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamRosterScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamsScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamSeatsScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamActions
import com.voleybolveveleybol.volleystat.ui.screens.TeamBlockedScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamJerseyScreen
import com.voleybolveveleybol.volleystat.ui.screens.TeamSettingsScreen
import androidx.compose.ui.graphics.asImageBitmap
import com.voleybolveveleybol.volleystat.ui.screens.NewJoinsBadge
import com.voleybolveveleybol.volleystat.ui.screens.VideoCheckScreen
import com.voleybolveveleybol.volleystat.ui.screens.VideoSourceScreen
import com.voleybolveveleybol.volleystat.ui.screens.WelcomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.MarkRalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.rememberEditorVideo
import com.voleybolveveleybol.volleystat.ui.screens.MatchRulesScreen
import java.io.File
import java.time.LocalDate

private object Routes {
    const val WELCOME = "welcome"
    /** The first start without any account on this phone. */
    const val START = "start"
    const val LOGIN = "login"
    const val REGISTER = "register"
    /** The question of the first login about the data app 0.7 kept without an account. */
    const val LEGACY = "legacy"
    const val HOME = "home"
    /** Şifreyi Değiştir and Hesabı Sil, opened from the profile. */
    const val PASSWORD = "account/password"
    const val DELETE_ACCOUNT = "account/delete"
    const val MATCHES = "matches"
    const val TEAMS = "teams"
    const val PROFILE = "profile"
    /** A team the server holds (slice B4). */
    const val TEAM = "team/{id}"
    /** Takım Kur. */
    const val NEW_TEAM = "teams/new"
    /** As ve Yedek Yerleri of a team (captain). */
    const val TEAM_SEATS = "team/{id}/seats"
    /** Takım Ayarları: the name, the usual match day and time, and the logo (captain). */
    const val TEAM_SETTINGS = "team/{id}/settings"
    /** Çıkarılanlar (captain). */
    const val TEAM_BLOCKED = "team/{id}/blocked"
    /** Forma Numaran: the account's own jersey in the team. */
    const val TEAM_JERSEY = "team/{id}/jersey"
    /** A local roster of the personal flow, opened from New Match's team step. */
    const val ROSTER = "roster/{id}"
    const val NEW_MATCH = "new/match"
    /** Screen 13 on the rule of the draft. Saving only changes the draft. */
    const val NEW_RULES = "new/rules"
    const val NEW_TEAMS = "new/teams"
    const val NEW_VIDEO = "new/video"
    const val NEW_RECORD = "new/record"
    const val NEW_CHECK = "new/check"
    const val GUIDE = "guide"
    const val STATUS = "status/{id}"
    const val REVIEW = "review/{id}"
    /** The review, opened on the winner question of one rally. */
    const val REVIEW_AT = "review/{id}/at/{rally}"
    /** The review, opened on the winner question of the rally the set score stops at. */
    const val REVIEW_STOP = "review/{id}/stop"
    const val REPORT = "report/{id}"
    const val PLAYERS = "players/{id}"
    const val RALLIES = "rallies/{id}"
    /** Screen 13 on the rule the server counts the rally list of a match with. Saving sends it. */
    const val RULES = "rules/{id}"
    /** The range editor on one rally of the list. */
    const val RALLY = "rally/{id}/{rally}"
    /** The range editor on the pause that holds the moment {at} of the video. */
    const val GAP = "gap/{id}/{at}"
    /** The marking screen, at the moment {at} of the video or where the person stopped. */
    const val MARK = "mark/{id}?at={at}"
    fun team(id: String) = "team/$id"
    fun teamSeats(id: String) = "team/$id/seats"
    fun teamSettings(id: String) = "team/$id/settings"
    fun teamBlocked(id: String) = "team/$id/blocked"
    fun teamJersey(id: String) = "team/$id/jersey"
    fun roster(id: String) = "roster/$id"
    fun status(id: String) = "status/$id"
    fun review(id: String) = "review/$id"
    fun reviewAt(id: String, rallyId: String) = "review/$id/at/$rallyId"
    fun reviewStop(id: String) = "review/$id/stop"
    /** Every route the review opens on. */
    val REVIEWS = setOf(REVIEW, REVIEW_AT, REVIEW_STOP)
    fun report(id: String) = "report/$id"
    fun players(id: String) = "players/$id"
    fun rallies(id: String) = "rallies/$id"
    fun rules(id: String) = "rules/$id"
    fun rally(id: String, rallyId: String) = "rally/$id/$rallyId"
    fun gap(id: String, atMs: Long) = "gap/$id/$atMs"
    fun mark(id: String, atMs: Long? = null) = "mark/$id" + if (atMs != null) "?at=$atMs" else ""
}

/** The screens a phone shows while nobody is signed in. */
private val signedOutRoutes = setOf(Routes.START, Routes.LOGIN, Routes.REGISTER)

/** The screen the app opens on for [entry]. */
private fun routeOf(entry: Entry) = when (entry) {
    Entry.WELCOME -> Routes.WELCOME
    Entry.START -> Routes.START
    Entry.LOGIN -> Routes.LOGIN
    Entry.LEGACY -> Routes.LEGACY
    Entry.HOME -> Routes.HOME
}

/** Whether [route] belongs to what the app shows at [entry]. Within the signed-out screens and within the account's screens the user moves freely. */
private fun fits(route: String, entry: Entry) = when (entry) {
    Entry.WELCOME -> route == Routes.WELCOME
    Entry.START, Entry.LOGIN -> route in signedOutRoutes
    Entry.LEGACY -> route == Routes.LEGACY
    Entry.HOME -> route !in signedOutRoutes && route != Routes.LEGACY && route != Routes.WELCOME
}

private class Tab(val route: String, val label: Int, val icon: Int, val selectedIcon: Int)

private val tabs = listOf(
    Tab(Routes.HOME, R.string.nav_home, R.drawable.ic_home, R.drawable.ic_home_filled),
    Tab(Routes.MATCHES, R.string.nav_matches, R.drawable.ic_sports_volleyball, R.drawable.ic_sports_volleyball_filled),
    Tab(Routes.TEAMS, R.string.nav_teams, R.drawable.ic_groups, R.drawable.ic_groups_filled),
    Tab(Routes.PROFILE, R.string.nav_profile, R.drawable.ic_person, R.drawable.ic_person_filled),
)

/**
 * Whether the display has to stay on. The camera records only while it is on, and the upload and the copy of a recording run
 * inside the app's process, which the phone may stop soon after the display went dark. An upload that has waited for its connection for a long time
 * ([LONG_WAIT_MS]) lets the display go, and it takes the display back when a step goes through. [filming] is the camera screen.
 * [marking] is the marking screen while the match plays: for minutes nobody touches the phone there, and everybody looks at it.
 */
internal fun screenNeeded(filming: Boolean, upload: UploadProgress?, copy: RecordingCopy? = null, marking: Boolean = false): Boolean =
    filming || marking || copy?.running == true || (upload?.running == true && !upload.waitingLong)

/**
 * What a screen tells its player beside the address: the [question] the player stands next to, and [onFailed], through which the
 * player says that it can not read the address. The screen may then have another one for it. With [playing] false the player
 * opens standing still.
 */
class PlayerCall(val question: String, val playing: Boolean = true, val onFailed: () -> Unit)

/** What the player of one screen, or of one question, reads from. */
private class Playing {
    /** What it was given last. */
    var source: PlaybackSource? = null
    /** It failed, so there is no clip any more that a new source would interrupt. */
    var failed by mutableStateOf(false)
}

@Composable
fun VolleyStatApp(
    viewModel: AppViewModel = viewModel(),
    /**
     * The video of the range editor, read with [headers] on every request to the server. A test puts a stand-in
     * here, because no player runs in a test, and sees what the player would be given.
     */
    editorVideo: @Composable PlayerCall.(url: String, startMs: Long, headers: Map<String, String>) -> EditorVideo =
        { url, startMs, headers -> rememberEditorVideo(url, startMs, headers, onFailed, playing) },
    /** The clip of a review card, read with [headers] on every request to the server. A test puts a stand-in here, as for [editorVideo]. */
    clipPlayer: @Composable PlayerCall.(url: String, startMs: Long, endMs: Long, headers: Map<String, String>) -> Unit =
        { url, startMs, endMs, headers -> ClipPlayer(Clip(question, url, startMs, endMs), headers, onFailed) },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val analysis by viewModel.analysis.collectAsStateWithLifecycle()
    val nav = rememberNavController()
    val screen = nav.currentBackStackEntryAsState().value
    val route = screen?.destination?.route
    // Every screen of a match names it, and the round of the lists leaves the match of an open screen alone.
    SideEffect { viewModel.openMatch = screen?.arguments?.getString("id") }
    val scheme = MaterialTheme.colorScheme
    // The one place that keeps the display on, for every screen of the app.
    val view = LocalView.current
    // The camera screens that have a camera. Two of them overlap while one fades out and the person opens the next.
    var filming by remember { mutableIntStateOf(0) }
    // The marking screen plays the match.
    var watching by remember { mutableStateOf(false) }
    val awake = screenNeeded(filming = route == Routes.NEW_RECORD && filming > 0, state.upload, state.recordingCopy, marking = route == Routes.MARK && watching)
    DisposableEffect(view, awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
    // The screen the app opens on, fixed for this launch.
    val start = remember { routeOf(state.entry) }
    // A login, a registration, the answer about the old data, a logout, a deletion or a session the server
    // ended moves the app to another part. The back stack starts afresh there, so back never leads from the
    // login into an account's screens, or from Home back to a form.
    LaunchedEffect(state.entry) {
        val current = nav.currentDestination?.route ?: return@LaunchedEffect
        if (!fits(current, state.entry)) {
            nav.navigate(routeOf(state.entry)) {
                popUpTo(nav.graph.id) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    /** One step forward. A second tap during the transition must not open the same screen twice. */
    fun go(route: String) = nav.navigate(route) { launchSingleTop = true }
    // A match whose list a person is still making opens on its status: the way on stands there, and its report counts a part of it.
    fun open(match: MatchRecord) = go(
        if (match.marksOpen && match.analysis?.byHand == true) Routes.status(match.localId) else if (match.status == MatchStatus.NEEDS_REVIEW || match.status == MatchStatus.REPORT_READY) Routes.report(match.localId) else Routes.status(match.localId)
    )
    fun goTab(tab: String) = nav.navigate(tab) {
        popUpTo(Routes.HOME) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    fun match(id: String?) = state.matches.firstOrNull { it.localId == id }

    /**
     * Closes the screen at [route] because what it shows no longer exists. Only the screen on top
     * may do that: a screen stays composed while it slides out, and one that popped then would
     * close the screen that just replaced it.
     */
    fun leave(route: String, toHome: Boolean = false) {
        if (nav.currentDestination?.route != route) return
        if (toHome) nav.popBackStack(Routes.HOME, inclusive = false) else nav.popBackStack()
    }
    fun roster(teamId: String?) = state.teams.firstOrNull { it.id == teamId }?.players.orEmpty()

    /** Runs [then] once with the team's id when the server took the action that the team screen [screen] (its back stack entry) sent. */
    @Composable
    fun WhenTeamDone(screen: String, then: (teamId: String) -> Unit) =
        OnMark(state.serverTeams.done?.takeIf { it.screen == screen }, viewModel::clearTeamDone) { then(it.teamId) }

    // The recording the system's save dialog was opened for. The system may end the app while the dialog is on the screen.
    var toCopy by rememberSaveable { mutableStateOf<String?>(null) }
    val saveDialog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { place ->
        val path = toCopy
        toCopy = null
        // A dismissed dialog returns null and copies nothing.
        if (place != null && path != null) viewModel.saveCopy(path, place)
    }

    /** Kopyasını Kaydet: the person names the place and the file, so the app needs no storage permission. False when the phone has no such dialog. */
    fun saveCopy(path: String): Boolean = try {
        toCopy = path
        saveDialog.launch(File(path).name)
        true
    } catch (_: ActivityNotFoundException) {
        toCopy = null
        false
    }

    /** The check screen on top of the source screen. If the user has left the source screen by now, nothing opens on its own. */
    fun openCheck() { if (nav.currentDestination?.route == Routes.NEW_VIDEO) go(Routes.NEW_CHECK) }

    val itemColors = NavigationSuiteDefaults.itemColors(
        navigationBarItemColors = NavigationBarItemDefaults.colors(
            indicatorColor = scheme.primaryContainer, selectedIconColor = scheme.primary, selectedTextColor = scheme.primary,
            unselectedIconColor = scheme.onSurfaceVariant, unselectedTextColor = scheme.onSurfaceVariant,
        ),
        navigationRailItemColors = NavigationRailItemDefaults.colors(
            indicatorColor = scheme.primaryContainer, selectedIconColor = scheme.primary, selectedTextColor = scheme.primary,
            unselectedIconColor = scheme.onSurfaceVariant, unselectedTextColor = scheme.onSurfaceVariant,
        ),
    )

    /**
     * The analysis state for a screen of the rally list. The shared state may still hold another
     * match, and a list that was read before the last winner decision is not the list the server
     * holds any more: the screen then waits for the new one instead of showing the old one.
     * [entry] is the screen itself.
     */
    @Composable
    fun rallyState(entry: NavBackStackEntry, match: MatchRecord): AnalysisUi {
        val own = if (analysis.matchId == match.localId) analysis else AnalysisUi(matchId = match.localId)
        LaunchedEffect(match.localId) {
            // A problem belongs to the screen it happened on. That screen keeps it when Android rebuilds the activity.
            if (analysis.problemOn != entry.id) viewModel.clearCorrectionProblem()
            if (analysis.matchId != match.localId || analysis.job == null) viewModel.watchAnalysis(match.localId, startIfMissing = false)
        }
        // Without a job there is no list to wait for. The screens read the reason from the job itself (jobProblem).
        // While a correction or a rule is on its way, the screen that sent it keeps the list it was made on: a
        // winner answer that lands meanwhile moves the job on, and the list read after the answer replaces it.
        // A mark on its way is a correction too, so the list does not go away with each of them.
        return own.copy(rallies = own.currentRallies ?: own.rallies.takeIf { own.correcting })
    }

    /**
     * Shows a player of the match's video with the address it reads from (playbackSource). [key] names what plays: another
     * question can go on with another address. Nothing shows until the phone has looked for its own copy, which for a recording
     * of the app takes no longer than one frame.
     */
    @Composable
    fun <T> playback(match: MatchRecord, videoId: String, key: String, playing: Boolean = true, player: @Composable PlayerCall.(PlaybackSource) -> T): T? {
        val url = remember(videoId, state.settings.serverTarget) { viewModel.api().videoContentUrl(videoId) }
        val now = remember(match.localId, key) { Playing() }
        if (match.localId !in state.phoneCopies) return null
        // The session goes with every request of the player to the server, in a header.
        val chosen = playbackSource(state.phoneCopies[match.localId], url, viewModel.playbackHeaders())
        val source = keepPlaying(now.source.takeUnless { now.failed }, chosen)
        SideEffect { now.source = source }
        val call = remember(now, source.onPhone) {
            PlayerCall(key, playing) { if (source.onPhone) viewModel.phoneCopyFailed(match.localId) else now.failed = true }
        }
        return call.player(source)
    }

    @Composable
    fun ReviewRoute(entry: NavBackStackEntry, match: MatchRecord?, route: String, atRally: String? = null, atScoreStop: Boolean = false) {
        val videoId = match?.check?.videoId
        if (match == null || videoId == null) {
            LaunchedEffect(Unit) { leave(route) }
            return
        }
        LaunchedEffect(match.localId) { viewModel.findPhoneCopy(match.localId) }
        // The shared state may still hold another match. This screen only ever shows its own.
        val shown = if (analysis.matchId == match.localId) analysis else AnalysisUi(matchId = match.localId)
        LaunchedEffect(match.localId) {
            // A problem belongs to the screen it happened on (see rallyState). The answers given here may take away the
            // reason the list below was refused for, so the list does not repeat it on the way back.
            viewModel.clearCorrectionProblem()
            if (analysis.matchId != match.localId || analysis.job == null) viewModel.watchAnalysis(match.localId, startIfMissing = false)
        }
        // Opening the screen goes to the card it was opened for. Coming back to it, from the range
        // editor or the rally list, stays on the card it shows, which a correction may have chosen.
        // After the system ended the app, the screen comes back as opened and without its cards: the
        // user may have answered the rally it was opened for long ago, so it goes to the first open card.
        // The screen counts as opened once a read of its own has brought its cards, or once the user went on without
        // it. The cards of an earlier visit are no such read: they may still be in memory while the first one fails.
        var opened by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(shown.job?.id) {
            if (shown.job != null) {
                // The user can go on in the range editor, while this screen is not there to write it down. Then only the state knows it.
                if (opened || shown.reviewOpenedOn == entry.id) viewModel.loadReview(keepCursor = true, screen = entry.id)
                else viewModel.loadReview(atRally = atRally, atScoreStop = atScoreStop, screen = entry.id)
            }
        }
        LaunchedEffect(shown.reviewOpenedOn) { if (shown.reviewOpenedOn == entry.id) opened = true }
        // The scorer belongs to the side that won the rally, as answered on that rally's winner card.
        val winner = shown.card?.let { shown.deck?.winnerOf(it) }
        ReviewScreen(
            match, shown, state.detailQuestions,
            scorerRoster = roster(if (winner == ReviewCard.AWAY) match.awayTeamId else match.homeTeamId),
            onAnswer = viewModel::answerReview, onMove = viewModel::moveReview, onDetail = viewModel::setDetailQuestions,
            onOpenReport = {
                // The report may already be below: going back to it shows the one report there is, and it reloads.
                if (!nav.popBackStack(Routes.report(match.localId), inclusive = false)) {
                    nav.navigate(Routes.report(match.localId)) { popUpTo(route) { inclusive = true }; launchSingleTop = true }
                }
            },
            onBack = { nav.popBackStack() },
            clip = { card -> playback(match, videoId, card.id) { from -> clipPlayer(from.url, card.clipStartMs, card.clipEndMs, from.headers) } },
            onRetry = { viewModel.retryReview(match.localId) },
            onFixRally = { card -> go(Routes.rally(match.localId, card.rallyId)) },
            // The list may already be below, when this review was opened from it. Going back to it keeps the
            // way back short: review and list would otherwise pile up, two screens for every round.
            onOpenRallies = { if (!nav.popBackStack(Routes.rallies(match.localId), inclusive = false)) go(Routes.rallies(match.localId)) },
        )
    }

    /** The range editor on whatever [resolve] finds on the current rally list. One applied correction closes it. */
    @Composable
    fun EditorRoute(entry: NavBackStackEntry, match: MatchRecord?, route: String, title: Int, resolve: (RallyList) -> EditTarget?) {
        val videoId = match?.check?.videoId
        if (match == null || videoId == null) {
            LaunchedEffect(Unit) { leave(route) }
            return
        }
        // Closes this editor, once. An applied correction closes it, and so does a list that no longer holds what
        // it was opened on. After an added rally both happen, and the second one must not close the screen below.
        val done: () -> Unit = { if (nav.currentBackStackEntry?.id == entry.id) nav.popBackStack() }
        LaunchedEffect(match.localId) { viewModel.findPhoneCopy(match.localId) }
        val shown = rallyState(entry, match)
        OnMark(shown.correctedOn?.takeIf { it == entry.id }, viewModel::clearCorrected) { done() }
        // Opened from the review, the list in memory is older than the answers the user just gave. It can also
        // turn old while this screen is open, when the answer to a winner decision arrives late.
        val missing = shown.rallies == null
        LaunchedEffect(shown.job?.id, missing) { if (shown.job != null && missing) viewModel.loadRallies(match.localId) }
        val list = shown.rallies
        val target = list?.let(resolve)
        when {
            list == null -> RallyEditorWaiting(stringResource(title), shown, onRetry = { viewModel.retryRallies(match.localId) }, onBack = { nav.popBackStack() })
            // The rally or the pause is no longer on the list, so there is nothing left to edit here.
            target == null -> LaunchedEffect(Unit) { done() }
            else -> {
                val rally = (target as? EditTarget.OfRally)?.rally
                val startMs = remember { rally?.startMs ?: target.windowStartMs }
                // Opened from a review card, the question is the screen below. Opened from the list, it takes the editor's place.
                val below = remember { nav.previousBackStackEntry?.destination?.route }
                val fromReview = below in Routes.REVIEWS
                // The editor stays with the source it opened with, so that the picture the person measures on does not start afresh.
                val video = playback(match, videoId, route) { from -> editorVideo(from.url, startMs, from.headers) }
                if (video != null) RallyEditorScreen(
                    target, shown, video,
                    onMove = { start, end -> if (rally != null) viewModel.moveRally(rally.id, start, end, entry.id) },
                    onSplit = { at -> if (rally != null) viewModel.splitRally(rally.id, at, entry.id) },
                    onMerge = { if (rally != null) viewModel.mergeWithPrevious(rally.id, entry.id) },
                    onAdd = { start, end -> viewModel.addRally(start, end, entry.id) },
                    onBack = { nav.popBackStack() },
                    onChooseWinner = if (rally == null || fromReview) null else ({
                        nav.navigate(Routes.reviewAt(match.localId, rally.id)) { popUpTo(route) { inclusive = true }; launchSingleTop = true }
                    }),
                    onProblemSeen = viewModel::clearCorrectionProblem,
                    // The list may be right below. The marking screen takes the editor's place, so that back leads there.
                    onMark = if (rally != null || shown.job?.offersMarking != true) null else ({
                        nav.navigate(Routes.mark(match.localId, target.windowStartMs)) { popUpTo(route) { inclusive = true }; launchSingleTop = true }
                    }),
                )
            }
        }
    }

    /**
     * Lets the marks of [match] go to the server while a screen is open that does not work on the version of the list it shows
     * (AppViewModel.marksMayGo). [marking] is the marking screen itself, on which the mark made last waits for the person.
     */
    @Composable
    fun SendMarks(match: MatchRecord, marking: Boolean = false) {
        DisposableEffect(match.localId) {
            viewModel.marksMayGo(match.localId, marking)
            onDispose { viewModel.marksRest(match.localId, marking) }
        }
        val waiting = match.marking?.waiting ?: 0
        LaunchedEffect(match.localId, waiting) { if (waiting > 0) viewModel.sendMarks(match.localId) }
        // What held the marks back can have ended while the person was elsewhere, and the screen they come back to opens no second time.
        LifecycleResumeEffect(match.localId) {
            viewModel.sendMarks(match.localId)
            onPauseOrDispose {}
        }
    }

    /** The screen on which a person marks the match while watching it, at [atMs] or where they stopped. */
    @Composable
    fun MarkRoute(entry: NavBackStackEntry, match: MatchRecord?, atMs: Long?) {
        val videoId = match?.check?.videoId
        if (match == null || videoId == null) {
            LaunchedEffect(Unit) { leave(Routes.MARK) }
            return
        }
        // The place of the address counts once. A screen that comes back stands where the person stopped.
        var opened by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(match.localId) {
            if (!opened || match.marking == null) viewModel.openMarking(match.localId, atMs.takeUnless { opened })
            opened = true
        }
        val activity = LocalActivity.current
        // Whoever leaves this screen takes nothing back any more, so the mark made last goes to the server too.
        fun release() = viewModel.mark(match.localId) { it.released() }
        DisposableEffect(match.localId) {
            // Android rebuilds the activity for another text size: nobody has left, and the last mark can still be taken back.
            onDispose { if (activity?.isChangingConfigurations != true) release() }
        }
        SendMarks(match, marking = true)
        val shown = rallyState(entry, match)
        LaunchedEffect(shown.job?.id) { if (shown.job != null) viewModel.loadRallies(match.localId) }
        val marking = match.marking?.takeIf { opened } ?: return
        // Without any list the screen does not know which rallies are there already. Once it has read one it needs no connection for that.
        if (marking.jobId == null) {
            RallyEditorWaiting(stringResource(R.string.mark_title), shown, onRetry = { viewModel.retryRallies(match.localId) }, onBack = { nav.popBackStack() })
            return
        }
        // The phone reads a gallery video to its end before it calls it the server's. The player keeps the source it opened with,
        // so it waits for that: a whole match from the server costs more than the wait.
        var looked by remember { mutableStateOf(false) }
        LaunchedEffect(match.localId) {
            viewModel.findPhoneCopy(match.localId)
            looked = true
        }
        var plays by remember { mutableStateOf(false) }
        val checking = !plays && state.checkingCopy == match.localId
        val startMs = remember { marking.atMs }
        var fromServer by remember { mutableStateOf(false) }
        val video = if (!looked || checking) null else playback(match, videoId, Routes.MARK, playing = false) { from ->
            SideEffect {
                plays = true
                fromServer = !from.onPhone
            }
            editorVideo(from.url, startMs, from.headers)
        }
        val playing = video?.control?.playing == true
        DisposableEffect(playing) {
            watching = playing
            onDispose { watching = false }
        }
        MarkRalliesScreen(
            match, marking, analysis.takeIf { it.matchId == match.localId } ?: shown, video, onMark = { tap -> viewModel.mark(match.localId, tap) },
            onOpenList = {
                release()
                // The list may be right below. A second one on top of it would make the way back longer with every visit.
                if (nav.previousBackStackEntry?.destination?.route == Routes.RALLIES) nav.popBackStack()
                else nav.navigate(Routes.rallies(match.localId)) { popUpTo(Routes.MARK) { inclusive = true }; launchSingleTop = true }
            },
            onBack = { release(); nav.popBackStack() }, checkingCopy = checking, fromServer = fromServer, saveFailed = state.saveFailed,
        )
    }

    /**
     * Screen 13 on the rule of a match that is on the server. The screen shows the rule the server
     * named with the rally list, sends the new one, and closes once the server applied it.
     */
    @Composable
    fun RulesRoute(entry: NavBackStackEntry, match: MatchRecord?) {
        if (match?.check?.videoId == null) {
            LaunchedEffect(Unit) { leave(Routes.RULES) }
            return
        }
        // Closes this screen, once, and never the screen below it.
        val done: () -> Unit = { if (nav.currentBackStackEntry?.id == entry.id) nav.popBackStack() }
        val shown = rallyState(entry, match)
        OnMark(shown.correctedOn?.takeIf { it == entry.id }, viewModel::clearCorrected) { done() }
        val missing = shown.rallies == null
        LaunchedEffect(shown.job?.id, missing) { if (shown.job != null && missing) viewModel.loadRallies(match.localId) }
        // The user's choice, not saved yet. A winner answer that lands now moves the list on, and screen 13
        // gives way to the waiting screen until the list is read again. The choice lives here, so it comes back.
        var chosen by rememberSaveable { mutableStateOf<IntArray?>(null) }
        val list = shown.rallies
        if (list == null) {
            RallyEditorWaiting(stringResource(R.string.rule_title), shown, onRetry = { viewModel.retryRallies(match.localId) }, onBack = { nav.popBackStack() })
        } else {
            MatchRulesScreen(
                list.rules, onSave = { rules -> viewModel.changeMatchRules(rules, entry.id) },
                // A problem belongs to this screen. Cleared on the way out, it does not flash on the list below.
                onBack = { viewModel.clearCorrectionProblem(); nav.popBackStack() },
                onList = true, listConfirmed = list.confirmed, sending = shown.ownCorrection, canSave = !shown.correcting, problem = shown.correctionProblem,
                onSelectionChanged = { rules ->
                    chosen = intArrayOf(rules.setsToWin, rules.setTarget, rules.decidingSetTarget)
                    viewModel.clearCorrectionProblem()
                },
                initial = chosen?.let { MatchRules(it[0], it[1], it[2]) } ?: list.rules,
            )
        }
    }

    // A video on its way into the draft. These two watch over every screen: a mark that waited for its own screen would open
    // the check screen when the user comes back to the source screen later. The recorder closes first: the source screen
    // under it says when nothing was recorded, and the check screen opens on top of the source screen only.
    OnMark(state.captureEnded.takeIf { it }, viewModel::clearCaptureEnded) {
        if (nav.currentDestination?.route == Routes.NEW_RECORD) nav.popBackStack(Routes.NEW_VIDEO, inclusive = false)
    }
    // Reading a video takes a moment.
    OnMark(state.videoRead.takeIf { it }, viewModel::clearVideoRead) { openCheck() }

    NavigationSuiteScaffold(
        // Task screens have no bottom bar: one step, one action, and back pops one step.
        layoutType = if (tabs.any { it.route == route }) NavigationSuiteScaffoldDefaults.calculateFromAdaptiveInfo(currentWindowAdaptiveInfo()) else NavigationSuiteType.None,
        containerColor = scheme.background,
        navigationSuiteColors = NavigationSuiteDefaults.colors(navigationBarContainerColor = scheme.surface, navigationRailContainerColor = scheme.surface),
        navigationSuiteItems = {
            tabs.forEach { tab ->
                val selected = route == tab.route
                // The Teams tab carries the captain's new members, read on Home before the tab is ever opened.
                val badge = if (tab.route == Routes.TEAMS) state.serverTeams.badge else 0
                item(
                    selected = selected, onClick = { goTab(tab.route) },
                    icon = {
                        BadgedBox(badge = { NewJoinsBadge(badge) }) {
                            Icon(painterResource(if (selected) tab.selectedIcon else tab.icon), contentDescription = null)
                        }
                    },
                    label = { Text(stringResource(tab.label), style = MaterialTheme.typography.labelSmall) },
                    colors = itemColors,
                )
            }
        },
    ) {
        // A resume while signed in reads the teams again, because they change while the app is away, and the matches the
        // server works on. Signed out it sends nothing.
        LifecycleResumeEffect(Unit) {
            viewModel.loadTeams()
            viewModel.refreshMatches()
            onPauseOrDispose {}
        }
        NavHost(nav, startDestination = start) {
            // The entry moves on once the welcome was seen, and the navigation follows it.
            composable(Routes.WELCOME) { WelcomeScreen(onStart = viewModel::markWelcomeSeen) }
            composable(Routes.START) {
                // The text follows the server's sign-up mode, which the screen reads when it opens (slice B4).
                LaunchedEffect(Unit) { viewModel.readSignupMode() }
                StartScreen(
                    onCreateAccount = { viewModel.clearAccountProblem(); go(Routes.REGISTER) },
                    onLogin = { viewModel.clearAccountProblem(); go(Routes.LOGIN) },
                    // A release build has no server address until the hosting slice: no form of this screen can work there.
                    serverConfigured = state.serverConfigured,
                    signup = state.account.signup,
                )
            }
            composable(Routes.LOGIN) {
                // A screen the user left stops the repeats of a busy server, and its outcome stays behind.
                StopAccountCallOnLeave(viewModel)
                LoginScreen(
                    state.account, onLogin = viewModel::login,
                    onCreateAccount = {
                        viewModel.clearAccountProblem()
                        // The register screen may be below, when the login was opened from it.
                        if (!nav.popBackStack(Routes.REGISTER, inclusive = false)) go(Routes.REGISTER)
                    },
                    onBack = if (nav.previousBackStackEntry != null) ({ viewModel.clearAccountProblem(); nav.popBackStack() }) else null,
                    serverConfigured = state.serverConfigured,
                    server = { ServerSection(state, viewModel::setServerTarget, viewModel::testServer) },
                    onDeletePhoneData = viewModel::deleteUnconfirmedAccountData,
                )
            }
            composable(Routes.REGISTER) {
                StopAccountCallOnLeave(viewModel)
                // The form's code field follows the server's sign-up mode, read when the screen opens (slice B4).
                // Its server choice switches the server, and the view model reads the mode of the new one.
                LaunchedEffect(Unit) { viewModel.readSignupMode() }
                RegisterScreen(
                    state.account, onRegister = { name, username, password, code -> viewModel.register(name, username, password, code) },
                    onHaveAccount = {
                        viewModel.clearAccountProblem()
                        if (!nav.popBackStack(Routes.LOGIN, inclusive = false)) nav.navigate(Routes.LOGIN) { popUpTo(Routes.REGISTER) { inclusive = true } }
                    },
                    onBack = { viewModel.clearAccountProblem(); nav.popBackStack() },
                    serverConfigured = state.serverConfigured,
                    server = { ServerSection(state, viewModel::setServerTarget, viewModel::testServer) },
                    signup = state.account.signup,
                )
            }
            composable(Routes.LEGACY) {
                val question = state.account.legacy
                if (question != null) LegacyScreen(question, state.saveFailed, state.account.legacyMoving, viewModel::answerLegacy)
            }
            composable(Routes.HOME) {
                // Every login and every start with a session ends here, so the badge is there before the Teams tab opens.
                LaunchedEffect(Unit) {
                    viewModel.loadTeams()
                    viewModel.refreshMatches()
                }
                HomeScreen(
                    state, onNewMatch = { go(Routes.NEW_MATCH) }, onOpenMatch = ::open,
                    onOpenMatches = { goTab(Routes.MATCHES) }, onOpenTeams = { goTab(Routes.TEAMS) }, onOpenGuide = { go(Routes.GUIDE) },
                    onDiscardDraft = viewModel::discardDraft,
                )
            }
            composable(Routes.MATCHES) {
                LaunchedEffect(Unit) { viewModel.refreshMatches() }
                MatchesScreen(state, onNewMatch = { go(Routes.NEW_MATCH) }, onOpenMatch = ::open, onRetry = viewModel::refreshMatches)
            }
            composable(Routes.TEAMS) {
                LaunchedEffect(Unit) { viewModel.loadTeams() }
                TeamsScreen(
                    state.serverTeams, onCreate = { viewModel.clearTeamProblem(); go(Routes.NEW_TEAM) }, onOpen = { go(Routes.team(it)) },
                    onRetry = viewModel::loadTeams,
                )
            }
            composable(Routes.NEW_TEAM) { entry ->
                // The photo picker needs no permission; a dismissed picker returns null and changes nothing.
                val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::pickDraftLogo) }
                val draftLogo = state.serverTeams.draftLogo?.image
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); viewModel.clearDraftLogo(); nav.popBackStack() }
                // Takım Kur ends on the team screen, unless the user left the form meanwhile.
                WhenTeamDone(entry.id) { id ->
                    if (nav.currentDestination?.route == Routes.NEW_TEAM) nav.navigate(Routes.team(id)) { popUpTo(Routes.NEW_TEAM) { inclusive = true } }
                }
                TeamCreateScreen(
                    state.serverTeams.busy, state.serverTeams.problem,
                    onCreate = { draft -> viewModel.createTeam(draft) { id -> viewModel.finishTeamScreen(entry.id, id) } },
                    onEdit = viewModel::clearTeamProblem, onBack = back, preparingLogo = state.serverTeams.preparingLogo,
                    logo = remember(draftLogo) { draftLogo?.asImageBitmap() },
                    onPickLogo = { viewModel.clearTeamProblem(); logoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    onRemoveLogo = viewModel::clearDraftLogo,
                )
            }
            composable(Routes.TEAM) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                // The screen's own read of the team, bound to its back stack entry: a rotation and a return from As ve Yedek
                // Yerleri keep it, another visit reads afresh. A read of the list and an earlier screen's answer leave it alone.
                val screen = entry.id
                val team = state.serverTeams.teamOf(id)
                val read = state.serverTeams.opened?.takeIf { it.screen == screen && it.id == id }
                LaunchedEffect(id) { viewModel.openTeam(id, screen) }
                val logo = state.serverTeams.logos[id]?.image
                // Leaving and deleting end on the Teams tab, unless the user left the screen meanwhile.
                WhenTeamDone(screen) { leave(Routes.TEAM) }
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); nav.popBackStack() }
                TeamScreen(
                    team, loading = team == null && read?.problem == null, problem = read?.problem,
                    onSeats = { viewModel.clearTeamProblem(); go(Routes.teamSeats(id)) }, onRetry = { viewModel.openTeam(id, screen) },
                    onBack = back,
                    // The new members of the screen's first answer, which the app marks seen; the mark keeps the line.
                    recentJoins = read?.recentJoins,
                    myUserId = state.account.user?.id, logo = remember(logo) { logo?.asImageBitmap() }, busy = state.serverTeams.busy,
                    actionProblem = state.serverTeams.problem,
                    actions = TeamActions(
                        onSettings = { viewModel.clearTeamProblem(); go(Routes.teamSettings(id)) },
                        onBlocked = { viewModel.clearTeamProblem(); go(Routes.teamBlocked(id)) },
                        onJersey = { viewModel.clearTeamProblem(); go(Routes.teamJersey(id)) },
                        onRemove = { userId, done -> viewModel.removeMember(id, userId, done) },
                        onTransfer = { userId, done -> viewModel.transferCaptain(id, userId, done) },
                        onLeave = { viewModel.leaveTeam(id) { viewModel.finishTeamScreen(screen, id) } },
                        onDelete = { viewModel.deleteServerTeam(id) { viewModel.finishTeamScreen(screen, id) } },
                        onDismiss = viewModel::clearTeamProblem,
                    ),
                )
            }
            composable(Routes.TEAM_SETTINGS) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val team = state.serverTeams.teamOf(id)
                val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let { viewModel.setLogo(id, it) } }
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); viewModel.clearDraftLogo(); nav.popBackStack() }
                WhenTeamDone(entry.id) { leave(Routes.TEAM_SETTINGS) }
                if (team == null || !team.captain) {
                    // The form goes without the user: a picture the app still prepares for it goes too, as with the way back.
                    LaunchedEffect(Unit) { viewModel.clearDraftLogo(); leave(Routes.TEAM_SETTINGS) }
                } else {
                    val logo = state.serverTeams.logos[id]?.image
                    TeamSettingsScreen(
                        team, logo = remember(logo) { logo?.asImageBitmap() }, busy = state.serverTeams.busy, problem = state.serverTeams.problem,
                        onSave = { name, schedule -> viewModel.saveTeamSettings(id, name, schedule) { viewModel.finishTeamScreen(entry.id, id) } },
                        onPickLogo = { viewModel.clearTeamProblem(); logoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onRemoveLogo = { viewModel.removeLogo(id) },
                        onEdit = viewModel::clearTeamProblem, onBack = back, preparingLogo = state.serverTeams.preparingLogo,
                    )
                }
            }
            composable(Routes.TEAM_JERSEY) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val team = state.serverTeams.teamOf(id)
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); nav.popBackStack() }
                WhenTeamDone(entry.id) { leave(Routes.TEAM_JERSEY) }
                if (team == null) {
                    LaunchedEffect(Unit) { leave(Routes.TEAM_JERSEY) }
                } else {
                    TeamJerseyScreen(
                        team.myJersey, busy = state.serverTeams.busy, problem = state.serverTeams.problem,
                        onSave = { viewModel.setJersey(id, it) { viewModel.finishTeamScreen(entry.id, id) } },
                        onEdit = viewModel::clearTeamProblem, onBack = back,
                    )
                }
            }
            composable(Routes.TEAM_BLOCKED) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                LaunchedEffect(id) { viewModel.loadBlocked(id) }
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); nav.popBackStack() }
                TeamBlockedScreen(
                    state.serverTeams.blocked?.takeIf { it.teamId == id }, busy = state.serverTeams.busy, problem = state.serverTeams.problem,
                    onUnblock = { viewModel.unblock(id, it) }, onRetry = { viewModel.loadBlocked(id) },
                    onBack = back,
                )
            }
            composable(Routes.TEAM_SEATS) { entry ->
                val id = entry.arguments?.getString("id").orEmpty()
                val team = state.serverTeams.teamOf(id)
                val back = teamBack(state.serverTeams.busy) { viewModel.clearTeamProblem(); nav.popBackStack() }
                WhenTeamDone(entry.id) { leave(Routes.TEAM_SEATS) }
                if (team == null || !team.captain) {
                    LaunchedEffect(Unit) { leave(Routes.TEAM_SEATS) }
                } else {
                    TeamSeatsScreen(
                        team, state.serverTeams.busy, state.serverTeams.problem,
                        onSave = { count, moves -> viewModel.saveSeats(id, count, moves) { viewModel.finishTeamScreen(entry.id, id) } },
                        onEdit = viewModel::clearTeamProblem, onBack = back,
                    )
                }
            }
            composable(Routes.PROFILE) {
                val context = LocalContext.current
                // The profile shows the account as the server holds it now: a name changed on another phone, or a
                // session that ended there. A busy server's repeats stop when the tab is left.
                LaunchedEffect(Unit) {
                    viewModel.refreshAccount()
                    viewModel.readRecordingLengths()
                }
                StopAccountCallOnLeave(viewModel)
                ProfileScreen(
                    state, BuildConfig.VERSION_NAME, viewModel::setServerTarget, viewModel::testServer,
                    viewModel::deleteRecording,
                    onSendFeedback = {
                        try {
                            context.startActivity(feedbackIntent(BuildConfig.VERSION_NAME, "${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.SDK_INT))
                            true
                        } catch (_: ActivityNotFoundException) {
                            false
                        }
                    },
                    account = ProfileAccountActions(
                        onChangeDisplayName = viewModel::changeDisplayName,
                        onOpenPasswordChange = { viewModel.clearAccountProblem(); go(Routes.PASSWORD) },
                        onLogout = viewModel::logout,
                        onOpenDeletion = { viewModel.clearAccountProblem(); go(Routes.DELETE_ACCOUNT) },
                        onClearProblem = viewModel::clearAccountProblem,
                    ),
                    recordings = RecordingActions(
                        // The setup opens at its start: the match still needs its teams. The video screen then offers the recording.
                        onUse = { path -> viewModel.useRecording(path); go(Routes.NEW_MATCH) },
                        onSaveCopy = ::saveCopy, onStopCopy = viewModel::stopCopy,
                    ),
                )
            }
            composable(Routes.PASSWORD) {
                StopAccountCallOnLeave(viewModel)
                val activity = LocalActivity.current
                // A confirmed change closes the screen, and the profile says what the server did.
                LaunchedEffect(state.account.confirmed) { if (state.account.confirmed == AccountChange.PASSWORD) leave(Routes.PASSWORD) }
                PasswordChangeScreen(
                    state.account, viewModel::changePassword, onBack = { viewModel.clearAccountProblem(); nav.popBackStack() },
                    onNewPasswordNotHandedOver = viewModel::newPasswordNotHandedOver,
                    // A screen Android rebuilds comes back and speaks for itself at the confirmation. A screen the user
                    // left does not, so the view model names the change when it is confirmed.
                    onGoneWithoutHandingOver = { reason -> if (activity?.isChangingConfigurations != true) viewModel.newPasswordNotHandedOver(reason) },
                )
            }
            composable(Routes.DELETE_ACCOUNT) {
                // After the deletion the app opens the login, which says what the server deleted.
                StopAccountCallOnLeave(viewModel)
                DeleteAccountScreen(
                    state.account, holdsUploadedMatches = state.matches.any { it.session.serverMatchId != null },
                    onDelete = viewModel::deleteAccount, onBack = { viewModel.clearAccountProblem(); nav.popBackStack() },
                )
            }
            composable(Routes.ROSTER) { entry ->
                val team = state.teams.firstOrNull { it.id == entry.arguments?.getString("id") }
                if (team == null) {
                    LaunchedEffect(Unit) { leave(Routes.ROSTER) }
                } else {
                    TeamRosterScreen(
                        team, onAddPlayer = { name, jersey -> viewModel.addPlayer(team.id, name, jersey) },
                        onRemovePlayer = { viewModel.removePlayer(team.id, it.id) },
                        onDeleteTeam = { viewModel.deleteTeam(team.id) }, onBack = { nav.popBackStack() },
                    )
                }
            }
            composable(Routes.GUIDE) { GuideScreen(onBack = { nav.popBackStack() }) }

            composable(Routes.NEW_MATCH) {
                MatchCreateScreen(
                    state.draft, LocalDate.now().toString(), viewModel::editDraft, onContinue = { go(Routes.NEW_TEAMS) }, onBack = { nav.popBackStack() },
                    onOpenRules = { go(Routes.NEW_RULES) },
                )
            }
            composable(Routes.NEW_RULES) {
                // The match is not on the server yet: the rule travels with the request that creates it.
                MatchRulesScreen(state.draft.rules, onSave = { rules -> viewModel.editDraft { it.copy(rules = rules) }; nav.popBackStack() }, onBack = { nav.popBackStack() })
            }
            composable(Routes.NEW_TEAMS) {
                MatchTeamsScreen(
                    state.draft, state.teams, onChoose = { home, team -> viewModel.chooseTeam(home, team) }, onAddTeam = viewModel::addTeam,
                    onOpenRoster = { go(Routes.roster(it.id)) }, onContinue = { go(Routes.NEW_VIDEO) }, onBack = { nav.popBackStack() },
                )
            }
            composable(Routes.NEW_VIDEO) { VideoRoute(state, viewModel, nav, onCheck = ::openCheck) }
            composable(Routes.NEW_RECORD) {
                RecordRoute(
                    prepareFile = viewModel::prepareCapture,
                    onRecorded = viewModel::onCaptureFinished,
                    onUseGallery = { nav.popBackStack() }, onBack = { nav.popBackStack() },
                    onFilming = { on -> if (on) filming++ else filming-- },
                )
            }
            composable(Routes.NEW_CHECK) {
                val video = state.draft.video
                if (video == null) {
                    // Nothing to check without a video. Starting the upload also empties the draft
                    // while it moves on to the status screen, which is the case leave() guards.
                    LaunchedEffect(Unit) { leave(Routes.NEW_CHECK, toHome = true) }
                } else {
                    // A new video never inherits the previous video's rights statement.
                    var rights by rememberSaveable(video.location) { mutableStateOf(false) }
                    VideoCheckScreen(
                        video, rights, state.serverConfigured, onRights = { rights = it },
                        onStart = { viewModel.startUpload()?.let { id -> nav.navigate(Routes.status(id)) { popUpTo(Routes.HOME) } } },
                        onChangeVideo = { nav.popBackStack() }, onBack = { nav.popBackStack() },
                        rules = state.draft.rules, onOpenRules = { go(Routes.NEW_RULES) },
                        onSaveCopy = { saveCopy(video.location) }, copy = state.recordingCopy, onStopCopy = viewModel::stopCopy,
                    )
                }
            }

            composable(Routes.STATUS) { entry ->
                val match = match(entry.arguments?.getString("id"))
                if (match == null) {
                    LaunchedEffect(Unit) { leave(Routes.STATUS, toHome = true) }
                } else {
                    // Follow the job from the moment the server accepted the file, and stop when the screen closes.
                    // A match the server no longer has has no job to follow.
                    val ready = match.check?.status == com.voleybolveveleybol.volleystat.model.VideoCheck.READY && !match.gone
                    DisposableEffect(match.localId, ready) {
                        if (ready) viewModel.watchAnalysis(match.localId)
                        onDispose { viewModel.stopWatchingAnalysis() }
                    }
                    SendMarks(match)
                    StatusScreen(
                        match, state.upload, analysis, removalFailure = state.removalProblem?.takeIf { it.matchId == match.localId }?.failure,
                        onPause = viewModel::pauseUpload, onResume = { viewModel.resumeUpload(match.localId) },
                        onRemove = { viewModel.removeMatch(match.localId) {} },
                        onRestartAnalysis = { viewModel.restartAnalysis(match.localId) },
                        onOpenReview = { go(Routes.review(match.localId)) },
                        // The report may be right below. A second one on top of it would make the way back longer with every visit.
                        onOpenReport = { if (nav.previousBackStackEntry?.destination?.route == Routes.REPORT) leave(Routes.STATUS) else go(Routes.report(match.localId)) },
                        onBack = { nav.popBackStack() },
                        // Sends nothing to the server. Once the record is gone this route leaves for Home.
                        onRemoveFromPhone = { viewModel.removeFromPhone(match.localId) },
                        onMark = { go(Routes.mark(match.localId)) },
                        listRead = state.matchList == MatchList.READ,
                    )
                }
            }
            composable(Routes.REVIEW) { entry -> ReviewRoute(entry, match(entry.arguments?.getString("id")), Routes.REVIEW) }
            composable(Routes.REVIEW_AT) { entry ->
                ReviewRoute(entry, match(entry.arguments?.getString("id")), Routes.REVIEW_AT, atRally = entry.arguments?.getString("rally"))
            }
            composable(Routes.REVIEW_STOP) { entry -> ReviewRoute(entry, match(entry.arguments?.getString("id")), Routes.REVIEW_STOP, atScoreStop = true) }
            composable(Routes.REPORT) { entry ->
                val match = match(entry.arguments?.getString("id"))
                if (match == null) {
                    LaunchedEffect(Unit) { leave(Routes.REPORT, toHome = true) }
                } else {
                    // Reload whenever the screen comes back, so decisions made in review show up.
                    LaunchedEffect(match.localId, entry) { viewModel.loadReport(match.localId) }
                    SendMarks(match)
                    ReportScreen(
                        match, if (analysis.matchId == match.localId) analysis.reportLoad else ReportLoad.LOADING, analysis.report.takeIf { analysis.matchId == match.localId },
                        onOpenReview = { go(Routes.review(match.localId)) }, onOpenPlayers = { go(Routes.players(match.localId)) },
                        onOpenStatus = { go(Routes.status(match.localId)) }, onRetry = { viewModel.loadReport(match.localId) },
                        onBack = { nav.popBackStack() }, onOpenRallies = { go(Routes.rallies(match.localId)) },
                        onOpenStop = { go(Routes.reviewStop(match.localId)) }, detail = state.detailQuestions, onDetail = viewModel::setDetailQuestions,
                        onMark = { go(Routes.mark(match.localId)) },
                    )
                }
            }
            composable(Routes.PLAYERS) { entry ->
                val match = match(entry.arguments?.getString("id"))
                if (match == null) {
                    LaunchedEffect(Unit) { leave(Routes.PLAYERS) }
                } else {
                    // After the system ended the app this screen can be the first one to open, with no report in memory.
                    val own = analysis.matchId == match.localId
                    LaunchedEffect(match.localId) { if (!own || analysis.report == null) viewModel.loadReport(match.localId) }
                    PlayersScreen(
                        match, analysis.report.takeIf { own }, roster(match.homeTeamId), roster(match.awayTeamId), onBack = { nav.popBackStack() },
                        load = if (own) analysis.reportLoad else ReportLoad.LOADING, onRetry = { viewModel.loadReport(match.localId) },
                    )
                }
            }
            composable(Routes.RALLIES) { entry ->
                val match = match(entry.arguments?.getString("id"))
                if (match?.check?.videoId == null) {
                    LaunchedEffect(Unit) { leave(Routes.RALLIES) }
                } else {
                    val shown = rallyState(entry, match)
                    // Read again whenever the screen comes back: a decision made in review changes the scores of the
                    // list. Read once more when the list in memory turns out to be old: the answer to a winner
                    // decision can arrive after this screen opened, and nothing else would fetch the list it moved on.
                    var read by remember { mutableStateOf(false) }
                    val missing = shown.rallies == null
                    LaunchedEffect(shown.job?.id, missing) {
                        if (shown.job != null && (!read || missing)) {
                            read = true
                            viewModel.loadRallies(match.localId)
                        }
                    }
                    SendMarks(match)
                    RalliesScreen(
                        match, shown,
                        onOpenRally = { go(Routes.rally(match.localId, it.id)) }, onOpenGap = { go(Routes.gap(match.localId, it)) },
                        onConfirm = { viewModel.confirmRallyList(entry.id) },
                        // A new screen on top, so that back leads to this list again.
                        onOpenReview = { go(Routes.reviewAt(match.localId, it.id)) },
                        onRetry = { viewModel.retryRallies(match.localId) }, onBack = { nav.popBackStack() },
                        onChangeRules = { go(Routes.rules(match.localId)) },
                        onMark = { go(Routes.mark(match.localId)) },
                    )
                }
            }
            composable(Routes.MARK, arguments = listOf(navArgument("at") { nullable = true })) { entry ->
                MarkRoute(entry, match(entry.arguments?.getString("id")), entry.arguments?.getString("at")?.toLongOrNull())
            }
            composable(Routes.RULES) { entry -> RulesRoute(entry, match(entry.arguments?.getString("id"))) }
            composable(Routes.RALLY) { entry ->
                val rallyId = entry.arguments?.getString("rally")
                EditorRoute(entry, match(entry.arguments?.getString("id")), Routes.RALLY, R.string.editor_title_rally) { list -> rallyId?.let { rallyTarget(list, it) } }
            }
            composable(Routes.GAP) { entry ->
                val atMs = entry.arguments?.getString("at")?.toLongOrNull()
                EditorRoute(entry, match(entry.arguments?.getString("id")), Routes.GAP, R.string.editor_title_gap) { list -> atMs?.let { gapTarget(list, it) } }
            }
        }
    }
}

/**
 * Runs [then] once for a [mark] that the view model left in its state, after [clear] took the mark out. A callback given to the
 * view model holds the navigation of the activity it came from. Android may have rebuilt that activity (for a text size or a
 * language) by the time the call ends. A mark in the state reaches the navigation that is on the screen now.
 */
@Composable
private fun <T : Any> OnMark(mark: T?, clear: () -> Unit, then: (T) -> Unit) {
    LaunchedEffect(mark) {
        if (mark != null) {
            clear()
            then(mark)
        }
    }
}

/**
 * Stops the account call of a screen the user leaves: a busy server's repeats end
 * there. A screen the system recreates for a language or a font size is not
 * left. Its call goes on, and the answer reaches the screen that comes back.
 */
@Composable
private fun StopAccountCallOnLeave(viewModel: AppViewModel) {
    val activity = LocalActivity.current
    DisposableEffect(Unit) { onDispose { if (activity?.isChangingConfigurations != true) viewModel.cancelAccountCall() } }
}

/**
 * A team screen's way back: the system back gesture or key does what the top bar's arrow does. Both clear the
 * screen's refusal, and Takım Kur's also its logo, so neither shows on the screen the user returns to or on the next form.
 * While a team call is [busy] the arrow is off, and the system back does nothing either: the
 * screen that sent the call stays and shows how it ended, as the app's other screens do while they wait, and for no longer
 * than they do (ApiClient.correctionTimeoutMs). A dialog that is open takes the system back first.
 */
@Composable
private fun teamBack(busy: Boolean, onBack: () -> Unit): () -> Unit {
    BackHandler(enabled = !busy, onBack = onBack)
    BackHandler(enabled = busy) {}
    return onBack
}

/** 05 with its system launcher. The picker hands over exactly one video and needs no storage permission. */
@Composable
private fun VideoRoute(state: AppUiState, viewModel: AppViewModel, nav: NavHostController, onCheck: () -> Unit) {
    val context = LocalContext.current
    var camera by rememberSaveable { mutableStateOf(true) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        // A dismissed picker returns null and leaves the current choice alone.
        if (uri != null) {
            // Keep read access across restarts so an interrupted upload can continue later.
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            viewModel.onVideoPicked(uri)
        }
    }
    VideoSourceScreen(
        cameraSelected = camera, reading = state.readingVideo, problem = state.sourceProblem,
        onSelect = { camera = it },
        onGo = { if (camera) nav.navigate(Routes.NEW_RECORD) { launchSingleTop = true } else picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) },
        onOpenGuide = { nav.navigate(Routes.GUIDE) { launchSingleTop = true } }, onBack = { nav.popBackStack() },
        existing = state.draft.video, onContinueExisting = onCheck,
    )
}
