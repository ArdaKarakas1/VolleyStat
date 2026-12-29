package com.voleybolveveleybol.volleystat.ui.screens

import com.voleybolveveleybol.volleystat.ui.components.TeamNames
import com.voleybolveveleybol.volleystat.ui.components.TeamRow
import com.voleybolveveleybol.volleystat.ui.components.teamNumber
import com.voleybolveveleybol.volleystat.ui.components.showWhole
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.ReportLoad
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.MissingDetails
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.StatValue
import com.voleybolveveleybol.volleystat.ui.components.DemoBanner
import com.voleybolveveleybol.volleystat.ui.components.DemoTag
import com.voleybolveveleybol.volleystat.ui.components.FactRow
import com.voleybolveveleybol.volleystat.ui.components.ListRow
import com.voleybolveveleybol.volleystat.ui.components.NotYetCard
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PointTypesDialog
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.RowDivider
import com.voleybolveveleybol.volleystat.ui.components.SegmentedChoice
import com.voleybolveveleybol.volleystat.ui.components.StatusChip
import com.voleybolveveleybol.volleystat.ui.components.TeamBadge
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.VsCard
import com.voleybolveveleybol.volleystat.ui.components.dashedOutline
import com.voleybolveveleybol.volleystat.ui.theme.Dimens
import androidx.compose.material3.FilterChip
import com.voleybolveveleybol.volleystat.model.MatchPart
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.missingDetails
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import androidx.compose.foundation.selection.selectableGroup

/**
 * A reported number in one of its three honest forms: measured, a lower bound (marked with a
 * plus), or no measurement at all, which is drawn as a dashed box and read aloud as such.
 * An unknown value is never drawn as 0.
 */
@Composable
fun ValueCell(value: StatValue, team: String, modifier: Modifier = Modifier) {
    val spoken = teamNumber(team, value.value.takeIf { value.status != StatValue.UNKNOWN }, atLeast = value.status == StatValue.PARTIAL)
    if (value.value == null || value.status == StatValue.UNKNOWN) {
        Box(
            modifier.size(width = 36.dp, height = 24.dp).dashedOutline(MaterialTheme.colorScheme.outline, 6.dp).clearAndSetSemantics { contentDescription = spoken },
        )
    } else {
        Text(
            if (value.status == StatValue.PARTIAL) "${value.value}+" else value.value.toString(),
            style = MaterialTheme.typography.titleMedium, modifier = modifier.semantics { contentDescription = spoken },
        )
    }
}

@Composable
private fun TeamColumn(name: String, home: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        TeamBadge(home)
    }
}

/** The name of a part of a video (ADR-0118): "Maç 2", "Maç sonrası", "Bitmemiş maç" or the part the count stopped in. */
@Composable
fun partLabel(part: MatchPart): String = when (part.kind) {
    MatchPart.MATCH -> stringResource(R.string.part_match, part.number)
    MatchPart.AFTER_MATCH -> stringResource(R.string.part_after_match)
    MatchPart.UNFINISHED -> stringResource(R.string.part_unfinished)
    else -> stringResource(R.string.part_stopped)
}

/** A score of two numbers; under PARTIAL a lower bound, so it carries the plus like every other partial number. */
private fun scoreText(home: Int, away: Int, atLeast: Boolean) = if (atLeast) "$home+ - $away+" else "$home - $away"

/** A set for a screen reader: its number, whether it is still running, and each team with its points. Two numbers alone do not say whose is whose. */
@Composable
private fun spokenSet(match: MatchRecord, set: SetScore): String = stringResource(
    R.string.report_set_spoken, stringResource(if (set.complete) R.string.rallies_set_header else R.string.report_set_open, set.number),
    teamNumber(match.homeTeam, set.home), teamNumber(match.awayTeam, set.away),
)

