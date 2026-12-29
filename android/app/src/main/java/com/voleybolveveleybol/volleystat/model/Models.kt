package com.voleybolveveleybol.volleystat.model

enum class VideoSource { CAMERA, GALLERY }

/**
 * What the phone itself could read from the chosen file. A null field was not readable;
 * it is never replaced by a zero or a guess.
 */
data class LocalVideo(
    /** File path for a camera recording, content URI for a gallery pick. */
    val location: String,
    val source: VideoSource,
    val fileName: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val durationMs: Long?,
    val width: Int?,
    val height: Int?,
    val thumbnailPath: String?,
    /** Set on a recording of the app's own camera that the person did not end. The rest of the match may be missing from it. */
    val earlyEnd: EarlyEnd? = null,
)

/** Why a recording ended before the person ended it, as far as the app knows. [UNKNOWN] is every end nobody named: a call, the power button, another app, a camera error. */
enum class EarlyEnd { SPACE, SIZE_LIMIT, UNKNOWN }

/** Result of the server-side file check. It describes the file, not what the video shows. */
data class VideoCheck(
    val videoId: String,
    val status: String,
    val rejectCode: String?,
    val width: Int?,
    val height: Int?,
    val fps: Double?,
    val durationMs: Long?,
    val codec: String?,
    val warnings: List<String>,
    /** The size of the file on the server, for a match without a video on this phone. Null for a check from before the app kept it. */
    val sizeBytes: Long? = null,
) {
    companion object {
        const val READY = "READY"
        const val QUARANTINED = "QUARANTINED"
        const val STORED_UNVALIDATED = "STORED_UNVALIDATED"
    }
}

/** Everything needed to continue an upload after the app was closed. */
data class UploadSession(
    val sha256: String? = null,
    val serverMatchId: String? = null,
    val uploadId: String? = null,
    val sentBytes: Long = 0,
    /**
     * The server has answered that it holds [serverMatchId]. The phone picks that id and saves it before its first request, so the
     * id alone says nothing about the server.
     */
    val matchConfirmed: Boolean = false,
)

/** Only a label. The app and the server never treat a match as an official record. */
enum class MatchKind { TRAINING, OFFICIAL }

data class Player(val id: String, val name: String, val jersey: Int?)

/** A team the user saved on this phone. Player names never leave the phone. */
data class Team(val id: String, val name: String, val players: List<Player> = emptyList())

/** The last analysis job state the app saw, kept so lists can show it without a network call. */
data class AnalysisSummary(
    val jobId: String,
    val state: String,
    val mock: Boolean,
    val reviewOpen: Int,
    val reviewTotal: Int,
    val failureCode: String? = null,
    /** The user declared the rally list complete, and nothing changed it since. */
    val listConfirmed: Boolean = false,
) {
    /** The job holds a rally list. */
    val hasList get() = state == NEEDS_REVIEW || state == COMPLETE

    /** A run that ends with rallies has no failure, so a failure beside a list says that a person made the whole list (ADR-0124). */
    val byHand get() = hasList && failureCode != null

    companion object {
        const val QUEUED = "QUEUED"
        const val PROCESSING = "PROCESSING"
        const val NEEDS_REVIEW = "NEEDS_REVIEW"
        const val COMPLETE = "COMPLETE"
        const val FAILED = "FAILED"
        const val CANCELLED = "CANCELLED"
    }
}

/**
 * The rule the user chose for a match: how many sets win it, how many points end a set and how many
 * end the deciding set. The server counts the sets with it; the phone counts nothing (ADR-0115).
 */
data class MatchRules(val setsToWin: Int = 3, val setTarget: Int = 25, val decidingSetTarget: Int = 15) {
    /** The deciding set: set 3 of a best of three, set 5 of a best of five. */
    val decidingSetNumber: Int get() = 2 * setsToWin - 1

    /** True for a rule the app offers, which is exactly what the server accepts. */
    val isOffered: Boolean get() = setsToWin in SETS_TO_WIN && setTarget in TARGETS && decidingSetTarget in TARGETS

