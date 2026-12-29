package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import java.io.IOException
import java.io.InputStream
import java.net.MalformedURLException
import java.security.MessageDigest
import java.util.UUID

/** The bytes of the chosen video. [open] must return a fresh stream positioned at byte 0. */
class VideoBytes(val sizeBytes: Long, val open: () -> InputStream)

enum class UploadPhase { CONNECTING, HASHING, SENDING, VERIFYING }

enum class UploadFailure { SERVER_UNREACHABLE, TOO_LARGE, SOURCE_UNREADABLE, SERVER_REFUSED, CHECKSUM_KEEPS_FAILING }

class UploadException(val failure: UploadFailure, val serverCode: String? = null, cause: Throwable? = null) : IOException(failure.name, cause)

class UploadCancelled : IOException("cancelled")

/** The time the engine waits on. A test counts the waits on a clock of its own instead of waiting them out. */
class WaitClock(val nowMs: () -> Long = { System.nanoTime() / 1_000_000 }, val sleep: (Long) -> Unit = Thread::sleep)

/**
 * Sends one video with the resumable protocol. The id of the match is chosen here and reported
 * through [onSession] before the first request; every later step is reported once the server
 * confirmed it. A later run with the saved session continues instead of creating a second
 * match or starting again from byte 0, unless the server closed the saved upload (it does so a day
 * after the last chunk): then the run opens a new upload of the same match and starts from byte 0.
 *
 * A lost connection ends no run. The engine tries again until the user pauses or removes the match, and it reads
 * the server's offset before it sends more ([Reconnect]). It never tries again on its own after a refusal; the
 * user does, with Yeniden Dene.
 */
class UploadEngine(private val api: ApiClient, private val clock: WaitClock = WaitClock()) {

