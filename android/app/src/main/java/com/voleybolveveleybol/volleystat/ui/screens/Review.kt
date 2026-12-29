package com.voleybolveveleybol.volleystat.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.ReviewProblem
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewTally
import com.voleybolveveleybol.volleystat.model.ScorerChoice
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.scorerChoices
import com.voleybolveveleybol.volleystat.model.tally
import com.voleybolveveleybol.volleystat.model.typedJersey
import com.voleybolveveleybol.volleystat.model.winnerOf
import com.voleybolveveleybol.volleystat.ui.components.DemoBanner
import com.voleybolveveleybol.volleystat.ui.components.EmptyState
import com.voleybolveveleybol.volleystat.ui.components.IconTile
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PointTypesDialog
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import com.voleybolveveleybol.volleystat.ui.components.SectionTitle
import com.voleybolveveleybol.volleystat.ui.components.TeamBadge
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.VsCard
import com.voleybolveveleybol.volleystat.ui.components.showWhole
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

/** The answers of a question two in a row where each shows whole in its half, and else one in a row. The last of an odd number keeps its half. */
@Composable
private fun AnswerGrid(labels: List<String>, answer: @Composable (Int, Modifier, Boolean) -> Unit) {
    if (labels.isEmpty()) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val two = showWhole(labels, MaterialTheme.typography.titleSmall, (maxWidth - 8.dp) / 2 - 32.dp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (two) {
                labels.indices.chunked(2).forEach { pair ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { answer(it, Modifier.weight(1f).fillMaxHeight(), false) }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            } else {
                labels.indices.forEach { answer(it, Modifier.fillMaxWidth(), true) }
            }
        }
    }
}

/**
 * The answers to "who scored". A person types any number from 1 to 99, or taps one that is there: the roster's, and the ones
 * chosen for this team earlier in this match. The two answers that need no number come first, so a full roster moves neither
 * of them away. The app offers numbers and picks none.
 */
