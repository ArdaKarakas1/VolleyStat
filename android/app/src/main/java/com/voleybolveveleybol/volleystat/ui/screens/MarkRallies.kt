package com.voleybolveveleybol.volleystat.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.MarkTrouble
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.model.MarkState
import com.voleybolveveleybol.volleystat.model.MarkStep
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.scoreBefore
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import com.voleybolveveleybol.volleystat.ui.components.TeamBadge
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.announced
import com.voleybolveveleybol.volleystat.ui.components.showWhole
import com.voleybolveveleybol.volleystat.ui.formatBytesInText
import com.voleybolveveleybol.volleystat.ui.formatClock
import com.voleybolveveleybol.volleystat.ui.theme.Dimens
import com.voleybolveveleybol.volleystat.ui.theme.LocalVsColors

/** Below this height, for each step of the text size, the main buttons are lower, so that the video and its lines keep their room. */
private const val LOW_WINDOW_DP = 720
/** The rare buttons change their meaning with the state. A second tap that comes this fast was meant for the first one. */
private const val DOUBLE_TAP_MS = 600L
/** The rare buttons come up where a step was. They let a thumb that keeps tapping that step pass, and "Servisi Sil" drops no serve for it. */
private const val MOVED_MS = 1_500L
/** A mark on its way for less than this is not worth a line. */
private const val WAIT_SHOWN_MS = 10_000L
/** After this much of the video the line about a mark that was taken back has been read. */
private const val NEWS_MS = 5_000L
/** The place in the video goes to the disk this often while the video plays. */
private const val PLACE_MS = 10_000L
/** The line of the whole match. It is a drawing, and only a test looks for it. */
internal const val MARK_BAR_TAG = "mark-bar"

/** How the two team names stand. Both always get the same form, and no name is cut. */
private enum class NameFit { USUAL, TIGHT, STACKED }

/** Where the rare buttons stand among the rows of steps. */
private const val RARE_ROW = -1

/** What a rare tap did. The first line says it, until the next tap or [NEWS_MS] of the video. */
private enum class News { DROPPED, UNDONE }

/**
 * A person marks the rallies of a match while watching it: "Servis" when a team serves, and the name of the winner when the rally
 * ends (ADR-0124). Every tap is a moment of the video, taken from the player at the tap. The marks stay on the phone until the
 * server has them (AppViewModel.sendMarks), so nothing here waits for an answer.
 */