    fun run(
        initial: UploadSession,
        match: MatchInfo,
        fileName: String,
        mimeType: String,
        bytes: VideoBytes,
        onSession: (UploadSession) -> Unit,
        onProgress: (UploadPhase, Long, Long) -> Unit,
        cancelled: () -> Boolean,
        /**
         * The connection to the server is lost, or an answer came again. The number says for how many milliseconds
         * no step went through, and is 0 once a step goes through.
         */
        onConnection: (lost: Boolean, sinceMs: Long) -> Unit = { _, _ -> },
    ): VideoCheck {
        fun checkCancelled() {
            if (cancelled()) throw UploadCancelled()
        }
        val reconnect = Reconnect(::checkCancelled, onConnection)
        var session = initial
        fun save(next: UploadSession) {
            // An offset the server moved back is no step forward.
            if (next != session && next.sentBytes >= session.sentBytes) reconnect.movedOn()
            session = next
            onSession(next)
        }

        // Ask the server first: a stopped server or an oversized file should fail in a
        // second, not after the whole file has been read for hashing. A server that gives no answer yet is waited
        // for here, and the file stays unread meanwhile.
        onProgress(UploadPhase.CONNECTING, 0, bytes.sizeBytes)
        val health = try {
            reconnect.untilAnswered { api.health() }
        } catch (error: UploadCancelled) {
            throw error
        } catch (error: ApiException) {
            // Whatever answers at this address, it is not the server. Nobody refused the upload. The server's own answer is one the
            // app can read in every version, so an unreadable one is another's here, in JSON too.
            if (error.answeredByAnother || error.code == "UNEXPECTED_ANSWER") throw UploadException(UploadFailure.SERVER_UNREACHABLE, error.code, error)
            throw UploadException(UploadFailure.SERVER_REFUSED, error.code, error)
        } catch (error: IOException) {
            throw UploadException(UploadFailure.SERVER_UNREACHABLE, cause = error)
        }
        reconnect.movedOn()
        if (bytes.sizeBytes <= 0) throw UploadException(UploadFailure.SOURCE_UNREADABLE)
        if (bytes.sizeBytes > health.maxVideoBytes) throw UploadException(UploadFailure.TOO_LARGE)

        try {
            if (session.sha256 == null) {
                save(session.copy(sha256 = hash(bytes, onProgress, ::checkCancelled)))
            }
            if (session.serverMatchId == null) {
                // The phone picks the id and saves it before the server hears of it. Whatever happens
                // to the first request, the phone can name the match: to create it again or to delete it.
                save(session.copy(serverMatchId = UUID.randomUUID().toString()))
            }

            var checksumRetries = 0
            var closedRounds = 0
            while (true) {
                checkCancelled()
                // Every round starts with the server's own word on what it holds, also the round after a lost connection:
                // the server may have stored a chunk, or finished the whole check, whose answer never came. The digest is
                // in the session by now, so no round reads the whole file a second time.
                reconnect.untilAnswered { openOrResume(session, match, fileName, mimeType, bytes.sizeBytes, ::save) }?.let { return it.result }
                try {
                    val offset = send(session.uploadId!!, session.sentBytes, bytes, onProgress, ::checkCancelled) { sent -> save(session.copy(sentBytes = sent)) }
                    onProgress(UploadPhase.VERIFYING, offset, bytes.sizeBytes)
                    return completeWhenReady(session.uploadId!!, ::checkCancelled)
                } catch (error: ApiException) {
                    when (error.code) {
                        // The server found different bytes than the phone hashed and dropped them all: send once
                        // more. It drops them at every mismatch, so the phone forgets them before it gives up too.
                        "UPLOAD_CHECKSUM_MISMATCH" -> {
                            save(session.copy(sentBytes = 0))
                            if (++checksumRetries > 1) throw UploadException(UploadFailure.CHECKSUM_KEEPS_FAILING, error.code, error)
                        }
                        // Bytes went missing on the server: go round again from its offset.
                        "UPLOAD_INCOMPLETE" -> save(session.copy(sentBytes = error.details.optLong("nextOffset", 0)))
                        // The server closed the upload after a day without a chunk (its sweep) while this run read
                        // its status: one more round finds it ABORTED and opens a new one from byte 0. A second
                        // closed upload in one run is a refusal, so the loop can not go on for ever.
                        "UPLOAD_CLOSED" -> if (++closedRounds > 1) throw error
                        else -> reconnect.waitAfter(error)
                    }
                } catch (error: IOException) {
                    reconnect.waitAfter(error)
                }
            }
        } catch (error: UploadException) {
            throw error
        } catch (error: UploadCancelled) {
            throw error
        } catch (error: ApiException) {
            throw UploadException(UploadFailure.SERVER_REFUSED, error.code, error)
        } catch (error: SourceException) {
            throw UploadException(UploadFailure.SOURCE_UNREADABLE, cause = error)
        } catch (error: IOException) {
            throw UploadException(UploadFailure.SERVER_UNREACHABLE, cause = error)
        }
    }

    private class Finished(val result: VideoCheck)
    private class SourceException(cause: Throwable?) : IOException(cause)

