package com.voleybolveveleybol.volleystat.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.RemovalFailure
import com.voleybolveveleybol.volleystat.UploadProgress
import com.voleybolveveleybol.volleystat.UploadRefusal
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.marksOpen
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.status
import com.voleybolveveleybol.volleystat.ui.components.DemoBanner
import com.voleybolveveleybol.volleystat.ui.components.Notice
import com.voleybolveveleybol.volleystat.ui.components.PrimaryButton
import com.voleybolveveleybol.volleystat.ui.components.ProgressRing
import com.voleybolveveleybol.volleystat.ui.components.SecondaryButton
import com.voleybolveveleybol.volleystat.ui.components.Stage
import com.voleybolveveleybol.volleystat.ui.components.StageList
import com.voleybolveveleybol.volleystat.ui.components.StageState
import com.voleybolveveleybol.volleystat.ui.components.Tone
import com.voleybolveveleybol.volleystat.ui.components.VsCard
import com.voleybolveveleybol.volleystat.ui.components.announced
import com.voleybolveveleybol.volleystat.ui.formatBytes
import com.voleybolveveleybol.volleystat.ui.formatBytesInText
import com.voleybolveveleybol.volleystat.ui.percentOf
import com.voleybolveveleybol.volleystat.ui.theme.Dimens

@Composable
fun ConfirmDialog(title: String, body: String, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        // Large text on a small phone: the body scrolls, so the user reads all of it before the answer.
        text = { Text(body, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_give_up)) } },
    )
}

@Composable
private fun rejectReason(code: String?): String = stringResource(
    when (code) {
        "NOT_A_VIDEO" -> R.string.reject_not_a_video
        "VIDEO_CORRUPT" -> R.string.reject_corrupt
        "UNSUPPORTED_CODEC" -> R.string.reject_codec
        "VIDEO_DURATION_INVALID" -> R.string.reject_duration
        "PROBE_UNAVAILABLE" -> R.string.reject_probe_unavailable
        "PROBE_TIMEOUT" -> R.string.reject_probe_timeout
        else -> R.string.reject_unknown
    }
)

private fun warningText(code: String): Int? = when (code) {
    "LOW_RESOLUTION" -> R.string.warn_low_resolution
    "LOW_FRAME_RATE" -> R.string.warn_low_frame_rate
    "PORTRAIT_ORIENTATION" -> R.string.warn_portrait
    "VARIABLE_FRAME_RATE" -> R.string.warn_variable_frame_rate
    "CONTAINER_MISMATCH" -> R.string.warn_container_mismatch
    else -> null
}

/**
 * 07: one screen from the first uploaded byte to the report. The ring shows a number only when
 * that number was measured (bytes sent, or progress the analyzer reported); otherwise it spins
 * while work is running and stands still when nothing is.
 *
 * A match the server does not show to this account (403 NOT_A_MEMBER on the upload, the job or the
 * removal) offers one way only: [onRemoveFromPhone], which sends nothing to the server.
 *
 * A match the server no longer has, and one whose video this phone does not have and the server does not have whole, offer one way
 * too: the deletion.
 */