@Composable
fun MarkRalliesScreen(
    match: MatchRecord,
    marking: Marking,
    analysis: AnalysisUi,
    /** Null until the app knows where to play the match from. */
    video: EditorVideo?,
    /** Changes the marks and returns them, or null when the marks refuse the tap. With `{ it }` it only returns them as they are now. */
    onMark: ((Marking) -> Marking?) -> Marking?,
    onOpenList: () -> Unit,
    onBack: () -> Unit,
    /** The phone compares its copy of the video with the server's. */
    checkingCopy: Boolean = false,
    /** The player reads the match from the server. */
    fromServer: Boolean = false,
    saveFailed: Boolean = false,
) {
    val control = video?.control
    val position = (control?.positionMs ?: marking.atMs).coerceAtLeast(0)
    val ended = control?.ended == true
    val state = marking.stateAt(position, ended)
    val usable = control != null && control.ready && !control.failed
    val ask by rememberUpdatedState(onMark)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val form = rememberScrollState()

    var news by rememberSaveable { mutableStateOf<News?>(null) }
    var newsAtMs by rememberSaveable { mutableLongStateOf(0) }
    // The screen opens with a picture that stands. The person has begun once it plays or stands elsewhere, or once they have tapped.
    // Until then a tap on "Servis" would make a rally of a moment that nobody chose.
    val openedAtMs = rememberSaveable { position }
    var begun by rememberSaveable { mutableStateOf(false) }
    // They have let the match play or marked in it, so they have read where the video comes from. A step alone does not show that.
    var watched by rememberSaveable { mutableStateOf(false) }
    // The screen stopped the picture at a rally of the list. The tap that solves it lets the match go on.
    var stopped by rememberSaveable { mutableStateOf(false) }
    var rareTaps by remember { mutableIntStateOf(0) }
    var resting by remember { mutableStateOf(false) }
    var moved by remember { mutableStateOf(false) }
    // The rally that the screen opened with. A line says how to finish it or drop it, until the person has done one of the two.
    val openedWith by rememberSaveable { mutableStateOf(marking.openServeMs.takeIf { control?.playing != true }) }
    var refusedToDelete by remember { mutableStateOf<RallyMark?>(null) }

    // ----- What a tap does. It asks the marks again with the picture of this instant: the button was offered by the last look. -----

    fun here() = (control?.positionNow() ?: marking.atMs).coerceAtLeast(0)
    fun place(atMs: Long) = onMark { it.copy(atMs = atMs) }
    fun move(toMs: Long) {
        control?.seekTo(toMs)
        place(toMs)
    }
    fun goOn() {
        if (stopped) control?.play()
        stopped = false
    }
    fun tapped() {
        news = null
        begun = true
    }
    fun serve() {
        val at = here()
        onMark { it.serve(at, control?.ended == true) } ?: return
        tapped()
        watched = true
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
    }
    fun finish(winner: String?) {
        val at = here()
        onMark { it.finish(at, winner, control?.ended == true) } ?: return
        tapped()
        watched = true
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        goOn()
    }
    /** One of the two buttons under the lines. The next tap on them counts after a moment, and the form goes back to the video. */
    fun rare(act: () -> Unit) {
        if (resting || moved) return
        resting = true
        rareTaps++
        tapped()
        act()
        scope.launch { form.animateScrollTo(0) }
    }
    fun say(what: News, atMs: Long) {
        news = what
        newsAtMs = atMs
    }

    LaunchedEffect(rareTaps) {
        if (resting) {
            delay(DOUBLE_TAP_MS)
            resting = false
        }
    }

    // ----- Playback -----

    if (control != null) {
        // The marks change the speed: a rally plays in its own time, the pause between two may go faster.
        LaunchedEffect(control, marking.fast) { control.speed(marking.fast) }
        // An open rally never runs into the next one of the list, and the video ends a little before the length the server reports.
        LaunchedEffect(control) {
            snapshotFlow { Triple(control.positionMs, control.ended, control.playing) }.collect { (at, over, playing) ->
                if (playing || at != openedAtMs) begun = true
                if (!playing) return@collect
                watched = true
                // Asked where the marks live: the tap that lets a stopped match go on has changed them, and this screen shows that a frame later.
                val now = ask { it }?.stateAt(at, over) ?: return@collect
                when (now.step) {
                    MarkStep.CLASH -> {
                        control.pause()
                        stopped = true
                        now.span?.let { if (at > it.startMs) control.seekTo(it.startMs) }
                    }
                    MarkStep.ENDED, MarkStep.ENDED_OPEN -> control.pause()
                    else -> Unit
                }
            }
        }
        // Where the picture stands goes to the disk when it stops, and every now and then while it plays.
        LaunchedEffect(control, control.playing) {
            while (control.playing) {
                delay(PLACE_MS)
                place(control.positionMs)
            }
            if (begun) place(control.positionMs)
        }
        // Nothing is drawn any more when the app has left the screen, so these two do not wait for the effect above.
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { if (begun) place(control.positionMs) }
        DisposableEffect(control) { onDispose { if (begun) place(control.positionMs) } }
    }

    // Whoever has seen the end of the match is not in the middle of marking it any more.
    val over = state.step == MarkStep.ENDED || state.step == MarkStep.ENDED_OPEN
    LaunchedEffect(over) { if (over) onMark { if (it.finished) it else it.copy(finished = true) } }

    // ----- The two lines -----

    var waitedLong by remember { mutableStateOf(false) }
    LaunchedEffect(marking.next?.startMs) {
        waitedLong = false
        if (marking.next != null) {
            delay(WAIT_SHOWN_MS)
            waitedLong = true
        }
    }
    val said = news?.takeIf { position - newsAtMs in 0 until NEWS_MS && state.step in setOf(MarkStep.FIRST, MarkStep.BETWEEN, MarkStep.INSIDE, MarkStep.OPEN) }
    val serveName = stringResource(R.string.mark_serve)
    // No line asks for a tap on a button that is off. After a failure of the player every button is, but the one in the picture.
    val failed = control?.failed == true
    // The server sends no video that it no longer has, and none to an account it does not show the match to.
    val nothingComes = fromServer && (match.noAccess || analysis.marksBarred == MarkTrouble.VIDEO_GONE)
    // At a rally in the way and at the end of the video the player can not start, so the way on from there comes before the source.
    val source = fromServer && !watched && !nothingComes && !over && state.step != MarkStep.CLASH
    val size = stringResource(R.string.mark_no_copy_size, formatBytesInText(match.video.sizeBytes))
    val stillOpen = !begun && state.step == MarkStep.OPEN
    val free = state.step == MarkStep.FIRST || state.step == MarkStep.BETWEEN
    // The rallies before the picture are on the server, and no mark says which one was the last. Where nothing plays, the number of
    // the next rally is all there is to say.
    val coming = marking.numberAt(position).takeIf { (it > 1 || failed || nothingComes) && (state.step == MarkStep.FIRST || (free && !begun)) }
    val line = when {
        checkingCopy -> stringResource(R.string.mark_checking_copy)
        // The size comes first: the video costs mobile data, and on a small phone the second line may need a scroll. Only a rally
        // that is still open comes before it.
        source && marking.openServeMs == null -> size
        said == News.DROPPED -> stringResource(R.string.mark_dropped)
        said == News.UNDONE && state.number != null -> stringResource(R.string.mark_undone, state.number)
        stillOpen -> stringResource(R.string.mark_still_open, state.number ?: 0)
        coming != null -> stringResource(R.string.mark_next, coming)
        free && !begun -> stringResource(R.string.mark_first_play, serveName)
        else -> firstLine(state, marking, match)
    }
    val waits = marking.waiting > 0 && !match.noAccess
    val more = when {
        saveFailed -> stringResource(R.string.store_save_failed)
        checkingCopy -> null
        source && marking.openServeMs != null -> size
        // How the marks stand asks for no tap, and a match that does not play leaves nothing to ask for.
        failed && state.step != MarkStep.ENDED -> marksLine(marking, analysis, position, waits, waitedLong)
        source -> stringResource(R.string.mark_no_copy)
        nothingComes && (free || stillOpen) -> marksLine(marking, analysis, position, waits, waitedLong)
        // Nothing is marked any more, so the next step is the first one again.
        said == News.DROPPED && state.step == MarkStep.FIRST -> stringResource(R.string.mark_first, serveName)
        stillOpen -> stringResource(R.string.mark_still_open_help, stringResource(R.string.mark_drop_serve))
        coming != null && !begun -> stringResource(R.string.mark_first_play, serveName)
        coming != null -> serverScore(analysis, position) ?: stringResource(R.string.mark_first, serveName)
        else -> secondLine(state, marking, analysis, position, waits, waitedLong)
    }
    val low = LocalConfiguration.current.screenHeightDp < LOW_WINDOW_DP * LocalDensity.current.fontScale
    // The lines have one or two rows each. They keep the room of four, so that the buttons below stay under the thumb. A small
    // phone with large text has no height to spare, and there the person scrolls anyway.
    val linesHigh = if (low && LocalDensity.current.fontScale > 1f) 0.dp else with(LocalDensity.current) {
        (MaterialTheme.typography.titleMedium.lineHeight.toDp() + MaterialTheme.typography.bodySmall.lineHeight.toDp()) * 2 + 2.dp
    }
    val lines: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(Modifier.announced(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (checkingCopy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(line, style = MaterialTheme.typography.titleMedium)
            }
            if (more != null) Text(more, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    // ----- The parts -----

    val picture: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // While a rally is open the picture says it too, for eyes that stay on the match.
            val border = if (marking.openServeMs != null) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
            if (video != null) VideoBox(video, border = border)
            else Surface(Modifier.aspectRatio(16f / 9f), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.scrim) {}
        }
    }
    val stepLabels = listOf(stringResource(R.string.mark_back_10), stringResource(R.string.mark_forward_10))
    // How many rows the steps need. A step of two digits must not break on a narrow phone with large text.
    val stepRows: @Composable (Dp) -> Int = { room ->
        val style = MaterialTheme.typography.labelMedium
        if (showWhole(stepLabels, style, (room - 8.dp) / 5 - 8.dp)) 1 else if (showWhole(stepLabels, style, (room - 16.dp) / 3 - 8.dp)) 2 else 3
    }
    val stepRow: @Composable (Dp, Int) -> Unit = { room, row ->
        val count = stepRows(room)
        val wide = showWhole(stepLabels, MaterialTheme.typography.labelMedium, (room - 32.dp) / 5 - 8.dp)
        val on = control != null && !control.failed
        val stuck = over || state.step == MarkStep.CLASH
        // A step does not stop a picture that plays.
        fun by(ms: Long) {
            tapped()
            move(marking.step(here(), ms))
        }
        val back: @Composable RowScope.() -> Unit = {
            StepButton(stepLabels[0], on && position > 0, stringResource(R.string.mark_back_10_description)) { by(-10_000) }
            StepButton(stringResource(R.string.mark_back_3), on && position > 0, stringResource(R.string.mark_back_3_description)) { by(-3_000) }
        }
        val play: @Composable RowScope.() -> Unit = {
            PlayButton(control?.playing == true, enabled = on && (control?.playing == true || !stuck)) {
                stopped = false
                if (control?.playing == true) control.pause() else {
                    tapped()
                    control?.play()
                }
            }
        }
        val ahead: @Composable RowScope.() -> Unit = {
            StepButton(stepLabels[1], on && !stuck, stringResource(R.string.mark_forward_10_description)) { by(10_000) }
            StepButton(stringResource(R.string.mark_forward_60), on && !stuck, stringResource(R.string.mark_forward_60_description)) { by(60_000) }
        }
        val gap = Arrangement.spacedBy(if (wide || count > 1) 8.dp else 2.dp)
        val parts = when (count) {
            1 -> listOf(listOf(back, play, ahead))
            2 -> listOf(listOf(back, play), listOf(ahead))
            else -> listOf(listOf(back), listOf(play), listOf(ahead))
        }[row]
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = gap) { parts.forEach { it() } }
    }
    val high = if (low) 56.dp else 72.dp
    val teams: @Composable (NameFit) -> Unit = { fit ->
        val on = usable && state.finish
        val home: @Composable (Modifier) -> Unit = { TeamWon(match.homeTeam, home = true, on, if (fit == NameFit.STACKED) 56.dp else high, fit, it) { finish(ReviewCard.HOME) } }
        val away: @Composable (Modifier) -> Unit = { TeamWon(match.awayTeam, home = false, on, if (fit == NameFit.STACKED) 56.dp else high, fit, it) { finish(ReviewCard.AWAY) } }
        if (fit == NameFit.STACKED) {
            home(Modifier.fillMaxWidth())
            away(Modifier.fillMaxWidth())
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                home(Modifier.weight(1f).fillMaxHeight())
                away(Modifier.weight(1f).fillMaxHeight())
            }
        }
    }
    val serveButton: @Composable () -> Unit = { ServeButton(usable && state.serve && (begun || state.step == MarkStep.BEFORE_SERVE), high, onClick = ::serve) }
    val rareLeft: @Composable RowScope.() -> Unit = {
        if (state.drop) {
            StepButton(stringResource(R.string.mark_drop_serve), usable) {
                rare {
                    onMark { it.dropServe() }?.let { say(News.DROPPED, position) }
                    goOn()
                }
            }
        } else {
            val number = marking.last?.let { marking.numberAt(it.startMs) }
            StepButton(stringResource(R.string.mark_undo), usable && state.undo, number?.let { stringResource(R.string.mark_undo_description, it) }) {
                rare {
                    onMark { it.undo() }?.let {
                        control?.seekTo(it.atMs)
                        say(News.UNDONE, it.atMs)
                    }
                }
            }
        }
    }
    val rareRight: @Composable RowScope.() -> Unit = {
        when {
            state.drop -> StepButton(stringResource(R.string.mark_winner_later), usable && state.finish) { rare { finish(null) } }
            state.step == MarkStep.INSIDE -> StepButton(stringResource(R.string.mark_to_end), usable) { rare { state.span?.let { move(it.endMs) } } }
            else -> StepButton(stringResource(R.string.mark_change_winner), usable && state.change) { rare { onMark { it.changeWinner() } } }
        }
    }
    val rareRow: @Composable (Dp) -> Unit = { room ->
        // Measured with the words of every state, so that the buttons do not move from one state to the next.
        val words = listOf(R.string.mark_drop_serve, R.string.mark_undo, R.string.mark_winner_later, R.string.mark_to_end, R.string.mark_change_winner).map { stringResource(it) }
        if (showWhole(words, MaterialTheme.typography.labelMedium, (room - 8.dp) / 2 - 8.dp)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                rareLeft()
                rareRight()
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(rareLeft, rareRight).forEach { Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), content = it) }
            }
        }
    }
    // The lines name "Servisi Sil" at a rally in the way, at the end of the video when no name is on, and after a return to an open rally.
    val dropNamed = marking.openServeMs != null &&
        (state.step == MarkStep.CLASH || (state.step == MarkStep.ENDED_OPEN && !state.finish) || marking.openServeMs == openedWith)
    // The rows of steps that stand in the form, and the rare buttons below them. With large text on a small phone the steps take
    // several rows and push the rare buttons off the first screen. The button that a line names goes before the rows that can wait:
    // where the player can not start, only the steps back stay above it.
    val stepsAndRare: @Composable (Dp, IntRange) -> Unit = { room, rows ->
        val place = when {
            !dropNamed || stepRows(room) == 1 -> rows.last + 1
            state.step == MarkStep.OPEN -> rows.last
            else -> maxOf(1, rows.first)
        }
        var rareAt by remember { mutableIntStateOf(place) }
        LaunchedEffect(place) {
            if (place != rareAt) {
                // The buttons go back down only after the time of a second tap, which would meet a step in their place.
                if (place > rareAt) delay(DOUBLE_TAP_MS)
                rareAt = place
                moved = true
                delay(MOVED_MS)
            }
            moved = false
        }
        // The phone can turn in that time, and upright these rows may not be there to end it.
        DisposableEffect(Unit) { onDispose { moved = false } }
        // Each row keeps its key, so that the focus of a screen reader goes with its button.
        (rows.filter { it < rareAt } + RARE_ROW + rows.filter { it >= rareAt }).forEach { row ->
            key(row) { if (row == RARE_ROW) rareRow(room) else stepRow(room, row) }
        }
    }
    val listButton = remember { BringIntoViewRequester() }
    val rest: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val at = formatClock(position)
                val length = formatClock(marking.durationMs)
                val spoken = stringResource(R.string.mark_position_description, at, length)
                Text(
                    stringResource(R.string.mark_position, at, length), style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f).semantics { contentDescription = spoken },
                )
                FilterChip(selected = marking.fast, onClick = { onMark { it.withSpeed(!it.fast) } }, label = { Text(stringResource(R.string.editor_fast)) })
            }
            MarkBar(marking, position)
        }
        val openList = stringResource(R.string.report_open_rallies)
        Box(Modifier.bringIntoViewRequester(listButton)) {
            if (state.step == MarkStep.ENDED) PrimaryButton(openList, onOpenList) else SecondaryButton(openList, onOpenList)
        }
        // The marks wait until the server shows the match again. The words are those of every other screen of the match.
        if (match.noAccess) {
            Notice(stringResource(R.string.match_no_access), Tone.CAUTION)
            if (marking.onlyHere > 0) Notice(stringResource(R.string.mark_only_here_no_access, marking.onlyHere), Tone.CAUTION)
        }
        marking.refused.forEach { mark ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Notice(refusedText(marking, mark), Tone.CAUTION)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StepButton(stringResource(R.string.mark_refused_go), control != null && !control.failed) {
                        tapped()
                        move(mark.startMs)
                        scope.launch { form.animateScrollTo(0) }
                    }
                    StepButton(stringResource(R.string.mark_refused_delete), true) { refusedToDelete = mark }
                }
            }
        }
        Text(
            stringResource(R.string.mark_help, stringResource(R.string.mark_back_10), stringResource(R.string.mark_drop_serve), stringResource(R.string.mark_serve), stringResource(R.string.mark_undo)),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    // At the end of the video the list is the way on, wherever the form stands.
    LaunchedEffect(state.step == MarkStep.ENDED) {
        if (state.step == MarkStep.ENDED) {
            withFrameNanos { }
            listButton.bringIntoView()
        }
    }

    val window = LocalConfiguration.current
    if (window.screenWidthDp > window.screenHeightDp) {
        // Three rows of buttons in the bar at the bottom would leave the video no height, so they stand beside it.
        FlowScaffold(
            title = stringResource(R.string.mark_title), onBack = onBack, formScroll = form,
            pinned = {
                picture(Modifier.weight(1f, fill = false))
                Column(Modifier.heightIn(max = (window.screenHeightDp * 0.3f).dp).verticalScroll(rememberScrollState())) { lines(Modifier) }
            },
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val room = maxWidth
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    teams(nameFit(match, room))
                    serveButton()
                    stepsAndRare(room, 0 until stepRows(room))
                }
            }
            rest()
        }
    } else {
        val room = window.screenWidthDp.dp - Dimens.screenPadding * 2
        val fit = nameFit(match, room)
        // Two long names below each other and the steps would leave a small phone no room for the video.
        val stepsInForm = low && fit == NameFit.STACKED
        // With large text on a small phone the last row of steps leaves the bar, so that the video keeps its room.
        val inBar = if (stepsInForm) 0 else if (low && stepRows(room) > 1) stepRows(room) - 1 else stepRows(room)
        FlowScaffold(
            title = stringResource(R.string.mark_title), onBack = onBack, formScroll = form,
            // The two taps of every rally are the lowest buttons, where the thumb is.
            actions = {
                if (inBar > 0) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { repeat(inBar) { stepRow(room, it) } }
                teams(fit)
                serveButton()
            },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                picture(Modifier)
                lines(Modifier.heightIn(min = linesHigh))
                if (inBar < stepRows(room)) stepsAndRare(room, inBar until stepRows(room)) else rareRow(room)
            }
            rest()
        }
    }

    refusedToDelete?.let { mark ->
        ConfirmDialog(
            title = stringResource(R.string.mark_delete_title), body = stringResource(R.string.mark_delete_body), confirm = stringResource(R.string.mark_refused_delete),
            onConfirm = { refusedToDelete = null; onMark { it.deleteRefused(mark) } }, onDismiss = { refusedToDelete = null },
        )
    }
}

