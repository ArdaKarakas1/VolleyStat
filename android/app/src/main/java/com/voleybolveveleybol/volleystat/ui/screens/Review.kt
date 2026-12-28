package com.voleybolveveleybol.volleystat.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.ReviewProblem
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewTally
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.tally
import com.voleybolveveleybol.volleystat.ui.components.DemoBanner
import com.voleybolveveleybol.volleystat.ui.components.EmptyState
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PointTypesDialog
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import com.voleybolveveleybol.volleystat.ui.components.SectionTitle
import com.voleybolveveleybol.volleystat.ui.components.TeamBadge
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.VsCard
import com.voleybolveveleybol.volleystat.ui.formatClock
import com.voleybolveveleybol.volleystat.ui.theme.Dimens
import com.voleybolveveleybol.volleystat.ui.theme.LocalVsColors

/** One answer row. The user's saved answer is marked with words and a tick, not by colour alone. */
@Composable
private fun AnswerRow(
    text: String, chosen: Boolean, enabled: Boolean, onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(), leading: (@Composable () -> Unit)? = null,
    /** Half-width answers have no room for the tick; the words under the answer still mark it. */
    tick: Boolean = true,
    /** Told when the text does not end within [maxLines]. */
    onCut: () -> Unit = {},
    maxLines: Int = Int.MAX_VALUE,
) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = if (chosen) scheme.primaryContainer else scheme.surface,
        border = BorderStroke(if (chosen) 2.dp else 1.dp, if (chosen) scheme.primary else LocalVsColors.current.divider),
    ) {
        Row(Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (leading != null) leading()
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.titleSmall, maxLines = maxLines, overflow = TextOverflow.Ellipsis, onTextLayout = { if (it.hasVisualOverflow) onCut() })
                if (chosen) Text(stringResource(R.string.review_your_answer), style = MaterialTheme.typography.bodySmall, color = scheme.onPrimaryContainer)
            }
            if (chosen && tick) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = scheme.primary)
        }
    }
}

@Composable
private fun optionLabel(option: String, match: MatchRecord): String = when (option) {
    ReviewCard.HOME -> match.homeTeam
    ReviewCard.AWAY -> match.awayTeam
    ReviewCard.NOT_A_RALLY -> stringResource(R.string.review_not_a_rally)
    ReviewCard.UNSURE -> stringResource(R.string.review_unsure)
    "ATTACK" -> stringResource(R.string.review_action_attack)
    "BLOCK" -> stringResource(R.string.review_action_block)
    "ACE" -> stringResource(R.string.review_action_ace)
    "OPPONENT_ERROR" -> stringResource(R.string.review_action_error)
    ReviewCard.UNKNOWN_PLAYER -> stringResource(R.string.review_unknown_player)
    else -> option
}

/**
 * Up to two answers of the winner question in one row, which keeps all four next to the clip on a small phone. Where one of
 * them does not end within two lines of its half, each gets a row of its own: two teams never read the same.
 */
@Composable
private fun AnswerPair(pair: List<String>, match: MatchRecord, answer: String?, enabled: Boolean, onAnswer: (String) -> Unit) {
    val labels = pair.map { optionLabel(it, match) }
    var sideBySide by remember(labels, LocalDensity.current, LocalConfiguration.current.screenWidthDp) { mutableStateOf(true) }
    val answers: @Composable (Modifier) -> Unit = { modifier ->
        pair.forEachIndexed { index, option ->
            AnswerRow(
                labels[index], chosen = answer == option, enabled = enabled, onClick = { onAnswer(option) },
                modifier = modifier, tick = !sideBySide, onCut = { sideBySide = false }, maxLines = if (sideBySide) 2 else Int.MAX_VALUE,
                leading = when (option) {
                    ReviewCard.HOME -> ({ TeamBadge(home = true, size = 32.dp) })
                    ReviewCard.AWAY -> ({ TeamBadge(home = false, size = 32.dp) })
                    else -> null
                },
            )
        }
    }
    if (sideBySide) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) { answers(Modifier.weight(1f).fillMaxHeight()) }
    } else {
        answers(Modifier.fillMaxWidth())
    }
}