/**
 * Home on the left, away on the right, the score in the middle. Words stand in the middle when there
 * is no score. A video of one part shows its sets won; a video of several parts shows the matches
 * each team won, and the matches card below holds the sets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScoreHeader(match: MatchRecord, report: MatchReport?, modifier: Modifier = Modifier) {
    val known = report != null && report.scoreStatus != StatValue.UNKNOWN
    val parts = report?.matches.orEmpty()
    val single = parts.size <= 1
    val atLeast = report?.scoreStatus == StatValue.PARTIAL
    val won = { side: String -> parts.count { it.kind == MatchPart.MATCH && it.winner == side } }
    val home = if (single) parts.firstOrNull()?.setsWonHome ?: 0 else won(ReviewCard.HOME)
    val away = if (single) parts.firstOrNull()?.setsWonAway ?: 0 else won(ReviewCard.AWAY)
    val middle = if (known) scoreText(home, away, atLeast) else stringResource(R.string.report_score_unknown)
    val middleStyle = if (known) MaterialTheme.typography.displayLarge else MaterialTheme.typography.labelLarge
    val score: @Composable () -> Unit = {
        if (known) {
            val spoken = stringResource(
                if (single) R.string.report_score_spoken else R.string.report_matches_spoken, teamNumber(match.homeTeam, home, atLeast), teamNumber(match.awayTeam, away, atLeast),
            )
            Text(middle, style = middleStyle, maxLines = 1, softWrap = false, modifier = Modifier.semantics { contentDescription = spoken })
        } else {
            Text(
                middle, style = middleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.dashedOutline(MaterialTheme.colorScheme.outline, 8.dp).padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // A long name next to a large score had room for a few letters, and two teams of one club looked the same. Where a
            // name does not show whole beside the score, both stand above it.
            val taken = with(LocalDensity.current) { rememberTextMeasurer().measure(middle, middleStyle, softWrap = false).size.width.toDp() } + if (known) 0.dp else 28.dp
            if (showWhole(listOf(match.homeTeam, match.awayTeam), MaterialTheme.typography.titleSmall, (maxWidth - taken - 16.dp) / 2)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TeamColumn(match.homeTeam, home = true, modifier = Modifier.weight(1f))
                    score()
                    TeamColumn(match.awayTeam, home = false, modifier = Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    TeamNames(match.homeTeam, match.awayTeam)
                    score()
                }
            }
        }
        if (known && !single) {
            Text(stringResource(R.string.report_matches_won), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val sets = if (single) parts.firstOrNull()?.sets.orEmpty() else emptyList()
        if (sets.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                sets.forEach { set ->
                    val spoken = spokenSet(match, set)
                    Text(
                        "${set.home}-${set.away}", style = MaterialTheme.typography.titleSmall,
                        // A set that is still open is outlined with dashes so it never reads as a final set score.
                        modifier = (if (set.complete) Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                        else Modifier.dashedOutline(MaterialTheme.colorScheme.outline, 8.dp))
                            .semantics { contentDescription = spoken }.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/**
 * Every part of a video with its sets: shown when the video holds more than one part. A part's sets won
 * are a lower bound while the list may miss rallies, and in the part the count stopped in, which may
 * still close more sets. A match that ended before the stop on a confirmed list is final.
 */