/** What stands under the video for each state. A screen reader reads it after a tap, so it is one short sentence. */
@Composable
private fun firstLine(state: MarkState, marking: Marking, match: MatchRecord): String {
    val number = state.number ?: 0
    return when (state.step) {
        MarkStep.FIRST -> stringResource(R.string.mark_first, stringResource(R.string.mark_serve))
        MarkStep.BETWEEN -> when (marking.last?.winner) {
            ReviewCard.HOME -> stringResource(R.string.mark_won, number, match.homeTeam)
            ReviewCard.AWAY -> stringResource(R.string.mark_won, number, match.awayTeam)
            else -> stringResource(R.string.mark_later, number)
        }
        MarkStep.NEAR -> stringResource(R.string.mark_near, number, formatClock(state.span?.startMs ?: 0))
        MarkStep.INSIDE -> if (state.span?.rejected == true) stringResource(R.string.mark_inside_rejected) else stringResource(R.string.mark_inside, number)
        MarkStep.OPEN -> stringResource(R.string.mark_open_rally, number)
        MarkStep.BEFORE_SERVE -> stringResource(R.string.mark_before_serve)
        // A serve that lies in an interval of the list makes no rally of its own, wherever the picture stands.
        MarkStep.CLASH, MarkStep.ENDED_OPEN -> when {
            !state.finish -> stringResource(R.string.mark_serve_inside)
            state.step == MarkStep.ENDED_OPEN -> stringResource(R.string.mark_ended)
            state.span?.rejected == true -> stringResource(R.string.mark_clash_rejected)
            else -> stringResource(R.string.mark_clash)
        }
        MarkStep.ENDED -> stringResource(R.string.mark_ended)
    }
}

