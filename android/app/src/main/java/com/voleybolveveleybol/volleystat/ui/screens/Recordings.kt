package com.voleybolveveleybol.volleystat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.voleybolveveleybol.volleystat.AppUiState
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.RecordingCopy
import com.voleybolveveleybol.volleystat.RecordingFile
import com.voleybolveveleybol.volleystat.RecordingUse
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.data.HalfFile
import com.voleybolveveleybol.volleystat.model.SPACE_RESERVE_BYTES
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.RowDivider
import com.voleybolveveleybol.volleystat.ui.components.SectionTitle
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.VsCard
import com.voleybolveveleybol.volleystat.ui.formatBytes
import com.voleybolveveleybol.volleystat.ui.formatBytesInText
import com.voleybolveveleybol.volleystat.ui.formatDuration
import com.voleybolveveleybol.volleystat.ui.formatMoment
import com.voleybolveveleybol.volleystat.ui.percentOf
import com.voleybolveveleybol.volleystat.ui.theme.Dimens

/** What the recordings of the profile ask for, each with the recording's path. */
class RecordingActions(
    /** Bu Kayıtla Maç Kur. */
    val onUse: (String) -> Unit = {},
    /** Opens the system's save dialog; false when the phone has none. */
    val onSaveCopy: (String) -> Boolean = { true },
    val onStopCopy: () -> Unit = {},
)

/** The app's own recordings: no other app sees them, so everything a person can do with one stands here. */
@Composable
fun RecordingsSection(state: AppUiState, actions: RecordingActions, onDelete: (String) -> Unit) {
    var toDelete by rememberSaveable { mutableStateOf<String?>(null) }
    var toUse by rememberSaveable { mutableStateOf<String?>(null) }
    var noSaveDialog by rememberSaveable { mutableStateOf(false) }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    SectionTitle(stringResource(R.string.profile_recordings))
    VsCard {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.recordings_helper), style = MaterialTheme.typography.bodyMedium, color = quiet)
            if (state.recordings.isEmpty()) {
                Text(stringResource(R.string.recordings_empty), style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(stringResource(R.string.recordings_private), style = MaterialTheme.typography.bodyMedium, color = quiet)
            }
            if (noSaveDialog) Notice(stringResource(R.string.copy_no_dialog), Tone.CAUTION)
            state.recordings.forEach { recording ->
                RowDivider()
                RecordingRow(
                    recording, state,
                    // A setup that holds another video asks before this recording takes its place.
                    onUse = { if (state.draft.video == null) actions.onUse(recording.path) else toUse = recording.path },
                    onSaveCopy = { noSaveDialog = !actions.onSaveCopy(recording.path) },
                    onStopCopy = actions.onStopCopy,
                    onDelete = { toDelete = recording.path },
                )
            }
        }
    }

    state.recordings.firstOrNull { it.path == toDelete }?.let { recording ->
        // Without the file the clips of its match come over the connection.
        val played = state.matches.firstOrNull { it.video?.location == recording.path && it.check?.status == VideoCheck.READY }
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(stringResource(R.string.recording_delete_title)) },
            text = {
                Text(
                    stringResource(R.string.recording_delete_body, recording.name) +
                        played?.let { " " + stringResource(R.string.recording_delete_match, it.title) }.orEmpty()
                )
            },
            confirmButton = { TextButton(onClick = { onDelete(recording.path); toDelete = null }) { Text(stringResource(R.string.action_delete)) } },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(stringResource(R.string.action_give_up)) } },
        )
    }
    val waiting = state.draft.video
    if (toUse != null && waiting != null) {
        AlertDialog(
            onDismissRequest = { toUse = null },
            title = { Text(stringResource(R.string.recording_replace_title)) },
            text = { Text(stringResource(R.string.recording_replace_body, waiting.fileName)) },
            confirmButton = { TextButton(onClick = { toUse?.let(actions.onUse); toUse = null }) { Text(stringResource(R.string.action_replace_recording)) } },
            dismissButton = { TextButton(onClick = { toUse = null }) { Text(stringResource(R.string.action_give_up)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordingRow(
    recording: RecordingFile,
    state: AppUiState,
    onUse: () -> Unit,
    onSaveCopy: () -> Unit,
    onStopCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val length = state.recordingLengths[recording.path]
    val use = state.recordingUse(recording.path)
    val copy = state.recordingCopy?.takeIf { it.name == recording.name }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = Dimens.touchTarget), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                // Two recordings of one evening differ in the time and the length, and their names say neither.
                val facts = listOfNotNull(recording.endedAtMs?.let(::formatMoment), length?.let(::formatDuration), formatBytes(recording.sizeBytes))
                Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
                // The copy and the question before a deletion call the file by this name.
                Text(recording.name, style = MaterialTheme.typography.bodySmall, color = quiet)
            }
            if (!state.recordingInUse(recording)) {
                IconButton(onClick = onDelete) {
                    Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(R.string.recording_delete_description, recording.name))
                }
            }
        }
        state.earlyEnds[recording.name]?.let { Text(stringResource(earlyEndText(it)), style = MaterialTheme.typography.bodySmall, color = quiet) }
        val note = when (use) {
            RecordingUse.SETUP -> stringResource(R.string.recording_in_setup)
            RecordingUse.UPLOAD -> stringResource(R.string.recordings_in_use)
            RecordingUse.MATCH -> state.matches.firstOrNull { it.video?.location == recording.path }?.let { stringResource(R.string.recording_of_match, it.title) }
            RecordingUse.FREE -> null
        }
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = quiet)
        if (length == null) {
            val words = when {
                recording.path !in state.recordingLengths -> stringResource(R.string.recording_reading)
                // The recording of a match or of a setup has its place already.
                use != RecordingUse.FREE -> stringResource(R.string.recording_unreadable)
                else -> stringResource(R.string.recording_unreadable) + " " + stringResource(R.string.recording_unreadable_free)
            }
            Text(words, style = MaterialTheme.typography.bodySmall, color = quiet)
        }
        // A file without a length plays nowhere: it makes no match, and a copy of it would only look like one.
        if (length != null && copy?.running != true) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (use == RecordingUse.FREE) TextButton(onClick = onUse, enabled = !state.readingVideo) { Text(stringResource(R.string.action_use_recording)) }
                // One copy runs at a time.
                TextButton(onClick = onSaveCopy, enabled = state.recordingCopy?.running != true) { Text(stringResource(R.string.action_save_copy)) }
            }
        }
        if (copy != null) CopyState(copy, onStopCopy, Modifier.padding(top = 4.dp))
    }
}