@Composable
private fun ScorerAnswers(card: ReviewCard, choices: List<ScorerChoice>, enabled: Boolean, onAnswer: (String) -> Unit) {
    // Both belong to the card: the next one starts with an empty field that is closed.
    var typing by rememberSaveable(card.id) { mutableStateOf(false) }
    var typed by rememberSaveable(card.id) { mutableStateOf("") }
    val unknown = stringResource(R.string.review_unknown_player)
    val unknownAnswer: @Composable (Modifier, Boolean) -> Unit = { modifier, tick ->
        AnswerRow(unknown, card.answer == ReviewCard.UNKNOWN_PLAYER, enabled, onClick = { onAnswer(ReviewCard.UNKNOWN_PLAYER) }, modifier = modifier, tick = tick)
    }
    if (typing) {
        JerseyField(typed, choices, enabled, onTyped = { typed = it }, onDone = { onAnswer(ReviewCard.jersey(it)) })
        unknownAnswer(Modifier.fillMaxWidth(), true)
    } else {
        val type = stringResource(R.string.review_type_jersey)
        AnswerGrid(listOf(type, unknown)) { index, modifier, tick ->
            if (index == 0) SecondaryButton(type, onClick = { typing = true }, modifier = modifier, enabled = enabled) else unknownAnswer(modifier, tick)
        }
    }
    if (choices.isEmpty()) Text(stringResource(R.string.review_type_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val labels = choices.map { scorerLabel(it) }
    AnswerGrid(labels) { index, modifier, tick ->
        val value = ReviewCard.jersey(choices[index].jersey)
        AnswerRow(labels[index], chosen = card.answer == value, enabled = enabled, onClick = { onAnswer(value) }, modifier = modifier, tick = tick)
    }
}

@Composable
private fun scorerLabel(choice: ScorerChoice): String =
    if (choice.name == null) stringResource(R.string.review_jersey, choice.jersey) else stringResource(R.string.review_jersey_named, choice.jersey, choice.name)

/** The field for a jersey number. It takes the keyboard at once, and says whose number it is when the roster knows it. */
@Composable
private fun JerseyField(typed: String, choices: List<ScorerChoice>, enabled: Boolean, onTyped: (String) -> Unit, onDone: (Int) -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val number = typed.toIntOrNull()
    val known = choices.firstOrNull { it.jersey == number && it.name != null }
    val done = { if (enabled && number != null) onDone(number) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = typed, onValueChange = { onTyped(typedJersey(it)) }, enabled = enabled, singleLine = true, label = { Text(stringResource(R.string.review_jersey_field)) },
            supportingText = known?.let { { Text(scorerLabel(it)) } }, modifier = Modifier.weight(1f).focusRequester(focus),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { done() }),
        )
        // As high as the field, which leaves its label the first few points of its height.
        Button(onClick = done, enabled = enabled && number != null, shape = MaterialTheme.shapes.medium, modifier = Modifier.padding(top = 8.dp).heightIn(min = 56.dp)) {
            Text(stringResource(R.string.action_save), style = MaterialTheme.typography.labelLarge)
        }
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

/**
 * What one kind of undecided card means for the report: how many there are, and what the report does with their rallies. Cards
 * that are answered are no open cards, so no button of the screen leads to them. The row does, with [first] and [onGo].
 */
@Composable
private fun EndRow(title: String, body: String, first: ReviewCard? = null, onGo: (ReviewCard) -> Unit = {}) = VsCard {
    Text(title, style = MaterialTheme.typography.titleSmall)
    Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (first != null) SecondaryButton(stringResource(R.string.action_go_to_rally, first.rallySequence), onClick = { onGo(first) }, modifier = Modifier.padding(top = 12.dp))
}

/**
 * Past the last card. The report treats an open winner, a "not sure", an open detail question, an unsure type and an unknown
 * player each in its own way, so each has its own count and its own sentence. Only a review without an open card and without a
 * rally that has no winner says that everything is decided, and only while its cards are [current]: the server may hold others.
 */
@Composable
private fun ReviewEnd(tally: ReviewTally, current: Boolean, onGo: (ReviewCard) -> Unit) {
    val decided = tally.stop == null && tally.openDetails == 0
    if (decided && current) {
        val title = stringResource(R.string.review_empty_title)
        val body = stringResource(R.string.review_empty_body)
        if (lyingDown()) {
            // Beside the words the picture takes no height of its own. Above them it would push the rows below out of sight.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconTile(R.drawable.ic_task_alt)
                Column(Modifier.weight(1f)) {
                    SectionTitle(title)
                    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            EmptyState(R.drawable.ic_task_alt, title, body)
        }
    } else {
        SectionTitle(stringResource(R.string.review_end_title))
    }
    if (tally.stop != null) Notice(stringResource(R.string.review_end_stop, tally.stop.rallySequence), Tone.CAUTION)
    if (tally.openWinners > 0) EndRow(stringResource(R.string.review_end_open_winners, tally.openWinners), stringResource(R.string.review_end_open_winners_body))
    if (tally.unsureWinners > 0) EndRow(stringResource(R.string.review_end_unsure_winners, tally.unsureWinners), stringResource(R.string.review_end_unsure_winners_body))
    if (tally.openDetails > 0) EndRow(stringResource(R.string.review_end_open_details, tally.openDetails), stringResource(R.string.review_end_open_details_body))
    if (tally.unsureTypes > 0) EndRow(stringResource(R.string.review_end_unsure_types, tally.unsureTypes), stringResource(R.string.review_end_unsure_types_body), tally.unsureType, onGo)
    if (tally.unknownPlayers > 0) EndRow(stringResource(R.string.review_end_unknown_players, tally.unknownPlayers), stringResource(R.string.review_end_unknown_players_body), tally.unknownPlayer, onGo)
}

/**
 * The ways out of the end of the review, the first one filled. They stand one above the other. On a screen that is wider than high
 * they stand side by side, because three rows of buttons leave a phone that lies on its side no room for what the end has to say.
 */
@Composable
private fun EndButtons(vararg buttons: EndButton) {
    val beside = lyingDown()
    val button: @Composable (Int, Modifier) -> Unit = { index, modifier ->
        val it = buttons[index]
        // A third of a low screen has room for the words of a button, or for its picture and half of them.
        if (index == 0) PrimaryButton(it.text, it.onClick, modifier, it.enabled, it.icon.takeUnless { beside }) else SecondaryButton(it.text, it.onClick, modifier, it.enabled)
    }
    if (beside) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons.indices.forEach { button(it, Modifier.weight(1f)) } }
    } else {
        buttons.indices.forEach { button(it, Modifier) }
    }
}

private class EndButton(val text: String, val icon: Int? = null, val enabled: Boolean = true, val onClick: () -> Unit)

/** The screen is wider than high, so [FlowScaffold] puts the clip beside the questions and little height is left for them. */
@Composable
private fun lyingDown() = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }

@Composable
private fun CardsLoading() = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
    Text(stringResource(R.string.review_loading), style = MaterialTheme.typography.bodyMedium)
}

/**
 * 08: a short clip and one question. One tap answers, saves and moves on. The server's
 * suggestion, when there is one, is shown as a hint and is never selected for the user.
 */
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
    // The last read brought nothing. A new one may be on its way already; until it ends the cards are the old ones.
    val outdated = loadFailed || analysis.cardReads.failed
    // Cards the user skipped stay open. Past the last card the screen must not say that everything is decided.
    val firstOpen = deck?.cards?.indexOfFirst { it.open } ?: -1
    val tally = remember(deck) { deck?.tally() }
    // A card is what the answer is about. Without one, at the end or before the cards came, there is nothing to ask yet.
    val asksForDetails = detail == null && card != null
    val keyboardUp = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    FlowScaffold(
        title = stringResource(R.string.review_title), onBack = onBack,
        // Every card starts at its question, also after an answer from the end of a long roster.
        formScroll = rememberSaveable(card?.id, saver = ScrollState.Saver) { ScrollState(0) },
        // The clip is what the person answers from, so it stays in sight however many answers there are below it.
        pinned = if (deck == null || card == null || asksForDetails) null else ({
            val answered = deck.cards.count { !it.open }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LinearProgressIndicator(progress = { if (deck.cards.isEmpty()) 0f else answered / deck.cards.size.toFloat() }, modifier = Modifier.weight(1f), drawStopIndicator = {})
                Text(stringResource(R.string.review_position, analysis.cursor + 1, deck.cards.size), style = MaterialTheme.typography.labelMedium)
            }
            // The clip keeps its shape. Where the room is too low for the whole width it is narrower and stands in the middle.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.aspectRatio(16f / 9f).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.scrim)) { clip(card) }
            }
        }),
        actions = if (deck == null) {
            if (loadFailed || jobProblem == JobLoad.UNREACHABLE) ({ PrimaryButton(stringResource(R.string.action_retry), onRetry) }) else null
        // A person who types a number needs the room for the clip, the field and the way out. The buttons are back with the keyboard gone.
        } else if (asksForDetails || (card != null && keyboardUp)) null else ({
            if (card == null) {
                // The rally the set score stops at comes first: everything the report counts after it waits for this one answer.
                val stop = deck.cards.indexOfFirst { it.id == tally?.stop?.id }
                val goStop = if (stop < 0) null else EndButton(stringResource(R.string.action_go_to_rally, deck.cards[stop].rallySequence), R.drawable.ic_fact_check) { onMove(stop - analysis.cursor) }
                val goOpen = if (firstOpen < 0 || firstOpen == stop) null else EndButton(stringResource(R.string.review_go_open), R.drawable.ic_fact_check) { onMove(firstOpen - analysis.cursor) }
                val report = EndButton(stringResource(R.string.action_open_report), R.drawable.ic_bar_chart, onClick = onOpenReport)
                if (outdated) {
                    // The cards of now come first: the buttons after them lead by the cards from before.
                    val retry = EndButton(stringResource(R.string.action_retry), enabled = !analysis.readingCards, onClick = onRetry)
                    EndButtons(*listOfNotNull(retry, goStop ?: goOpen, report).toTypedArray())
                } else if (goStop != null || goOpen != null) {
                    EndButtons(*listOfNotNull(goStop, goOpen, report).toTypedArray())
                } else {
                    // Every card is answered. The next step towards an exact score is the list: a rally the analyzer missed has no card.
                    val list = EndButton(stringResource(R.string.rallies_title), onClick = onOpenRallies)
                    val previous = EndButton(stringResource(R.string.review_previous)) { onMove(-1) }.takeIf { deck.cards.isNotEmpty() }
                    EndButtons(*listOfNotNull(report, list, previous).toTypedArray())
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
            deck == null -> CardsLoading()
            card == null -> {
                when (analysis.reviewProblem) {
                    ReviewProblem.LOAD_FAILED -> Notice(stringResource(R.string.review_load_failed), Tone.NEGATIVE)
                    // The card that was refused was the last one, or the only one, so nothing stands in its place.
                    ReviewProblem.CARD_GONE -> Notice(stringResource(R.string.review_card_gone), Tone.CAUTION)
                    else -> if (analysis.readingCards) CardsLoading()
                }
                ReviewEnd(tally ?: deck.tally(), current = !outdated && !analysis.readingCards) { target -> onMove(deck.cards.indexOf(target) - analysis.cursor) }
                VsCard { DetailQuestionsSwitch(detail == true, onDetail) }
            }
            asksForDetails -> DetailQuestionsChoice(onDetail)
            else -> {
                val rally: @Composable () -> Unit = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.review_rally, card.rallySequence, formatClock(card.clipStartMs)), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f),
                        )
                        // Not while an answer or a correction is on its way: the editor would open on a list that is about to change.
                        TextButton(onClick = { onFixRally(card) }, enabled = !analysis.saving && !analysis.correcting) { Text(stringResource(R.string.review_fix_rally)) }
                    }
                }
                // A phone on its side has height for the question and its first answers, or for this line and the question.
                val questionFirst = lyingDown()
                if (!questionFirst) rally()

                when (analysis.reviewProblem) {
                    ReviewProblem.STALE -> Notice(stringResource(R.string.review_stale), Tone.CAUTION)
                    ReviewProblem.CARD_GONE -> Notice(stringResource(R.string.review_card_gone), Tone.CAUTION)
                    ReviewProblem.SAVE_FAILED -> Notice(stringResource(R.string.review_save_failed), Tone.NEGATIVE)
                    // The cards on screen are the ones from before the failed load.
                    ReviewProblem.LOAD_FAILED -> {
                        Notice(stringResource(R.string.review_load_failed), Tone.NEGATIVE)
                        SecondaryButton(stringResource(R.string.action_retry), onRetry)
                    }
                    else -> Unit
                }

                var pointTypesOpen by rememberSaveable { mutableStateOf(false) }
                val side = deck.winnerOf(card)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            stringResource(when (card.questionType) {
                                ReviewCard.TERMINAL_ACTION -> R.string.review_question_action
                                ReviewCard.SCORER -> R.string.review_question_scorer
                                else -> R.string.review_question_winner
                            }),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        // Which team's player the number belongs to: both teams are in the clip, and both can have a number 7.
                        if (card.questionType == ReviewCard.SCORER && (side == ReviewCard.HOME || side == ReviewCard.AWAY)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TeamBadge(home = side == ReviewCard.HOME, size = 24.dp)
                                Text(optionLabel(side, match), style = MaterialTheme.typography.titleSmall)
                            }
                        }
                    }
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
                        ScorerAnswers(card, scorerChoices(scorerRoster, deck, side), enabled, onAnswer)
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

                if (questionFirst) rally()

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