/** The score of the server before this moment of the match. The number of the rally says which taps it knows. */
@Composable
private fun serverScore(analysis: AnalysisUi, position: Long): String? = analysis.rallies?.scoreBefore(position)?.let { rally ->
    rally.scoreAfter?.let { stringResource(R.string.mark_server_score, rally.sequence, it.set, it.home, it.away) }
}

/** How the marks and the score stand on the server. */
@Composable
private fun marksLine(marking: Marking, analysis: AnalysisUi, position: Long, waits: Boolean, waitedLong: Boolean): String? = when {
    waits && analysis.marksBarred == MarkTrouble.VIDEO_GONE -> stringResource(R.string.mark_video_gone)
    waits && analysis.marksBarred == MarkTrouble.NOT_TAKEN -> stringResource(R.string.mark_not_taken)
    waits && (waitedLong || analysis.markTrouble == MarkTrouble.RETRYING) -> stringResource(R.string.mark_waiting, marking.waiting)
    else -> serverScore(analysis, position)
}

/** The help for the next tap, or how the marks and the score stand on the server. */
@Composable
private fun secondLine(state: MarkState, marking: Marking, analysis: AnalysisUi, position: Long, waits: Boolean, waitedLong: Boolean): String? = when (state.step) {
    MarkStep.FIRST -> stringResource(R.string.mark_first_next)
    MarkStep.BETWEEN -> marksLine(marking, analysis, position, waits, waitedLong)
    MarkStep.NEAR -> stringResource(R.string.mark_near_help)
    MarkStep.INSIDE -> stringResource(R.string.mark_inside_help, stringResource(R.string.mark_to_end))
    MarkStep.OPEN -> if (state.long) stringResource(R.string.mark_long, stringResource(R.string.mark_back_10)) else stringResource(R.string.mark_pick_winner)
    // In a rally of the list the serve can not move to this moment.
    MarkStep.BEFORE_SERVE -> if (state.serve) stringResource(R.string.mark_before_serve_help, stringResource(R.string.mark_serve)) else null
    MarkStep.CLASH -> stringResource(if (state.finish) R.string.mark_clash_help else R.string.mark_serve_inside_help, stringResource(R.string.mark_drop_serve))
    MarkStep.ENDED_OPEN -> if (state.finish) stringResource(R.string.mark_ended_open) else stringResource(R.string.mark_serve_inside_help, stringResource(R.string.mark_drop_serve))
    MarkStep.ENDED -> stringResource(R.string.mark_ended_next)
}

