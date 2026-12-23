package androidx.camera.video

import android.net.Uri

/**
 * What the recorder tells the app while a camera without a picture stands in for a real one. The recording is the recorder's own, and
 * its words go to the listener the app gave it. The file stands in CameraX's package, because only that package may write them.
 */
private val VideoCapture<Recorder>.record: Recorder.RecordingRecord get() = output.run { mActiveRecordingRecord ?: mPendingRecordingRecord } ?: error("nothing is recorded")

/** The size at which the app told the recorder to end the file. */
val VideoCapture<Recorder>.sizeLimit: Long get() = record.outputOptions.fileSizeLimit

/** The recorder has written [bytes] in [recordedMs]. */
fun VideoCapture<Recorder>.reports(recordedMs: Long, bytes: Long) =
    record.run { updateVideoRecordEvent(VideoRecordEvent.status(outputOptions, stats(recordedMs, bytes))) }

/** The recorder pauses. The counts stand still from here on. */
fun VideoCapture<Recorder>.pauses(recordedMs: Long, bytes: Long) =
    record.run { updateVideoRecordEvent(VideoRecordEvent.pause(outputOptions, stats(recordedMs, bytes))) }

/** The recorder ended the file by itself, with one of CameraX's error numbers. */
fun VideoCapture<Recorder>.ends(error: Int) =
    record.run { updateVideoRecordEvent(VideoRecordEvent.finalizeWithError(outputOptions, stats(0, 0), OutputResults.of(Uri.EMPTY), error, null)) }

private fun stats(recordedMs: Long, bytes: Long) = RecordingStats.of(recordedMs * 1_000_000, bytes, AudioStats.of(AudioStats.AUDIO_STATE_DISABLED, null, AudioStats.AUDIO_AMPLITUDE_NONE, 0))