    companion object {
        val FIVB = MatchRules()
        val SETS_TO_WIN = listOf(2, 3)
        val TARGETS = listOf(25, 21, 15)
    }
}

data class MatchRecord(
    val localId: String,
    val homeTeam: String,
    val awayTeam: String,
    val createdAtMs: Long,
    /**
     * The video as this phone has it. Null for a match the phone knows from the server's list alone: such a record is a copy of the
     * server's match, and its [localId] is the server's id (ADR-0126).
     */
    val video: LocalVideo?,
    val name: String? = null,
    /** ISO date (YYYY-MM-DD). */
    val playedOn: String? = null,
    val venue: String? = null,
    val kind: MatchKind = MatchKind.TRAINING,
    val homeTeamId: String? = null,
    val awayTeamId: String? = null,
    val session: UploadSession = UploadSession(),
    val check: VideoCheck? = null,
    val checkedAtMs: Long? = null,
    val analysis: AnalysisSummary? = null,
    /** Sent with the request that creates the match on the server, and only there. Screens show the rule the server answers with. */
    val rules: MatchRules = MatchRules.FIVB,
    /**
     * The server's last answer about this match was 403 NOT_A_MEMBER: it does not show the match to this account. Its next
     * answer that shows the match clears the mark. While it stands, the lists show the refusal and not the analysis state
     * remembered before it.
     */
    val noAccess: Boolean = false,
    /**
     * The server has answered that it no longer holds the match, or the upload of its video, which another phone of the account can
     * delete. The app does not make it again by itself: only a tap of the person does, and an answer that shows the match clears the mark.
     */
    val gone: Boolean = false,
    /** The rallies a person marks while watching this match, as far as the server does not have them, and where they stopped. */
    val marking: Marking? = null,
) {
    val title: String get() = name?.takeIf { it.isNotBlank() } ?: "$homeTeam - $awayTeam"

    /** The server once held this match. An id that no answer has confirmed can be one the server never heard of. */
    val onServer: Boolean get() = session.serverMatchId != null && (session.matchConfirmed || session.uploadId != null || check != null)

    /** What becomes of the record when the server says that the match or its upload is gone. No byte of the video is there any more. */
    fun lost() = copy(gone = true, noAccess = false, session = session.copy(uploadId = null, sentBytes = 0, matchConfirmed = false))
}

/** Where a match stands, from the least to the most advanced step. NO_ACCESS and GONE stand before every step. */
enum class MatchStatus {
    /** The server does not show the match to this account (MatchRecord.noAccess). */
    NO_ACCESS,
    /** The server no longer holds the match (MatchRecord.gone), and this phone has nothing to send again. */
    GONE,
    /** An upload has begun, and this phone does not have the video. */
    UPLOAD_UNFINISHED,
    /** The server has neither a video nor an upload of the match, and nor does this phone. */
    NO_SERVER_VIDEO,
    UPLOAD_PENDING, FILE_REJECTED, FILE_UNVERIFIED,
    /** The file is fine and no analysis job exists (none requested, or the server has no analyzer). */
    FILE_ACCEPTED,
    ANALYZING, NEEDS_REVIEW, REPORT_READY,
    /** An analysis began and stopped without a result: it failed, or somebody cancelled it. */
    ANALYSIS_FAILED,
}

val MatchRecord.status: MatchStatus
    get() = if (noAccess) MatchStatus.NO_ACCESS else if (gone && (video == null || check != null)) MatchStatus.GONE else when (check?.status) {
        null -> if (video != null) MatchStatus.UPLOAD_PENDING else if (session.uploadId != null) MatchStatus.UPLOAD_UNFINISHED else MatchStatus.NO_SERVER_VIDEO
        VideoCheck.QUARANTINED -> MatchStatus.FILE_REJECTED
        VideoCheck.READY -> when (analysis?.state) {
            AnalysisSummary.QUEUED, AnalysisSummary.PROCESSING -> MatchStatus.ANALYZING
            AnalysisSummary.NEEDS_REVIEW -> MatchStatus.NEEDS_REVIEW
            AnalysisSummary.COMPLETE -> MatchStatus.REPORT_READY
            AnalysisSummary.FAILED, AnalysisSummary.CANCELLED -> MatchStatus.ANALYSIS_FAILED
            else -> MatchStatus.FILE_ACCEPTED
        }
        else -> MatchStatus.FILE_UNVERIFIED
    }

