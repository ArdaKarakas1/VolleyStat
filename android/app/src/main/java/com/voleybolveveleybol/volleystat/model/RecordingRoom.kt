package com.voleybolveveleybol.volleystat.model

import kotlin.math.roundToLong

/**
 * The bit rate the app asks its recorder for, in bits per second. The app records no sound, so this is the whole file:
 * 4 GiB x 8 bits / 5,000,000 is about 6,870 seconds, or 114 minutes. The recorder's own choice for Full HD follows the phone's maker
 * and would fill 4 GiB in well under an hour on a phone that names 17,000,000. This is arithmetic: nobody has measured a real
 * recording. The number is a request, and the encoder may exceed it. The screen therefore counts the bytes that arrive.
 */
const val TARGET_VIDEO_BIT_RATE = 5_000_000

/**
 * The size limit of the app's own recordings, 64 MiB under what the server takes. The recorder counts the pictures and not the
 * table of contents the file gets at its end, and a file one byte too large is a lost match.
 */
const val MAX_RECORDING_BYTES: Long = MAX_VIDEO_BYTES - 64L * 1024 * 1024

/** What the phone keeps for itself. CameraX ends a recording when 50 MiB are left, and other apps write to the same space. */
const val SPACE_RESERVE_BYTES = 300_000_000L

/** CameraX ends a recording at 95 percent of the limit it gets, so that the end of the file still fits. */
internal fun stopBytes(maxBytes: Long): Long = (maxBytes * 0.95).roundToLong()

/** What ends the recording first: the size of the file or the space on the phone. */
enum class RoomLimit { SIZE, SPACE }

/** About how many minutes fit, and what ends them. [short]: a match may not fit any more, so the screen warns. */
data class RecordingRoom(val minutes: Int, val limit: RoomLimit, val short: Boolean) {
    /** The estimate moves with the picture. Steps of five minutes keep it calm until the end is near, and they never round up. */
    val roundMinutes: Int get() = if (minutes < WARNING_MINUTES) minutes else minutes / 5 * 5
}

private const val WARNING_MINUTES = 20
/** A recording shorter than this can miss the end of a match. */
private const val MATCH_MINUTES = 90
private const val MINUTE_MS = 60_000L

/**
 * How fast the running recording grows, from the recorder's own counts. Its time stands still in a pause, and so do its bytes.
 * The faster of two rates counts: the whole recording, and about its last minute. A picture that gets busier shows within a minute,
 * and one calm minute promises nothing.
 */
data class RecordingMeter(val latest: Mark = Mark(0, 0), private val marks: List<Mark> = listOf(Mark(0, 0))) {
    data class Mark(val recordedMs: Long, val bytes: Long)

    fun read(recordedMs: Long, bytes: Long): RecordingMeter {
        val now = Mark(recordedMs, bytes)
        val kept = if (recordedMs - marks.last().recordedMs < MARK_EVERY_MS) marks else marks.filter { recordedMs - it.recordedMs <= WINDOW_MS } + now
        return RecordingMeter(now, kept)
    }

    /** Null until enough was measured to say something about a whole match. */
    val bytesPerMs: Double?
        get() {
            if (latest.recordedMs < ENOUGH_MS || latest.bytes <= 0) return null
            val first = marks.first()
            val lately = if (latest.recordedMs > first.recordedMs) (latest.bytes - first.bytes).toDouble() / (latest.recordedMs - first.recordedMs) else 0.0
            return maxOf(latest.bytes.toDouble() / latest.recordedMs, lately)
        }

    private companion object {
        const val ENOUGH_MS = 30_000L
        const val MARK_EVERY_MS = 5_000L
        const val WINDOW_MS = 60_000L
    }
}

/** Before a recording: what fits when the recorder keeps to the target rate. [freeBytes] is null when the phone does not tell it. */
fun roomAhead(freeBytes: Long?, maxBytes: Long = MAX_RECORDING_BYTES): RecordingRoom {
    val (minutes, limit) = minutes(stopBytes(maxBytes), freeBytes, TARGET_VIDEO_BIT_RATE / 8.0 / 1000)
    return RecordingRoom(minutes, limit, short = minutes < MATCH_MINUTES)
}

/**
 * While recording: what still fits at the measured rate. Null until [meter] knows one. The warning comes near the end, and at once
 * when the whole recording would end up too short for a match.
 */
fun roomLeft(meter: RecordingMeter, freeBytes: Long?, maxBytes: Long = MAX_RECORDING_BYTES): RecordingRoom? {
    val rate = meter.bytesPerMs ?: return null
    val (minutes, limit) = minutes(stopBytes(maxBytes) - meter.latest.bytes, freeBytes, rate)
    return RecordingRoom(minutes, limit, short = minutes <= WARNING_MINUTES || meter.latest.recordedMs / MINUTE_MS + minutes < MATCH_MINUTES)
}

private fun minutes(sizeLeft: Long, freeBytes: Long?, bytesPerMs: Double): Pair<Int, RoomLimit> {
    val spaceLeft = freeBytes?.minus(SPACE_RESERVE_BYTES)
    val limit = if (spaceLeft != null && spaceLeft < sizeLeft) RoomLimit.SPACE else RoomLimit.SIZE
    val bytes = if (limit == RoomLimit.SPACE) spaceLeft!! else sizeLeft
    return (bytes.coerceAtLeast(0) / bytesPerMs / MINUTE_MS).toInt() to limit
}