/** The switch for the questions about the type of a point and its player. It says what it does, wherever it stands. */
@Composable
internal fun DetailQuestionsSwitch(asked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Row(
        modifier.fillMaxWidth().heightIn(min = Dimens.touchTarget).toggleable(value = asked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.review_details_switch), style = MaterialTheme.typography.titleSmall)
            Text(stringResource(R.string.review_details_helper), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = asked, onCheckedChange = null, enabled = enabled)
    }
}

/** One of the two answers to "what shall the app ask": a name, and what the report shows for it. Neither is the usual one. */
@Composable
private fun AskChoice(title: String, body: String, onClick: () -> Unit) = VsCard(onClick = onClick) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Before the first card: whether the app also asks for the type of each point and its player. A person who finds the switch
 * only at the end of a match watches every clip a second time.
 */
@Composable
private fun DetailQuestionsChoice(onChoose: (Boolean) -> Unit) {
    SectionTitle(stringResource(R.string.review_ask_title))
    Text(stringResource(R.string.review_ask_body), style = MaterialTheme.typography.bodyMedium)
    AskChoice(stringResource(R.string.review_ask_winner), stringResource(R.string.review_ask_winner_body)) { onChoose(false) }
    AskChoice(stringResource(R.string.review_ask_details), stringResource(R.string.review_ask_details_body)) { onChoose(true) }
    Text(
        stringResource(R.string.review_ask_note, stringResource(R.string.review_details_switch)), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** What one kind of undecided card means for the report: how many there are, and what the report does with their rallies. */
@Composable
private fun EndRow(title: String, body: String) = VsCard {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/**
 * Past the last card. The report treats an open winner, a "not sure", an open detail question and an unsure type each in its
 * own way, so each has its own count and its own sentence. Only a review without any of them says that everything is decided.
 */
@Composable
private fun ReviewEnd(tally: ReviewTally) {
    val decided = tally.stop == null && tally.openDetails == 0
    if (decided) {
        EmptyState(R.drawable.ic_task_alt, stringResource(R.string.review_empty_title), stringResource(R.string.review_empty_body))
    } else {
        SectionTitle(stringResource(R.string.review_end_title))
    }
    if (tally.stop != null) Notice(stringResource(R.string.review_end_stop, tally.stop.rallySequence), Tone.CAUTION)
    if (tally.openWinners > 0) EndRow(stringResource(R.string.review_end_open_winners, tally.openWinners), stringResource(R.string.review_end_open_winners_body))
    if (tally.unsureWinners > 0) EndRow(stringResource(R.string.review_end_unsure_winners, tally.unsureWinners), stringResource(R.string.review_end_unsure_winners_body))
    if (tally.openDetails > 0) EndRow(stringResource(R.string.review_end_open_details, tally.openDetails), stringResource(R.string.review_end_open_details_body))
    if (tally.unsureTypes > 0) EndRow(stringResource(R.string.review_end_unsure_types, tally.unsureTypes), stringResource(R.string.review_end_unsure_types_body))
}

/**
 * 08: a short clip and one question. One tap answers, saves and moves on. The server's
 * suggestion, when there is one, is shown as a hint and is never selected for the user.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReviewScreen(
    match: MatchRecord,
    analysis: AnalysisUi,
    /** Whether the app also asks for the type of a point and its player. Null while the person has not decided: then the screen asks that first. */
    detail: Boolean?,
    /** Roster of the side that won the rally of the current card, for the "who scored" question. */
    scorerRoster: List<Player>,
    onAnswer: (String) -> Unit,
    onMove: (Int) -> Unit,
    onDetail: (Boolean) -> Unit,
    onOpenReport: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit = {},
    /** Opens the range editor on the rally of this card: its clip is cut wrong, holds two rallies, or is half a rally. */
    onFixRally: (ReviewCard) -> Unit = {},
    onOpenRallies: () -> Unit = {},
    clip: @Composable (ReviewCard) -> Unit,
) {
    val deck = analysis.deck
    val card = analysis.card
    // Without a job there are no cards to wait for. The screen says why instead of spinning.
    val jobProblem = analysis.jobProblem
    val loadFailed = analysis.reviewProblem == ReviewProblem.LOAD_FAILED
    // Cards the user skipped stay open. Past the last card the screen must not say that everything is decided.
    val firstOpen = deck?.cards?.indexOfFirst { it.open } ?: -1
    val tally = remember(deck) { deck?.tally() }
    // A card is what the answer is about. Without one, at the end or before the cards came, there is nothing to ask yet.
    val asksForDetails = detail == null && card != null
    FlowScaffold(
        title = stringResource(R.string.review_title), onBack = onBack,
        actions = if (deck == null) {
            if (loadFailed || jobProblem == JobLoad.UNREACHABLE) ({ PrimaryButton(stringResource(R.string.action_retry), onRetry) }) else null
        } else if (asksForDetails) null else ({
            if (card == null) {
                // The rally the set score stops at comes first: everything the report counts after it waits for this one answer.
                val stop = deck.cards.indexOfFirst { it.id == tally?.stop?.id }
                if (stop >= 0) {
                    PrimaryButton(stringResource(R.string.action_go_to_rally, deck.cards[stop].rallySequence), onClick = { onMove(stop - analysis.cursor) }, icon = R.drawable.ic_fact_check)
                    if (firstOpen >= 0 && firstOpen != stop) SecondaryButton(stringResource(R.string.review_go_open), onClick = { onMove(firstOpen - analysis.cursor) })
                    SecondaryButton(stringResource(R.string.action_open_report), onOpenReport)
                } else if (firstOpen >= 0) {
                    PrimaryButton(stringResource(R.string.review_go_open), onClick = { onMove(firstOpen - analysis.cursor) }, icon = R.drawable.ic_fact_check)
                    SecondaryButton(stringResource(R.string.action_open_report), onOpenReport)
                } else {
                    PrimaryButton(stringResource(R.string.action_open_report), onOpenReport, icon = R.drawable.ic_bar_chart)
                    // Every card is answered. The next step towards an exact score is the list: a rally the analyzer missed has no card.
                    SecondaryButton(stringResource(R.string.rallies_title), onOpenRallies)
                    if (deck.cards.isNotEmpty()) SecondaryButton(stringResource(R.string.review_previous), onClick = { onMove(-1) })
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SecondaryButton(stringResource(R.string.review_previous), onClick = { onMove(-1) }, enabled = analysis.cursor > 0 && !analysis.saving, modifier = Modifier.weight(1f))
                    // Moving on without an answer leaves the card open; nothing is recorded.
                    PrimaryButton(stringResource(if (card.open) R.string.review_skip else R.string.review_next), onClick = { onMove(1) }, enabled = !analysis.saving, modifier = Modifier.weight(1f))
                }
            }
        }),
    ) {
        if (analysis.job?.mock == true) DemoBanner(compact = true)
        when {
            deck == null && jobProblem != null -> Notice(stringResource(jobProblemText(jobProblem)), if (jobProblem == JobLoad.UNREACHABLE) Tone.NEGATIVE else Tone.CAUTION)
            deck == null && loadFailed -> Notice(stringResource(R.string.review_load_failed), Tone.NEGATIVE)
            deck == null -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.review_loading), style = MaterialTheme.typography.bodyMedium)
            }
            card == null -> {
                ReviewEnd(tally ?: deck.tally())
                VsCard { DetailQuestionsSwitch(detail == true, onDetail) }
            }
            asksForDetails -> DetailQuestionsChoice(onDetail)
            else -> {
                val answered = deck.cards.count { !it.open }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    LinearProgressIndicator(progress = { if (deck.cards.isEmpty()) 0f else answered / deck.cards.size.toFloat() }, modifier = Modifier.weight(1f), drawStopIndicator = {})
                    Text(stringResource(R.string.review_position, analysis.cursor + 1, deck.cards.size), style = MaterialTheme.typography.labelMedium)
                }
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.scrim)) { clip(card) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.review_rally, card.rallySequence, formatClock(card.clipStartMs)), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                    )
                    // Not while an answer or a correction is on its way: the editor would open on a list that is about to change.
                    TextButton(onClick = { onFixRally(card) }, enabled = !analysis.saving && !analysis.correcting) { Text(stringResource(R.string.review_fix_rally)) }
                }

                when (analysis.reviewProblem) {
                    ReviewProblem.STALE -> Notice(stringResource(R.string.review_stale), Tone.CAUTION)
                    ReviewProblem.SAVE_FAILED -> Notice(stringResource(R.string.review_save_failed), Tone.NEGATIVE)
                    // The cards on screen are the ones from before the failed load.
                    ReviewProblem.LOAD_FAILED -> {
                        Notice(stringResource(R.string.review_load_failed), Tone.NEGATIVE)
                        SecondaryButton(stringResource(R.string.action_retry), onRetry)
                    }
                    else -> Unit
                }

                var pointTypesOpen by rememberSaveable { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(when (card.questionType) {
                            ReviewCard.TERMINAL_ACTION -> R.string.review_question_action
                            ReviewCard.SCORER -> R.string.review_question_scorer
                            else -> R.string.review_question_winner
                        }),
                        style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                    )
                    // The four answers are terms of the sport. Their definitions are one tap away, off the card.
                    if (card.questionType == ReviewCard.TERMINAL_ACTION) {
                        IconButton(onClick = { pointTypesOpen = true }) {
                            Icon(painterResource(R.drawable.ic_info), contentDescription = stringResource(R.string.definitions_open), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (pointTypesOpen) PointTypesDialog { pointTypesOpen = false }
                // Only a real suggestion gets a line. It is a hint; the app never selects it for the user.
                if (card.questionType == ReviewCard.RALLY_WINNER && card.suggestedValue != null) {
                    Text(stringResource(R.string.review_hint, optionLabel(card.suggestedValue, match)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                val enabled = !analysis.saving
                Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (card.questionType == ReviewCard.SCORER) {
                        if (scorerRoster.none { it.jersey != null }) Notice(stringResource(R.string.review_no_roster), Tone.NEUTRAL)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            scorerRoster.filter { it.jersey != null }.sortedBy { it.jersey }.forEach { player ->
                                val value = ReviewCard.jersey(player.jersey!!)
                                Box(Modifier.widthIn(min = 148.dp)) {
                                    AnswerRow(
                                        if (player.name.isBlank()) stringResource(R.string.review_jersey, player.jersey) else stringResource(R.string.review_jersey_named, player.jersey, player.name),
                                        chosen = card.answer == value, enabled = enabled, onClick = { onAnswer(value) },
                                    )
                                }
                            }
                        }
                        AnswerRow(stringResource(R.string.review_unknown_player), card.answer == ReviewCard.UNKNOWN_PLAYER, enabled, onClick = { onAnswer(ReviewCard.UNKNOWN_PLAYER) })
                    } else if (card.questionType == ReviewCard.RALLY_WINNER) {
                        // Home is on the left, or on top, as on every other screen, and the order never changes.
                        val teams = listOf(ReviewCard.HOME, ReviewCard.AWAY).filter { it in card.options }
                        (listOf(teams) + (card.options - teams.toSet()).chunked(2)).filter { it.isNotEmpty() }.forEach { pair -> AnswerPair(pair, match, card.answer, enabled, onAnswer) }
                    } else {
                        // The order of the answers never changes from card to card.
                        card.options.forEach { option ->
                            AnswerRow(
                                optionLabel(option, match), chosen = card.answer == option, enabled = enabled, onClick = { onAnswer(option) },
                                leading = when (option) {
                                    ReviewCard.HOME -> ({ TeamBadge(home = true, size = 32.dp) })
                                    ReviewCard.AWAY -> ({ TeamBadge(home = false, size = 32.dp) })
                                    else -> null
                                },
                            )
                        }
                    }
                }

                // Not while an answer is on its way: its cards were asked for with the switch as it stands.
                VsCard { DetailQuestionsSwitch(detail == true, onDetail, enabled = enabled) }
            }
        }
    }
}

/** Stand-in for the clip where no player can run (previews and screenshot tests). */
@Composable
fun ClipPlaceholder() {
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
        Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = stringResource(R.string.review_clip_description), tint = MaterialTheme.colorScheme.primary)
        }
    }
}