@Composable
private fun refusedText(marking: Marking, mark: RallyMark): String {
    val from = formatClock(mark.startMs)
    val to = formatClock(mark.endMs)
    val blocker = marking.blockerOf(mark)
    return when {
        mark.refused != "RALLY_OVERLAP" -> stringResource(R.string.mark_refused, from, to)
        blocker != null -> stringResource(R.string.mark_refused_overlap, from, to, blocker)
        else -> stringResource(R.string.mark_refused_overlap_unknown, from, to)
    }
}

/** The first form in which both names show whole. */
@Composable
private fun nameFit(match: MatchRecord, room: Dp): NameFit {
    val names = listOf(match.homeTeam, match.awayTeam)
    val half = (room - 8.dp) / 2
    // The badge, its gap and the padding of the usual form take 66 dp, the padding of the tight one 16 dp.
    val usual = showWhole(names, MaterialTheme.typography.titleMedium, half - 66.dp)
    val tight = showWhole(names, MaterialTheme.typography.titleSmall, half - 16.dp)
    return if (usual) NameFit.USUAL else if (tight) NameFit.TIGHT else NameFit.STACKED
}

/** One tap on the team that won ends the rally. The home team is always the left or the upper one. */
@Composable
private fun TeamWon(name: String, home: Boolean, on: Boolean, high: Dp, fit: NameFit, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val tight = fit == NameFit.TIGHT
    val shape = MaterialTheme.shapes.medium
    val action = stringResource(R.string.mark_winner_action)
    Surface(
        modifier.clip(shape).clickable(enabled = on, onClickLabel = action, role = Role.Button, onClick = onClick), shape = shape,
        color = if (on) scheme.primaryContainer else scheme.surface,
        contentColor = if (on) scheme.onPrimaryContainer else scheme.onSurface.copy(alpha = 0.38f),
        border = BorderStroke(if (on) 2.dp else 1.dp, if (on) scheme.primary else LocalVsColors.current.divider),
    ) {
        Row(
            Modifier.heightIn(min = high).padding(horizontal = if (tight) 8.dp else 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!tight) TeamBadge(home, Modifier.alpha(if (on) 1f else 0.38f), size = 32.dp)
            Text(
                name, style = if (tight) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                textAlign = if (tight) TextAlign.Center else null, modifier = Modifier.weight(1f),
            )
        }
    }
}