@Composable
private fun MatchesCard(match: MatchRecord, parts: List<MatchPart>, mayBeMissing: Boolean) {
    VsCard(padding = PaddingValues(0.dp)) {
        SectionHeader(stringResource(R.string.report_matches))
        Column(Modifier.padding(horizontal = Dimens.cardPadding, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // In the order of every score below, home first and with the same line between them.
            Text("${match.homeTeam} - ${match.awayTeam}", style = MaterialTheme.typography.titleSmall)
            parts.forEach { part ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(partLabel(part), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading() })
                        val atLeast = mayBeMissing || part.kind == MatchPart.STOPPED
                        val plus = if (atLeast) "+" else ""
                        val spoken = stringResource(R.string.report_sets_won, teamNumber(match.homeTeam, part.setsWonHome, atLeast), teamNumber(match.awayTeam, part.setsWonAway, atLeast))
                        Text(
                            "${part.setsWonHome}$plus - ${part.setsWonAway}$plus", style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.semantics { contentDescription = spoken },
                        )
                    }
                    if (part.sets.isNotEmpty()) {
                        // A set that the rule has not closed yet is marked, so it never reads as a final set score,
                        // and a screen reader says in words that it is still running.
                        val sets = part.sets.joinToString(", ") { "${it.home}-${it.away}" + if (it.complete) "" else "…" }
                        val spokenSets = part.sets.map { spokenSet(match, it) }.joinToString(". ")
                        Text(
                            stringResource(R.string.report_part_sets, sets), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.semantics { contentDescription = spokenSets },
                        )
                    }
                    when (part.kind) {
                        MatchPart.AFTER_MATCH, MatchPart.UNFINISHED ->
                            Text(stringResource(R.string.report_part_after_match_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        MatchPart.STOPPED ->
                            Text(stringResource(R.string.report_part_stopped_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** The whole video or one of its parts: what the statistics below are counted over. Index 0 is the whole video. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScopeChoice(parts: List<MatchPart>, selected: Int, onSelect: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.report_scope_label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.selectableGroup()) {
            (listOf(stringResource(R.string.report_scope_video)) + parts.map { partLabel(it) }).forEachIndexed { index, label ->
                FilterChip(selected = index == selected, onClick = { onSelect(index) }, label = { Text(label) })
            }
        }
    }
}

@Composable
private fun CompareRow(label: String, match: MatchRecord, home: StatValue, away: StatValue) =
    TeamRow(label, Modifier.heightIn(min = 44.dp), home = { ValueCell(home, match.homeTeam) }, away = { ValueCell(away, match.awayTeam) })

/** [demo] puts the DEMO mark on the card itself, so that a picture of this card alone still says what its numbers are. */
@Composable
private fun SectionHeader(text: String, demo: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.primary, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .padding(horizontal = Dimens.cardPadding, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.weight(1f).semantics { heading() })
        if (demo) DemoTag()
    }
}

/**
 * Under the dashed boxes: how many points have no type or no player, and the switch that makes the review ask for them. With
 * the switch on, the way to the review stands next to it. A person who answered "not sure" has no open question there, so the
 * card also says that an answer can be changed.
 */
@Composable
private fun MissingDetailsPart(missing: MissingDetails?, asked: Boolean, onChange: (Boolean) -> Unit, onOpenReview: () -> Unit) {
    RowDivider()
    Column(Modifier.padding(horizontal = Dimens.cardPadding, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (missing != null) {
            Text(
                if (missing.types > 0) stringResource(R.string.report_details_missing, missing.types, missing.players) else stringResource(R.string.report_players_missing, missing.players),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        DetailQuestionsSwitch(asked, onChange)
        if (asked && missing != null) {
            Text(stringResource(R.string.report_details_way), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (asked) SecondaryButton(stringResource(R.string.action_go_review), onOpenReview, icon = R.drawable.ic_fact_check)
    }
}

@Composable
private fun ReportLoading() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    Text(stringResource(R.string.report_loading), style = MaterialTheme.typography.bodyMedium)
}

/** 09: the score, how complete the data is, and the ways deeper. Everything comes from the server's report. */
@Composable
fun ReportScreen(
    match: MatchRecord,
    load: ReportLoad,
    report: MatchReport?,
    onOpenReview: () -> Unit,
    onOpenPlayers: () -> Unit,
    onOpenStatus: () -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    onOpenRallies: () -> Unit = {},
    /** Opens the review on the rally the set score stops at. */
    onOpenStop: () -> Unit = {},
    /** Whether the review also asks for the type of a point and its player, and what the switch for it does. */
    detail: Boolean? = null,
    onDetail: (Boolean) -> Unit = {},
    /** Opens the marking screen. A match whose list a person makes opens on its report, so the way back to the marks is here too. */
    onMark: (() -> Unit)? = null,
) {
    var pointTypesOpen by rememberSaveable { mutableStateOf(false) }
    // 0 is the whole video; i is part i of the report. A report that lost parts falls back to the video.
    var scope by rememberSaveable { mutableIntStateOf(0) }
    FlowScaffold(title = stringResource(R.string.report_title), onBack = onBack) {
        when {
            load == ReportLoad.LOADING -> ReportLoading()
            load == ReportLoad.UNREACHABLE -> {
                Notice(stringResource(R.string.report_load_failed), Tone.NEGATIVE)
                // The marks are on this phone, and so is the list they were made on. The person goes on without the server.
                MarksNotice(match.marking, null, onReport = true)
                PrimaryButton(stringResource(R.string.action_retry), onRetry)
                if (onMark != null && match.marking?.jobId != null) SecondaryButton(markLabel(match), onMark, icon = R.drawable.ic_sports_volleyball)
            }
            // The server answered, and not with a report this app can read. Asking again would get the same answer.
            load == ReportLoad.OUTDATED -> Notice(stringResource(R.string.report_outdated_server), Tone.NEGATIVE)
            // The server does not show the match to this account. Asking again gets the same answer; the match's own
            // screen offers Telefondan Kaldır. Without this branch the screen would say that no report exists yet.
            load == ReportLoad.NO_ACCESS -> {
                Notice(stringResource(R.string.match_no_access), Tone.CAUTION)
                MarksNotice(match.marking, null, noAccess = true)
                PrimaryButton(stringResource(R.string.status_title), onOpenStatus)
            }
            report == null -> {
                ScoreHeader(match, null)
                NotYetCard(stringResource(R.string.report_unavailable_title), stringResource(R.string.report_unavailable_body))
                PrimaryButton(stringResource(R.string.status_title), onOpenStatus)
            }
            else -> {
                if (report.mock) DemoBanner()
                ScoreHeader(match, report)
                // Large text on a small phone leaves the second chip no room next to the first, so it goes under it.
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (report.verificationStatus) {
                        "VERIFIED" -> StatusChip(stringResource(R.string.report_verification_done), Tone.POSITIVE)
                        "PARTIALLY_VERIFIED" -> StatusChip(stringResource(R.string.report_verification_partial), Tone.CAUTION)
                        else -> StatusChip(stringResource(R.string.report_verification_draft), Tone.NEUTRAL)
                    }
                    if (report.scoreStatus == "PARTIAL") StatusChip(stringResource(R.string.report_score_partial), Tone.CAUTION)
                }
                // The numbers below lack what the server does not have yet.
                MarksNotice(match.marking, null, onReport = true)
                // One rally without a winner makes every later set boundary a guess, so the server
                // stops the set scores there. The screen says so instead of showing a short score silently.
                if (report.scoreStoppedAtRally != null) {
                    Notice(stringResource(R.string.report_score_stopped, report.scoreStoppedAtRally), Tone.CAUTION)
                    SecondaryButton(stringResource(R.string.action_go_to_rally, report.scoreStoppedAtRally), onOpenStop, icon = R.drawable.ic_fact_check)
                }
                // Answering every card does not make the score complete: a rally the analyzer never
                // proposed has no card. The report says so until the user has confirmed the list, and
                // for a demo job always, because invented intervals can not be confirmed.
                when {
                    report.ralliesMayBeMissing -> Notice(stringResource(if (report.mock) R.string.report_may_miss_demo else R.string.report_may_miss), Tone.NEUTRAL)
                    report.listConfirmed -> Notice(stringResource(R.string.report_list_confirmed), Tone.POSITIVE)
                }
                // Every winner is chosen, so the confirmation the paragraph above asks for is the one step left. It is made on the list.
                if (report.ralliesMayBeMissing && !report.mock && report.ralliesOpen == 0 && report.ralliesUnresolved == 0) {
                    SecondaryButton(stringResource(R.string.report_open_rallies), onOpenRallies, icon = R.drawable.ic_sports_volleyball)
                }
                if (report.ralliesOpen > 0) {
                    PrimaryButton(stringResource(R.string.report_open_review, report.ralliesOpen), onOpenReview, icon = R.drawable.ic_fact_check)
                }

                val several = report.matches.size > 1
                if (several) MatchesCard(match, report.matches, mayBeMissing = report.ralliesMayBeMissing)
                val part = report.matches.getOrNull(scope - 1)?.takeIf { several }
                val home = part?.home ?: report.home
                val away = part?.away ?: report.away
                VsCard(padding = PaddingValues(0.dp)) {
                    SectionHeader(stringResource(R.string.report_team_stats), demo = report.mock)
                    Column(Modifier.padding(horizontal = Dimens.cardPadding, vertical = 8.dp)) {
                        if (several) ScopeChoice(report.matches, if (part == null) 0 else scope, onSelect = { scope = it })
                        // The card names the teams itself: a picture of this card alone still says whose numbers it shows.
                        TeamNames(match.homeTeam, match.awayTeam, Modifier.padding(vertical = 8.dp))
                        CompareRow(stringResource(R.string.report_points), match, home.points, away.points)
                        CompareRow(stringResource(R.string.report_attack_points), match, home.attackPoints, away.attackPoints)
                        CompareRow(stringResource(R.string.report_block_points), match, home.blockPoints, away.blockPoints)
                        CompareRow(stringResource(R.string.report_aces), match, home.aces, away.aces)
                        CompareRow(stringResource(R.string.report_opponent_errors), match, home.opponentErrors, away.opponentErrors)
                        Text(stringResource(R.string.value_partial_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(stringResource(R.string.value_missing_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // The counts are those of the whole video, so they do not stand under the numbers of one match.
                    report.missingDetails()?.let { missing -> MissingDetailsPart(missing.takeIf { part == null }, detail == true, onDetail, onOpenReview) }
                }

                VsCard(padding = PaddingValues(0.dp)) {
                    SectionHeader(stringResource(R.string.report_stats))
                    ListRow(R.drawable.ic_groups, stringResource(R.string.report_player_stats), null, onOpenPlayers)
                    RowDivider()
                    ListRow(R.drawable.ic_smart_display, stringResource(R.string.report_review_video), null, onOpenReview)
                    RowDivider()
                    ListRow(R.drawable.ic_sports_volleyball, stringResource(R.string.rallies_title), null, onOpenRallies)
                    RowDivider()
                    if (onMark != null && (report.byHand || match.marking?.left == true)) {
                        ListRow(R.drawable.ic_add, markLabel(match), null, onMark)
                        RowDivider()
                    }
                    ListRow(R.drawable.ic_info, stringResource(R.string.definitions_title), null, { pointTypesOpen = true })
                    RowDivider()
                    // The lists open a match with a report here, so this row is the way to its deletion.
                    ListRow(R.drawable.ic_fact_check, stringResource(R.string.status_title), stringResource(R.string.report_status_body), onOpenStatus)
                }

                VsCard(padding = PaddingValues(0.dp)) {
                    SectionHeader(stringResource(R.string.report_coverage), demo = report.mock)
                    Column(Modifier.padding(horizontal = Dimens.cardPadding, vertical = 8.dp)) {
                        report.coverage.forEach { coverage ->
                            FactRow(
                                stringResource(when (coverage.metricId) {
                                    "TERMINAL_ACTION" -> R.string.report_coverage_action
                                    "SCORER" -> R.string.report_coverage_scorer
                                    else -> R.string.report_coverage_winner
                                }),
                                stringResource(R.string.report_coverage_value, coverage.verifiedN, coverage.eligibleN),
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        // The four rows below the gap add up to the first one. What the analyzer proposed is another
                        // number once the user has merged or added rallies.
                        FactRow(stringResource(R.string.report_rallies_listed), report.ralliesTotal.toString())
                        // After an analysis that failed nobody knows what it would have proposed, so the row goes: a missing number is no 0.
                        report.ralliesProposed?.let { FactRow(stringResource(R.string.report_rallies_total), it.toString()) }
                        FactRow(stringResource(R.string.report_rallies_user), report.ralliesUserCreated.toString())
                        Spacer(Modifier.height(4.dp))
                        FactRow(stringResource(R.string.report_rallies_verified), report.ralliesVerified.toString())
                        FactRow(stringResource(R.string.report_rallies_open), report.ralliesOpen.toString())
                        FactRow(stringResource(R.string.report_rallies_unresolved), report.ralliesUnresolved.toString())
                        FactRow(stringResource(R.string.report_rallies_rejected), report.ralliesRejected.toString())
                        Spacer(Modifier.height(4.dp))
                        // Once the user has moved, added, split or merged, the intervals are not the analyzer's alone. After an
                        // analysis that failed none of them is, so the line names no analyzer.
                        Text(
                            if (report.byHand) stringResource(R.string.report_source_by_hand)
                            else stringResource(if (report.corrections > 0) R.string.report_source_corrected else R.string.report_source, report.analyzerId, report.analyzerKind),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // The rule the server counted this report's set score with. Without one the report names none.
                        report.rules?.let { rules ->
                            Text(stringResource(R.string.report_rules, ruleCounting(rules)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // Play after a won match starts a new match (ADR-0118), so the report says where a match ends.
                            Text(stringResource(R.string.rule_match_end), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    // Outside the states above: a report that reloads underneath does not close the definitions.
    if (pointTypesOpen) PointTypesDialog { pointTypesOpen = false }
}

/** A count of confirmed decisions. While decisions are missing it is a lower bound and carries a plus. */
@Composable
private fun NumberCell(value: Int, modifier: Modifier = Modifier, strong: Boolean = false, lowerBound: Boolean = false) {
    Text(
        if (lowerBound) "$value+" else value.toString(),
        style = if (strong) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = modifier,
    )
}

/** 10: points per player, by jersey number. Only what the user attributed during review appears here. */
@Composable
fun PlayersScreen(
    match: MatchRecord,
    report: MatchReport?,
    homeRoster: List<Player>,
    awayRoster: List<Player>,
    load: ReportLoad = ReportLoad.READY,
    onRetry: () -> Unit = {},
    onBack: () -> Unit,
) {
    // Without a report the table has nothing to show, and an empty table would read as "no points".
    if (report == null) {
        FlowScaffold(title = stringResource(R.string.players_title), onBack = onBack) {
            when (load) {
                ReportLoad.UNREACHABLE -> {
                    Notice(stringResource(R.string.report_load_failed), Tone.NEGATIVE)
                    PrimaryButton(stringResource(R.string.action_retry), onRetry)
                }
                ReportLoad.NONE -> NotYetCard(stringResource(R.string.report_unavailable_title), stringResource(R.string.report_unavailable_body))
                ReportLoad.OUTDATED -> Notice(stringResource(R.string.report_outdated_server), Tone.NEGATIVE)
                ReportLoad.NO_ACCESS -> Notice(stringResource(R.string.match_no_access), Tone.CAUTION)
                else -> ReportLoading()
            }
        }
        return
    }
    var side by rememberSaveable { mutableIntStateOf(0) }
    var scope by rememberSaveable { mutableIntStateOf(0) }
    val several = report.matches.size > 1
    // 0 is the whole video; i is part i of the report.
    val part = report.matches.getOrNull(scope - 1)?.takeIf { several }
    val home = side == 0
    val roster = if (home) homeRoster else awayRoster
    val lines = (part?.players ?: report.players).filter { it.home == home }.sortedBy { it.jersey }
    val unattributed = if (part != null) (if (home) part.unattributedHome else part.unattributedAway)
    else if (home) report.unattributedHome else report.unattributedAway
    // A player's count can still grow while rallies are undecided or points have no player yet,
    // so until then every number in the table is a lower bound and must not read as a final total.
    val partOpen = part != null && part.home?.points?.status != StatValue.MEASURED
    val lowerBound = report.ralliesMayBeMissing || report.verificationStatus != "VERIFIED" || partOpen || (unattributed ?: 0) > 0
    val missing = stringResource(R.string.value_not_measured)
    FlowScaffold(title = stringResource(R.string.players_title), onBack = onBack) {
        if (report?.mock == true) DemoBanner(compact = true)
        SegmentedChoice(listOf(match.homeTeam, match.awayTeam), side, onSelect = { side = it })
        if (several) ScopeChoice(report.matches, if (part == null) 0 else scope, onSelect = { scope = it })
        VsCard(padding = PaddingValues(vertical = 8.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val number = Modifier.width(36.dp)
                val cell = Modifier.width(44.dp)
                // One line needs room for a readable name next to five numbers. A narrow phone or
                // enlarged text leaves none, so there the name gets its own line above the numbers.
                val stacked = maxWidth - 24.dp - 36.dp - 44.dp * 5 < 96.dp * LocalDensity.current.fontScale
                val columns = listOf(R.string.players_col_attack, R.string.players_col_block, R.string.players_col_serve, R.string.players_col_dig, R.string.players_col_points)
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!stacked) {
                            Text(stringResource(R.string.players_col_number), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = number)
                            Text(stringResource(R.string.players_col_player), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        }
                        // A name that is wider than its column gets smaller letters: five columns share the width of a small phone.
                        val header = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        columns.forEach {
                            BasicText(
                                stringResource(it), style = header, maxLines = 1, softWrap = false, modifier = if (stacked) Modifier.weight(1f).padding(horizontal = 2.dp) else cell,
                                autoSize = TextAutoSize.StepBased(minFontSize = 7.sp, maxFontSize = header.fontSize),
                            )
                        }
                    }
                    RowDivider()
                    if (lines.isEmpty()) {
                        Text(stringResource(R.string.players_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(Dimens.cardPadding))
                    }
                    lines.forEach { line ->
                        val name = roster.firstOrNull { it.jersey == line.jersey }?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.review_jersey, line.jersey)
                        val numbers: @Composable RowScope.() -> Unit = {
                            val slot = if (stacked) Modifier.weight(1f) else cell
                            NumberCell(line.attackPoints, slot, lowerBound = lowerBound)
                            NumberCell(line.blockPoints, slot, lowerBound = lowerBound)
                            NumberCell(line.aces, slot, lowerBound = lowerBound)
                            // Defence is not measured at all: a dashed box, never a zero.
                            Box(slot, contentAlignment = Alignment.Center) {
                                Box(Modifier.size(width = 24.dp, height = 18.dp).dashedOutline(MaterialTheme.colorScheme.outline, 5.dp).clearAndSetSemantics { contentDescription = missing })
                            }
                            NumberCell(line.points, slot, strong = true, lowerBound = lowerBound)
                        }
                        if (stacked) {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(line.jersey.toString(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                    Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = numbers)
                            }
                        } else {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = Dimens.touchTarget), verticalAlignment = Alignment.CenterVertically) {
                                Text(line.jersey.toString(), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = number)
                                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                numbers()
                            }
                        }
                    }
                    if (unattributed != null && unattributed > 0) {
                        RowDivider()
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = Dimens.touchTarget), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.players_unattributed), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            NumberCell(unattributed, cell, strong = true)
                        }
                    }
                }
            }
        }
        Text(stringResource(R.string.players_points_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (lowerBound) Text(stringResource(R.string.value_partial_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.players_dig_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