    /**
     * Decides after a failed step whether the run waits and goes on, and waits.
     *
     * - No answer came (no connection, a reset, a timeout): the run goes on until the user ends it. An answer that
     *   something else gave in the server's place is the same case ([ApiException.answeredByAnother]): a gateway that could
     *   not reach the server, or the login page of another network. This run heard the server before, so the address is right.
     * - Any other 5xx without the envelope: the server got the request and broke at it, a program fault or a server
     *   that somebody stopped by force. Every step can be repeated without harm, so the run tries a few times more.
     *   A fault that stays is one the user should hear of, and at the last step every try makes the server read the
     *   whole file again, so this does not go on for ever. A success the app can not read counts here too, and so does
     *   a stranger at the address before the server was heard once: the address itself can be wrong.
     * - Everything else is a refusal, a 507 STORAGE_FULL included, or a file the phone can not read. Waiting changes neither.
     *
     * A server that restarts during its check of the file drops the connection. The next round finds the upload
     * complete and asks for the check again: the new server lets go of the check the old one had begun.
     */
    private inner class Reconnect(private val checkCancelled: () -> Unit, private val onConnection: (Boolean, Long) -> Unit) {
        private var tries = 0
        private var faults = 0
        private var lostAtMs: Long? = null
        private var lost = false
        private var heard = false

        /** Runs [step] until the server answers it. */
        fun <T> untilAnswered(step: () -> T): T {
            while (true) {
                val answer = try {
                    step()
                } catch (error: IOException) {
                    waitAfter(error)
                    continue
                }
                if (lost) report(false)
                return answer
            }
        }

        /** Waits until the step that failed with [error] is worth another try, or throws [error] when no wait can help. */
        fun waitAfter(error: IOException) {
            when {
                lostConnection(error) -> {
                    checkCancelled()
                    if (lostAtMs == null) lostAtMs = clock.nowMs()
                    report(true)
                }
                error is ApiException && (error.withoutEnvelope || error.code == "UNEXPECTED_ANSWER") && faults < FAULT_TRIES -> {
                    faults++
                    // A broken answer is an answer: the connection is there again.
                    if (lost) report(false)
                }
                else -> throw error
            }
            pause(RETRY_WAITS_MS.getOrElse(tries) { RETRY_WAITS_MS.last() }, checkCancelled)
            tries++
        }

        /** A step went through: the next loss starts with the short waits again. */
        fun movedOn() {
            heard = true
            tries = 0
            faults = 0
            if (lostAtMs == null) return
            lostAtMs = null
            report(false)
        }

        private fun report(lost: Boolean) {
            this.lost = lost
            onConnection(lost, lostAtMs?.let { clock.nowMs() - it } ?: 0)
        }

        /** No answer of the API came, and one may come later. An address the phone can not even read never answers. */
        private fun lostConnection(error: IOException) = when (error) {
            // 502 to 504 say in so many words that a server stands behind them. A gateway that finds a chunk too large (413) finds it
            // so every time.
            is ApiException -> error.answeredByAnother && (error.status in 502..504 || (heard && error.status != 413))
            is UploadException, is UploadCancelled, is SourceException -> false
            is RequestNotSent -> error.cause !is MalformedURLException
            else -> true
        }
    }

    /** Sleeps in short steps, so that a pause, a removal or a logout never waits for the end of a long one. */
    private fun pause(ms: Long, checkCancelled: () -> Unit) {
        var left = ms
        while (left > 0) {
            checkCancelled()
            val step = minOf(left, WAIT_STEP_MS)
            clock.sleep(step)
            left -= step
        }
        checkCancelled()
    }

    /**
     * Creates the upload on the server or adopts the saved one. Returns the video if it already exists.
     *
     * An upload or a match the server had and no longer has was deleted with its match, most likely by the same person on another
     * phone. The API's own 404 then ends the run (UPLOAD_NOT_FOUND here, at a chunk and at the end, MATCH_NOT_FOUND for the match):
     * a run that opened both again would undo the deletion without a word.
     */
    private fun openOrResume(
        session: UploadSession,
        match: MatchInfo,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        save: (UploadSession) -> Unit,
    ): Finished? {
        val saved = session.uploadId
        if (saved != null) {
            val status = api.uploadStatus(saved)
            when (status.status) {
                "COMPLETED" -> return Finished(api.video(status.videoId!!))
                "UPLOADING", "FINALIZING" -> {
                    save(session.copy(sentBytes = status.nextOffset))
                    return null
                }
            }
        }
        // No usable upload on the server (first run, a refused one, or one the sweep closed). A closed upload
        // takes its offset with it: the server deleted those bytes, so the phone forgets them
        // before it asks for a new upload, and a refusal of that request names no bytes the server holds.
        if (saved != null) save(session.copy(uploadId = null, sentBytes = 0))
        // The server had the match when the last run ended. The next call would create it again if it is gone.
        else if (session.matchConfirmed) api.findMatch(session.serverMatchId!!)
        // The match comes first; the call changes nothing when the server already has it.
        api.putMatch(session.serverMatchId!!, match)
        val opened = session.copy(uploadId = null, sentBytes = 0, matchConfirmed = true)
        save(opened)
        val ticket = api.createUpload(opened.serverMatchId!!, fileName, sizeBytes, mimeType, opened.sha256!!)
        save(opened.copy(uploadId = ticket.uploadId, sentBytes = ticket.nextOffset))
        return null
    }