/** "Servis". It is one button whether it is on or off, so that the focus of a screen reader stays on it through a whole rally. */
@Composable
private fun ServeButton(on: Boolean, high: Dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val action = stringResource(R.string.mark_serve_action)
    Button(
        onClick, Modifier.fillMaxWidth().heightIn(min = high).semantics { onClick(label = action, action = null) }, enabled = on, shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(disabledContainerColor = scheme.surface, disabledContentColor = scheme.onSurface.copy(alpha = 0.38f)),
        border = if (on) null else BorderStroke(1.dp, LocalVsColors.current.divider),
    ) { Text(stringResource(R.string.mark_serve), style = MaterialTheme.typography.titleMedium) }
}

/**
 * The whole video with every rally of it. It can not be dragged: a finger that touches it by accident would lose the place in a
 * long match. A screen reader gets the same from the line above it.
 */
@Composable
private fun MarkBar(marking: Marking, position: Long) {
    if (marking.durationMs <= 0) return
    val track = MaterialTheme.colorScheme.outlineVariant
    val here = MaterialTheme.colorScheme.primary
    val band = here.copy(alpha = 0.45f)
    val spans = marking.spans
    Canvas(Modifier.fillMaxWidth().height(14.dp).testTag(MARK_BAR_TAG)) {
        val scale = size.width / marking.durationMs
        val top = 2.dp.toPx()
        val thick = size.height - 2 * top
        drawRoundRect(track, Offset(0f, top), Size(size.width, thick), CornerRadius(thick / 2))
        spans.forEach { drawRect(band, Offset(it.startMs * scale, top), Size(((it.endMs - it.startMs) * scale).coerceAtLeast(1.dp.toPx()), thick)) }
        val line = 3.dp.toPx()
        drawRect(here, Offset((position * scale - line / 2).coerceIn(0f, size.width - line), 0f), Size(line, size.height))
    }
}