/** How far the copy of a recording is, or how it ended. */
@Composable
fun CopyState(copy: RecordingCopy, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val result = copy.result
    if (result == null) {
        val percent = percentOf(copy.copiedBytes, copy.sizeBytes)
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.copy_running, percent), style = MaterialTheme.typography.bodyMedium)
            LinearProgressIndicator(progress = { percent / 100f }, modifier = Modifier.fillMaxWidth(), drawStopIndicator = {})
            Text(stringResource(R.string.copy_running_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onStop) { Text(stringResource(R.string.action_stop_copy)) }
        }
        return
    }
    val end = when (result.end) {
        CopyEnd.DONE -> stringResource(R.string.copy_done)
        CopyEnd.STOPPED -> stringResource(R.string.copy_stopped)
        CopyEnd.NO_SPACE -> stringResource(R.string.copy_no_space, formatBytesInText(copy.sizeBytes + SPACE_RESERVE_BYTES))
        CopyEnd.FAILED -> stringResource(R.string.copy_failed)
        CopyEnd.INTERRUPTED -> stringResource(R.string.copy_interrupted)
    }
    val half = when (result.half) {
        HalfFile.NONE -> null
        HalfFile.GONE -> stringResource(R.string.copy_half_gone)
        HalfFile.LEFT -> stringResource(R.string.copy_half_left)
    }
    Notice(listOfNotNull(end, half).joinToString(" "), if (result.end == CopyEnd.DONE) Tone.POSITIVE else Tone.CAUTION, modifier)
}