@Composable
fun StatusScreen(
    match: MatchRecord,
    upload: UploadProgress?,
    analysis: AnalysisUi,
    removalFailure: RemovalFailure?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRemove: () -> Unit,
    onRestartAnalysis: () -> Unit,
    onOpenReview: () -> Unit,
    onOpenReport: () -> Unit,
    onBack: () -> Unit,
    onRemoveFromPhone: () -> Unit = {},
    /** Opens the screen on which the user marks the rallies while watching. Null where the match can not open it. */
    onMark: (() -> Unit)? = null,
    /** The app has read the account's matches from the server, so every match of the account stands on the list of Maçlar. */
    listRead: Boolean = false,
) {
    val own = upload?.takeIf { it.matchId == match.localId }
    val check = match.check
    val uploading = own?.running == true
    val connectionLost = uploading && own?.connectionLost == true
    val busyElsewhere = upload?.running == true && own == null
    val total = match.video?.sizeBytes ?: 0
    val sent = when {
        check != null || own?.phase == UploadPhase.VERIFYING -> total
        uploading && own?.phase == UploadPhase.SENDING -> maxOf(own.doneBytes, match.session.sentBytes)
        else -> match.session.sentBytes
    }
    val deadEnd = own?.failure == UploadFailure.TOO_LARGE || own?.failure == UploadFailure.SOURCE_UNREADABLE
    val job = analysis.job?.takeIf { analysis.matchId == match.localId }
    val jobLoad = if (analysis.matchId == match.localId) analysis.jobLoad else JobLoad.LOADING
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    // The server answered NOT_A_MEMBER: it does not show this match to this account, and every call about it gets the same answer.
    // A match without a video on both sides has no other call whose answer could say so, and the mark of the lists speaks for it.
    val noAccess = own?.refusal == UploadRefusal.NoAccess || jobLoad == JobLoad.NO_ACCESS || removalFailure == RemovalFailure.NO_ACCESS ||
        (match.noAccess && match.video == null && check == null)
    val gone = !noAccess && match.status == MatchStatus.GONE
    // Nothing goes on here: the server has nothing to show, and this phone has nothing to send.
    val ended = gone || (!noAccess && match.video == null && check == null)
    var confirmPhoneRemoval by rememberSaveable { mutableStateOf(false) }
    // The way out of an analysis that found nothing: the user makes the list. Where the server takes no rally there is none.
    val markInstead = onMark?.takeIf { check != null && !noAccess && !gone && job?.state == AnalysisSummary.FAILED && job.offersMarking }
    val markLabel = markLabel(match)
    // A person is making the list of this match, and it is not known to be whole. No headline calls the match ready for that long.
    val goesOn = job?.byHand == true && match.copy(analysis = job.summary).marksOpen
    val marks = match.marking
    val markOn = onMark?.takeIf {
        when {
            noAccess || gone || check == null -> false
            // A list that a person makes is often not complete when they leave. They go on from here. On any other list a rally that
            // the server refused, or one without an end, waits for them on the marking screen and nowhere else.
            job != null -> job.offersMarking && (job.byHand || (job.summary.hasList && (marks?.refused?.isNotEmpty() == true || marks?.openServeMs != null)))
            // The phone keeps the list it has read, so the marking screen needs no answer of the server.
            else -> jobLoad == JobLoad.UNREACHABLE && marks?.jobId != null
        }
    }
    // The analysis found nothing in this file. It runs in the same way again, so trying again is not the main button then.
    val markFirst = job?.failureCode == "NO_RALLIES_FOUND"

    // ----- What the ring and the headline say -----
    val headline: String
    val detail: String?
    var fraction: Float? = null
    var spinning = false
    var ringIcon = R.drawable.ic_sports_volleyball_filled
    var ringText: String? = null
    when {
        // No detail line: the notice below says what the server answered and what the user can do.
        noAccess -> {
            headline = stringResource(R.string.match_no_access_title)
            detail = null
            fraction = 0f
            ringIcon = R.drawable.ic_lock
        }
        gone -> {
            headline = stringResource(R.string.match_gone_title)
            detail = stringResource(R.string.match_gone_body)
            fraction = 0f
            ringIcon = R.drawable.ic_error
        }
        check == null && match.video == null -> {
            headline = stringResource(if (match.session.uploadId != null) R.string.upload_unfinished_title else R.string.server_video_absent_title)
            detail = stringResource(R.string.no_phone_video_body)
            fraction = 0f
            ringIcon = R.drawable.ic_upload
        }
        // The app does not know why it gets no answer, so it names no cause. The ring keeps what the server already has.
        check == null && connectionLost -> {
            headline = stringResource(R.string.upload_connection_lost)
            // The display goes dark after a long wait, and the person then finds the app asleep.
            detail = stringResource(R.string.upload_connection_lost_body) + if (own?.waitingLong == true) " " + stringResource(R.string.upload_connection_lost_long) else ""
            fraction = percentOf(sent, total) / 100f
            ringText = stringResource(R.string.percent, percentOf(sent, total))
            ringIcon = R.drawable.ic_wifi_off
        }
        check == null && uploading -> {
            headline = stringResource(when (own?.phase) {
                UploadPhase.HASHING -> R.string.phase_hashing
                UploadPhase.SENDING -> R.string.phase_sending
                UploadPhase.VERIFYING -> R.string.phase_verifying
                else -> R.string.phase_connecting
            })
            detail = stringResource(R.string.upload_keep_open)
            when (own?.phase) {
                UploadPhase.SENDING -> { fraction = percentOf(sent, total) / 100f; ringText = stringResource(R.string.percent, percentOf(sent, total)) }
                UploadPhase.HASHING -> { fraction = percentOf(own.doneBytes, own.totalBytes) / 100f; ringText = stringResource(R.string.percent, percentOf(own.doneBytes, own.totalBytes)) }
                else -> spinning = true
            }
        }
        check == null -> {
            headline = stringResource(when {
                own?.failure != null -> R.string.upload_stopped
                own?.pausedByUser == true -> R.string.upload_paused
                else -> R.string.upload_waiting
            })
            detail = stringResource(R.string.upload_amount, formatBytes(sent), formatBytes(total))
            fraction = percentOf(sent, total) / 100f
            ringText = stringResource(R.string.percent, percentOf(sent, total))
            ringIcon = R.drawable.ic_upload
        }
        check.status != VideoCheck.READY -> {
            headline = stringResource(if (check.status == VideoCheck.QUARANTINED) R.string.stage_check_rejected else R.string.stage_check_unverified)
            detail = rejectReason(check.rejectCode)
            fraction = 0f
            ringIcon = R.drawable.ic_error
        }
        jobLoad == JobLoad.NO_ANALYZER -> {
            headline = stringResource(R.string.analysis_none_title)
            detail = stringResource(R.string.analysis_none_body)
            fraction = 0f
            ringIcon = R.drawable.ic_hourglass_empty
        }
        jobLoad == JobLoad.VIDEO_MISSING -> {
            headline = stringResource(R.string.analysis_video_missing_title)
            detail = stringResource(R.string.analysis_video_missing_body)
            fraction = 0f
            ringIcon = R.drawable.ic_error
        }
        jobLoad == JobLoad.UNREACHABLE -> {
            headline = stringResource(R.string.analysis_unreachable)
            detail = null
            fraction = 0f
            ringIcon = R.drawable.ic_wifi_off
        }
        job == null -> {
            headline = stringResource(R.string.stage_check_ok)
            detail = null
            spinning = jobLoad == JobLoad.LOADING
            if (!spinning) fraction = 0f
        }
        job.state == AnalysisSummary.QUEUED -> {
            headline = stringResource(R.string.analysis_queued)
            detail = stringResource(R.string.analysis_processing_body)
            fraction = 0f
            ringIcon = R.drawable.ic_schedule
        }
        job.state == AnalysisSummary.PROCESSING -> {
            headline = stringResource(R.string.analysis_processing)
            detail = stringResource(R.string.analysis_processing_body)
            if (job.progressDone != null && job.progressTotal != null && job.progressTotal > 0) {
                fraction = percentOf(job.progressDone, job.progressTotal) / 100f
                ringText = stringResource(R.string.percent, percentOf(job.progressDone, job.progressTotal))
            } else {
                spinning = true
            }
        }
        goesOn -> {
            headline = stringResource(R.string.status_marking)
            // Where the person has seen the end, the notice below says what is left.
            detail = if (markOn != null && marks?.finished != true) stringResource(R.string.analysis_marking_body, job.rallies, markLabel) else null
            fraction = 0f
            ringIcon = R.drawable.ic_sports_volleyball
        }
        job.state == AnalysisSummary.NEEDS_REVIEW -> {
            headline = stringResource(R.string.analysis_review_title)
            detail = stringResource(if (job.byHand) R.string.analysis_by_hand_body else R.string.analysis_review_body)
            fraction = if (job.reviewTotal > 0) (job.reviewTotal - job.reviewOpen) / job.reviewTotal.toFloat() else 0f
            ringIcon = R.drawable.ic_fact_check
            ringText = stringResource(R.string.review_position, job.reviewTotal - job.reviewOpen, job.reviewTotal)
        }
        job.state == AnalysisSummary.COMPLETE -> {
            headline = stringResource(R.string.analysis_complete_title)
            detail = null
            fraction = 1f
            ringIcon = R.drawable.ic_task_alt
        }
        // A cancelled job did not fail: nothing went wrong with the video or the analyzer.
        job.state == AnalysisSummary.CANCELLED -> {
            headline = stringResource(R.string.analysis_cancelled_title)
            detail = stringResource(R.string.analysis_cancelled_body)
            fraction = 0f
            ringIcon = R.drawable.ic_hourglass_empty
        }
        else -> {
            headline = stringResource(R.string.analysis_failed_title)
            // Plain sentences only: the server's codes are for its log, not for the screen.
            detail = stringResource(when (job.failureCode) {
                "NO_RALLIES_FOUND" -> R.string.analysis_failed_no_rallies
                "VIDEO_UNREADABLE" -> R.string.analysis_failed_unreadable
                "JOB_TIMEOUT" -> R.string.analysis_failed_timeout
                "ANALYZER_ERROR" -> R.string.analysis_failed_analyzer
                else -> R.string.analysis_failed_other
            })
            fraction = 0f
            ringIcon = R.drawable.ic_error
        }
    }

    FlowScaffold(
        title = stringResource(R.string.status_title), onBack = onBack,
        topActions = {
            // Without access the server would refuse the deletion, so the icon removes the match from this phone only.
            IconButton(onClick = { if (noAccess) confirmPhoneRemoval = true else confirmRemove = true }) {
                Icon(painterResource(R.drawable.ic_delete), contentDescription = stringResource(if (noAccess) R.string.action_remove_from_phone else R.string.action_delete_match))
            }
        },
        actions = {
            when {
                noAccess -> PrimaryButton(stringResource(R.string.action_remove_from_phone), { confirmPhoneRemoval = true })
                ended -> PrimaryButton(stringResource(R.string.action_delete_match), { confirmRemove = true })
                check == null && uploading -> SecondaryButton(stringResource(R.string.action_pause), onPause, enabled = own?.pausedByUser != true)
                check == null && deadEnd -> Unit
                check == null -> PrimaryButton(
                    // An upload the server no longer has does not go on. It starts over.
                    stringResource(if (match.gone || own?.failure == UploadFailure.SERVER_REFUSED || own?.failure == UploadFailure.CHECKSUM_KEEPS_FAILING) R.string.action_retry else R.string.action_resume),
                    onResume, enabled = !busyElsewhere,
                )
                goesOn && markOn != null -> {
                    PrimaryButton(markLabel, markOn, icon = R.drawable.ic_sports_volleyball)
                    if (job?.state == AnalysisSummary.NEEDS_REVIEW) SecondaryButton(stringResource(R.string.action_start_review), onOpenReview, icon = R.drawable.ic_fact_check)
                    SecondaryButton(stringResource(R.string.action_open_report), onOpenReport)
                }
                job?.state == AnalysisSummary.NEEDS_REVIEW -> {
                    PrimaryButton(stringResource(R.string.action_start_review), onOpenReview, icon = R.drawable.ic_fact_check)
                    SecondaryButton(stringResource(R.string.action_open_report), onOpenReport)
                    if (markOn != null) SecondaryButton(markLabel, markOn, icon = R.drawable.ic_sports_volleyball)
                }
                job?.state == AnalysisSummary.COMPLETE -> {
                    PrimaryButton(stringResource(R.string.action_open_report), onOpenReport, icon = R.drawable.ic_bar_chart)
                    if (markOn != null) SecondaryButton(markLabel, markOn, icon = R.drawable.ic_sports_volleyball)
                }
                markInstead != null && markFirst -> {
                    PrimaryButton(markLabel, markInstead, icon = R.drawable.ic_sports_volleyball)
                    SecondaryButton(stringResource(R.string.action_retry), onRestartAnalysis)
                }
                markInstead != null -> {
                    PrimaryButton(stringResource(R.string.action_retry), onRestartAnalysis)
                    SecondaryButton(markLabel, markInstead, icon = R.drawable.ic_sports_volleyball)
                }
                job?.state == AnalysisSummary.FAILED || job?.state == AnalysisSummary.CANCELLED || jobLoad == JobLoad.UNREACHABLE ||
                    (jobLoad == JobLoad.NO_JOB && check.status == VideoCheck.READY) -> {
                    PrimaryButton(stringResource(if (jobLoad == JobLoad.NO_JOB) R.string.action_start_analysis else R.string.action_retry), onRestartAnalysis)
                    if (markOn != null) SecondaryButton(markLabel, markOn, icon = R.drawable.ic_sports_volleyball)
                }
                else -> Unit
            }
            if (check == null && !noAccess && !ended) {
                TextButton(onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.touchTarget)) {
                    Text(stringResource(R.string.action_cancel_upload), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
                }
            }
        },
    ) {
        if (job?.mock == true) DemoBanner()
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProgressRing(fraction, spinning = spinning) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(ringIcon), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp))
                    if (ringText != null) Text(ringText, style = MaterialTheme.typography.headlineMedium)
                }
            }
            // The loss comes by itself while nobody touches the phone, so a screen reader says it.
            Text(headline, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = if (check == null && connectionLost && !noAccess) Modifier.announced() else Modifier)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Text(match.title, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        if (!noAccess) MarksNotice(marks, analysis.takeIf { it.matchId == match.localId }, gone = gone)
        // Two buttons, and each does something else with the same video. The main one is named first.
        if (markInstead != null) {
            val mark = stringResource(R.string.analysis_failed_mark_help, markLabel)
            val retry = stringResource(R.string.analysis_failed_retry_help, stringResource(R.string.action_retry))
            Notice(if (markFirst) "$mark $retry" else "$retry $mark", Tone.NEUTRAL)
        }

        // Without access the server's part of the upload belongs to a record this account can not see, so the screen names no bytes it holds.
        if (noAccess) {
            Notice(stringResource(R.string.match_no_access), Tone.CAUTION)
            MarksNotice(marks, null, noAccess = true)
        }
        // The mark outlives the refusal it came with, for the next start of the app too.
        if (match.gone && !ended && !uploading && own?.refusal != UploadRefusal.UploadGone) Notice(stringResource(R.string.upload_gone), Tone.CAUTION)
        // Once the server has the video, how its upload stopped before is of no use to anybody.
        own?.failure?.takeUnless { noAccess || check != null }?.let { failure ->
            val what = when (failure) {
                UploadFailure.SERVER_UNREACHABLE -> stringResource(R.string.upload_error_unreachable)
                UploadFailure.TOO_LARGE -> stringResource(R.string.upload_error_too_large)
                UploadFailure.SOURCE_UNREADABLE -> stringResource(R.string.upload_error_source)
                // The server's limits are worded with the server's own numbers; a refusal without them keeps the general text.
                UploadFailure.SERVER_REFUSED -> when (val refusal = own.refusal) {
                    is UploadRefusal.PersonalQuota -> stringResource(R.string.upload_quota_personal, formatBytesInText(refusal.usedBytes), formatBytesInText(refusal.limitBytes))
                    is UploadRefusal.ServerQuota -> stringResource(R.string.upload_quota_server, formatBytesInText(refusal.limitBytes))
                    is UploadRefusal.StorageFull -> stringResource(R.string.upload_storage_full, formatBytesInText(refusal.floorBytes))
                    // The rule's own text: the answer's numbers name the space the account holds, so the text names none.
                    // It names the list of Maçlar as the way out only when that list has the other match.
                    UploadRefusal.OneUnfinished -> stringResource(if (listRead) R.string.upload_one_unfinished_listed else R.string.upload_one_unfinished)
                    UploadRefusal.UploadGone -> stringResource(R.string.upload_gone)
                    UploadRefusal.NoAccess, null -> stringResource(R.string.upload_error_refused)
                }
                UploadFailure.CHECKSUM_KEEPS_FAILING -> stringResource(R.string.upload_error_checksum)
            }
            // What happened, what the server kept, and (in the buttons below) the one way forward.
            val kept = if (!deadEnd && match.session.sentBytes > 0) " " + stringResource(R.string.upload_kept, formatBytesInText(match.session.sentBytes)) else ""
            val next = if (deadEnd) " " + stringResource(R.string.upload_blocked) else ""
            Notice(what + kept + next, if (deadEnd) Tone.NEGATIVE else Tone.CAUTION)
        }
        // Without access this match has no upload to start, so the other upload holds nothing up.
        if (busyElsewhere && !noAccess && !ended) Notice(stringResource(R.string.upload_busy), Tone.NEUTRAL)
        if (removalFailure != null && !noAccess) {
            Notice(
                stringResource(when (removalFailure) {
                    RemovalFailure.UNCONFIRMED -> R.string.removal_unconfirmed
                    RemovalFailure.VERIFYING -> R.string.removal_verifying
                    RemovalFailure.REFUSED -> R.string.removal_refused
                    // Shown above as the no-access state.
                    RemovalFailure.NO_ACCESS -> R.string.match_no_access
                }),
                if (removalFailure == RemovalFailure.VERIFYING) Tone.CAUTION else Tone.NEGATIVE,
            )
        }

        // The stages describe the server's work on a match; without access the server shows none of it, and here none goes on.
        if (!noAccess && !ended) VsCard {
            val fileOk = check?.status == VideoCheck.READY
            StageList(
                listOf(
                    Stage(
                        stringResource(R.string.stage_upload),
                        if (check != null) stringResource(R.string.stage_upload_done) else stringResource(R.string.upload_amount, formatBytes(sent), formatBytes(total)),
                        when {
                            check != null || own?.phase == UploadPhase.VERIFYING -> StageState.DONE
                            connectionLost -> StageState.CAUTION
                            uploading -> StageState.ACTIVE
                            own?.failure != null -> StageState.CAUTION
                            else -> StageState.WAITING
                        },
                    ),
                    Stage(
                        stringResource(R.string.stage_check),
                        when (check?.status) {
                            // Without a connection the app can not say what the server does now.
                            null -> if (own?.phase == UploadPhase.VERIFYING && !connectionLost) stringResource(R.string.phase_verifying) else null
                            VideoCheck.READY -> stringResource(R.string.stage_check_ok)
                            VideoCheck.QUARANTINED -> stringResource(R.string.stage_check_rejected)
                            else -> stringResource(R.string.stage_check_unverified)
                        },
                        when (check?.status) {
                            null -> when {
                                !uploading || own?.phase != UploadPhase.VERIFYING -> StageState.WAITING
                                connectionLost -> StageState.CAUTION
                                else -> StageState.ACTIVE
                            }
                            VideoCheck.READY -> StageState.DONE
                            VideoCheck.QUARANTINED -> StageState.FAILED
                            else -> StageState.CAUTION
                        },
                    ),
                    Stage(
                        stringResource(R.string.stage_rallies),
                        when {
                            !fileOk -> null
                            jobLoad == JobLoad.NO_ANALYZER -> stringResource(R.string.analysis_none_title)
                            job?.state == AnalysisSummary.QUEUED -> stringResource(R.string.stage_queue_waiting)
                            job?.state == AnalysisSummary.PROCESSING -> stringResource(R.string.stage_rallies_running)
                            job?.byHand == true -> stringResource(R.string.stage_rallies_by_hand, job.rallies)
                            job?.state == AnalysisSummary.NEEDS_REVIEW || job?.state == AnalysisSummary.COMPLETE -> stringResource(R.string.stage_rallies_done, job.proposed ?: job.rallies)
                            else -> null
                        },
                        when {
                            !fileOk -> StageState.WAITING
                            jobLoad == JobLoad.NO_ANALYZER -> StageState.NOT_YET
                            job?.state == AnalysisSummary.PROCESSING -> StageState.ACTIVE
                            goesOn -> StageState.CAUTION
                            job?.state == AnalysisSummary.NEEDS_REVIEW || job?.state == AnalysisSummary.COMPLETE -> StageState.DONE
                            job?.state == AnalysisSummary.FAILED -> StageState.FAILED
                            else -> StageState.WAITING
                        },
                    ),
                    Stage(
                        stringResource(R.string.stage_review),
                        when (job?.state) {
                            AnalysisSummary.NEEDS_REVIEW -> stringResource(R.string.stage_review_open, job.reviewOpen)
                            // The rallies so far have their winners. The rest of the match has not been asked about.
                            AnalysisSummary.COMPLETE -> if (goesOn) null else stringResource(R.string.stage_review_done)
                            else -> null
                        },
                        when (job?.state) {
                            AnalysisSummary.NEEDS_REVIEW -> StageState.CAUTION
                            AnalysisSummary.COMPLETE -> if (goesOn) StageState.WAITING else StageState.DONE
                            else -> StageState.WAITING
                        },
                    ),
                    Stage(stringResource(R.string.stage_report), null, if (job?.state == AnalysisSummary.COMPLETE && !goesOn) StageState.DONE else StageState.WAITING),
                )
            )
        }
        if (!noAccess && !gone) check?.warnings?.mapNotNull(::warningText)?.forEach { Notice(stringResource(it), Tone.CAUTION) }
    }

    if (confirmPhoneRemoval) {
        // The dialog covers the notice, and its button is the one that takes the marks along.
        val waiting = marks?.waiting ?: 0
        val body = stringResource(if (match.video != null) R.string.remove_from_phone_body else R.string.remove_from_phone_body_no_video) + if (waiting > 0) " " + stringResource(R.string.mark_only_here_no_access, waiting) else ""
        ConfirmDialog(
            stringResource(R.string.remove_from_phone_title), body, stringResource(R.string.action_remove_from_phone),
            onConfirm = { confirmPhoneRemoval = false; onRemoveFromPhone() }, onDismiss = { confirmPhoneRemoval = false },
        )
    }
    if (confirmRemove && !noAccess) {
        // Everything but an upload that this phone can go on with is a deletion.
        val uploaded = check != null || ended
        ConfirmDialog(
            stringResource(if (uploaded) R.string.delete_title else R.string.cancel_title),
            stringResource(when {
                gone -> if (match.video != null) R.string.delete_body_local else R.string.delete_body_record
                match.video == null -> if (check != null) R.string.delete_body_no_phone_video else R.string.delete_body_server_rest
                uploaded -> R.string.delete_body_uploaded
                match.session.uploadId != null -> R.string.cancel_body
                else -> R.string.delete_body_local
            }),
            stringResource(if (uploaded) R.string.action_delete else R.string.cancel_confirm),
            onConfirm = { confirmRemove = false; onRemove() }, onDismiss = { confirmRemove = false },
        )
    }
}