/**
 * What another screen of the match says while rallies are not on the server: they wait on the phone, the server refused them, or
 * their serve has no end. The count of the list and of the report lacks them. [analysis] is what the app knows about the job:
 * nobody is asked to wait for a request that the app does not send, or to go to a screen that is not open to them. With [noAccess]
 * the server does not show the match to this account, and the one button left for it takes the marks along.
 */
@Composable
fun MarksNotice(marking: Marking?, analysis: AnalysisUi?, onReport: Boolean = false, noAccess: Boolean = false) {
    if (marking == null) return
    val shut = noAccess || analysis?.markingShut == true
    if (marking.waiting > 0) {
        val barred = analysis?.marksBarred
        val waits = when {
            noAccess -> R.string.mark_only_here_no_access
            onReport -> R.string.mark_waiting_report
            barred == MarkTrouble.VIDEO_GONE -> R.string.mark_only_here
            barred == MarkTrouble.NOT_TAKEN -> R.string.mark_not_taken_list
            else -> R.string.mark_waiting_list
        }
        Notice(stringResource(waits, marking.waiting), Tone.CAUTION)
    }
    if (marking.refused.isNotEmpty()) Notice(stringResource(if (shut) R.string.mark_refused_only else R.string.mark_refused_list, marking.refused.size), Tone.CAUTION)
    val open = marking.openServeMs?.takeUnless { shut } ?: return
    Notice(stringResource(if (onReport) R.string.mark_open_serve_report else R.string.mark_open_serve_list, formatClock(open)), Tone.CAUTION)
}

/**
 * The words of the way to the marking screen. A person who has begun goes on where they stopped. Once they have confirmed the
 * list there is nothing to go on with, and a rally they add is a new one.
 */
@Composable
fun markLabel(match: MatchRecord): String {
    val through = match.analysis?.listConfirmed == true && match.marking?.left != true
    return stringResource(if (match.marking?.started == true && !through) R.string.mark_resume else R.string.mark_open)
}