    private fun send(
        uploadId: String,
        startOffset: Long,
        bytes: VideoBytes,
        onProgress: (UploadPhase, Long, Long) -> Unit,
        checkCancelled: () -> Unit,
        onSent: (Long) -> Unit,
    ): Long {
        var offset = startOffset
        val buffer = ByteArray(CHUNK_BYTES)
        while (offset < bytes.sizeBytes) {
            var restart = false
            openAt(bytes, offset).use { input ->
                while (offset < bytes.sizeBytes && !restart) {
                    checkCancelled()
                    onProgress(UploadPhase.SENDING, offset, bytes.sizeBytes)
                    val wanted = minOf(buffer.size.toLong(), bytes.sizeBytes - offset).toInt()
                    val read = readFully(input, buffer, wanted)
                    if (read < wanted) throw SourceException(null)
                    try {
                        offset = api.putChunk(uploadId, offset, buffer, read)
                    } catch (error: ApiException) {
                        if (error.code != "OFFSET_MISMATCH") throw error
                        // The server is the source of truth for what it holds.
                        offset = error.details.getLong("expectedOffset")
                        restart = true
                    }
                    onSent(offset)
                }
            }
        }
        return offset
    }

    private fun completeWhenReady(uploadId: String, checkCancelled: () -> Unit): VideoCheck {
        repeat(FINALIZE_ATTEMPTS) {
            checkCancelled()
            try {
                return api.complete(uploadId)
            } catch (error: ApiException) {
                // Another request is still verifying this upload; its result will be the answer.
                if (error.code != "UPLOAD_FINALIZING") throw error
                pause(FINALIZE_WAIT_MS, checkCancelled)
            }
        }
        throw UploadException(UploadFailure.SERVER_REFUSED, "UPLOAD_FINALIZING")
    }

    private fun hash(bytes: VideoBytes, onProgress: (UploadPhase, Long, Long) -> Unit, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        var total = 0L
        openAt(bytes, 0).use { input ->
            while (true) {
                checkCancelled()
                onProgress(UploadPhase.HASHING, total, bytes.sizeBytes)
                val count = try {
                    input.read(buffer)
                } catch (error: IOException) {
                    throw SourceException(error)
                }
                if (count < 0) break
                digest.update(buffer, 0, count)
                total += count
            }
        }
        if (total != bytes.sizeBytes) throw SourceException(null)
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun openAt(bytes: VideoBytes, offset: Long): InputStream {
        val input = try {
            bytes.open()
        } catch (error: Exception) {
            throw SourceException(error)
        }
        try {
            var skipped = 0L
            while (skipped < offset) {
                val step = input.skip(offset - skipped)
                if (step <= 0) {
                    if (input.read() < 0) throw SourceException(null)
                    skipped += 1
                } else {
                    skipped += step
                }
            }
        } catch (error: IOException) {
            input.close()
            throw if (error is SourceException) error else SourceException(error)
        }
        return input
    }

    private fun readFully(input: InputStream, buffer: ByteArray, wanted: Int): Int {
        var filled = 0
        while (filled < wanted) {
            val count = try {
                input.read(buffer, filled, wanted - filled)
            } catch (error: IOException) {
                throw SourceException(error)
            }
            if (count < 0) break
            filled += count
        }
        return filled
    }

    private companion object {
        const val CHUNK_BYTES = 4 * 1024 * 1024

        /**
         * 20 minutes. A check whose answer the phone lost goes on in the server, and the server lets another request
         * take it over after 15 minutes. So the check has an end within this time, whatever became of the first request.
         */
        const val FINALIZE_ATTEMPTS = 600
        const val FINALIZE_WAIT_MS = 2_000L

        /** The waits after a lost connection. The last one repeats. A short gap costs seconds, and a long one little battery. */
        val RETRY_WAITS_MS = longArrayOf(2_000, 5_000, 15_000, 30_000, 60_000)

        /** How often a run repeats a step at which the server broke, before it tells the user. */
        const val FAULT_TRIES = 3
        const val WAIT_STEP_MS = 250L
    }
}