/**
 * A person is marking this match: the phone has rallies that the server lacks, or the list they make is not known to be whole.
 * With a connection the first rallies reach the server in seconds, and the rest of the match is still to be watched. Neither a
 * stopped analysis nor a finished report describes the match then.
 */
val MatchRecord.marksOpen: Boolean
    get() = when (status) {
        MatchStatus.ANALYSIS_FAILED, MatchStatus.NEEDS_REVIEW, MatchStatus.REPORT_READY ->
            marking?.left == true || (analysis?.byHand == true && !analysis.listConfirmed && marking?.finished != true)
        else -> false
    }

/** The match being set up in the new-match flow. Only the two team names are required. */
data class Draft(
    val name: String = "",
    /** ISO date; blank means "today" until the user picks another day. */
    val playedOn: String = "",
    val venue: String = "",
    val kind: MatchKind = MatchKind.TRAINING,
    val homeTeam: String = "",
    val awayTeam: String = "",
    val homeTeamId: String? = null,
    val awayTeamId: String? = null,
    val video: LocalVideo? = null,
    /** The recorder's file until its video is in [video]. An app that was ended in between takes it over at its next start. */
    val pendingCapturePath: String? = null,
    /**
     * What to say about that file when it reaches the draft. It stands from the first second of the recording and goes when the person
     * ends it, so an app that was ended in between finds the mark at its next start.
     */
    val pendingEarlyEnd: EarlyEnd? = null,
    /** Every new match starts with the FIVB rule, so a standard match needs no touch. */
    val rules: MatchRules = MatchRules.FIVB,
) {
    /**
     * True when the draft holds something the user did and Home offers to return to it. A chosen rule
     * counts: it changes every set the server counts, so a rule left over from an abandoned setup must
     * not slip unseen into the next match.
     */
    val started: Boolean get() = name.isNotBlank() || venue.isNotBlank() || homeTeam.isNotBlank() || awayTeam.isNotBlank() || video != null ||
        rules != MatchRules.FIVB
}

enum class ServerTarget { EMULATOR, USB_DEVICE }

/**
 * What the phone itself remembers, whoever is signed in (device.json). It holds no
 * personal data and no secret.
 */
data class Settings(
    val serverTarget: ServerTarget = ServerTarget.EMULATOR,
    val welcomeSeen: Boolean = false,
    /** Some account has logged in on this phone. Without one the app opens the start screen, with one the login screen. */
    val accountSeen: Boolean = false,
    /** The question about the single-account data of app 0.7 was answered, or there was nothing to ask about. */
    val legacyHandled: Boolean = false,
    /**
     * The SHA-256 of the user id of the account that question was put to, or null before it was put.
     * Only that account sees the question and the titles of the old data.
     */
    val legacyAskedUser: String? = null,
)

const val MAX_VIDEO_BYTES: Long = 4L * 1024 * 1024 * 1024

/** Team names the server will accept: 2 to 80 characters after trimming, and different from each other. */
fun teamNamesValid(home: String, away: String): Boolean {
    val a = home.trim()
    val b = away.trim()
    return a.length in 2..80 && b.length in 2..80 && !a.equals(b, ignoreCase = true)
}

/** The MIME type and file extension the server accepts for an upload, or null if it accepts neither. */
data class UploadFormat(val mimeType: String, val extension: String)

fun uploadFormat(reportedMime: String?, fileName: String): UploadFormat? {
    val known = mapOf(
        "video/mp4" to "mp4", "video/quicktime" to "mov", "video/webm" to "webm", "video/x-matroska" to "mkv",
    )
    // The type the system reports describes the content; the display name may say anything.
    known[reportedMime?.lowercase()]?.let { return UploadFormat(reportedMime!!.lowercase(), it) }
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return known.entries.firstOrNull { it.value == extension }?.let { UploadFormat(it.key, it.value) }
}
