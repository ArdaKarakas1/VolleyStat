package com.voleybolveveleybol.volleystat

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.voleybolveveleybol.volleystat.data.AccountFiles
import com.voleybolveveleybol.volleystat.data.AccountSpace
import com.voleybolveveleybol.volleystat.data.AccountUser
import com.voleybolveveleybol.volleystat.data.AnswerFromAnotherServer
import com.voleybolveveleybol.volleystat.data.ApiClient
import com.voleybolveveleybol.volleystat.data.ApiException
import com.voleybolveveleybol.volleystat.data.AuthProblem
import com.voleybolveveleybol.volleystat.data.DeletionDoubtStore
import com.voleybolveveleybol.volleystat.data.DeviceStore
import com.voleybolveveleybol.volleystat.data.DeviceTokenStore
import com.voleybolveveleybol.volleystat.data.KeystoreSessionCipher
import com.voleybolveveleybol.volleystat.data.LegacyContent
import com.voleybolveveleybol.volleystat.data.MatchInfo
import com.voleybolveveleybol.volleystat.data.RequestNotSent
import com.voleybolveveleybol.volleystat.data.outcomeUnknownAfter
import com.voleybolveveleybol.volleystat.data.Session
import com.voleybolveveleybol.volleystat.data.SessionCipher
import com.voleybolveveleybol.volleystat.data.SessionCipherSource
import com.voleybolveveleybol.volleystat.data.SessionStore
import com.voleybolveveleybol.volleystat.data.SignedIn
import com.voleybolveveleybol.volleystat.data.SignupClosedReason
import com.voleybolveveleybol.volleystat.data.SignupMode
import com.voleybolveveleybol.volleystat.data.StoredState
import com.voleybolveveleybol.volleystat.data.TeamProblem
import com.voleybolveveleybol.volleystat.data.UnansweredRegistrationStore
import com.voleybolveveleybol.volleystat.data.sha256Hex
import com.voleybolveveleybol.volleystat.data.UploadCancelled
import com.voleybolveveleybol.volleystat.data.UploadEngine
import com.voleybolveveleybol.volleystat.data.UploadException
import com.voleybolveveleybol.volleystat.data.UploadFailure
import com.voleybolveveleybol.volleystat.data.UploadPhase
import com.voleybolveveleybol.volleystat.data.VideoBytes
import com.voleybolveveleybol.volleystat.data.WaitClock
import com.voleybolveveleybol.volleystat.data.VideoInspector
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.AnalysisJob
import com.voleybolveveleybol.volleystat.model.Correction
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewDeck
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.MatchStatus
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.ServerTarget
import com.voleybolveveleybol.volleystat.model.Settings
import com.voleybolveveleybol.volleystat.model.Schedule
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.TeamDraft
import com.voleybolveveleybol.volleystat.model.TeamInfo
import com.voleybolveveleybol.volleystat.model.BlockedMember
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.data.CopyEnd
import com.voleybolveveleybol.volleystat.data.CopyMark
import com.voleybolveveleybol.volleystat.data.CopyResult
import com.voleybolveveleybol.volleystat.data.DocumentTarget
import com.voleybolveveleybol.volleystat.data.LogoCodec
import com.voleybolveveleybol.volleystat.data.PhoneCopy
import com.voleybolveveleybol.volleystat.data.copyRecording
import com.voleybolveveleybol.volleystat.data.dropAccess
import com.voleybolveveleybol.volleystat.data.keepAccess
import android.graphics.Bitmap
import com.voleybolveveleybol.volleystat.model.mergeServerMatches
import com.voleybolveveleybol.volleystat.model.normalizeUsername
import com.voleybolveveleybol.volleystat.model.status
import com.voleybolveveleybol.volleystat.model.uploadFormat
import com.voleybolveveleybol.volleystat.model.withAnalysis
import com.voleybolveveleybol.volleystat.model.tally
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONException

/**
 * How long an upload without a connection counts as one that may go on in a moment: ten minutes. A router that starts
 * again, a walk to the next Wi-Fi or a server that restarts is over by then. After that nobody can say when the
 * connection returns, and a phone that waits on its battery through the night should have some of it left in the morning.
 */
const val LONG_WAIT_MS = 10 * 60_000L

/** How long the lists wait for one answer. A resume that comes later can ask again only when the round has ended. */
private const val REFRESH_TIMEOUT_MS = 15_000

/** How often a mark goes at once after an answer that said something new, a list that moved on for example. Then it waits like one without an answer. */
private const val MARK_TRIES = 3

/** The Idempotency-Key of the first analysis of a video. The server keeps the keys of every video apart. */
private const val FIRST_JOB_KEY = "app-first-analysis"

/** Live progress of the one upload the app runs at a time. */
data class UploadProgress(
    val matchId: String,
    val phase: UploadPhase? = null,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    val running: Boolean = false,
    val pausedByUser: Boolean = false,
    /** The connection to the server is lost, and the running upload tries again on its own. */
    val connectionLost: Boolean = false,
    /** No step of the running upload went through for [LONG_WAIT_MS]. */
    val waitingLong: Boolean = false,
    val failure: UploadFailure? = null,
    val serverCode: String? = null,
    /** The server's refusal, read from its answer, when the screen has words of its own for it. Null keeps the general text. */
    val refusal: UploadRefusal? = null,
)

/**
 * A refusal of an upload that the status screen words with the server's own numbers (docs/API_V1.md, section 10,
 * "Depolama sınırları"). Every number here came from the server's answer and is above 0: an answer without one
 * gives no refusal at all, and the screen keeps upload_error_refused. The app never writes a number of its own.
 */
sealed interface UploadRefusal {
    /** 409 QUOTA_EXCEEDED, scope PERSONAL: what the server set aside for this account, and its limit. */
    data class PersonalQuota(val usedBytes: Long, val limitBytes: Long) : UploadRefusal
    /** 409 QUOTA_EXCEEDED, scope SERVER, pool PERSONAL: the limit for the personal videos of every account. */
    data class ServerQuota(val limitBytes: Long) : UploadRefusal
    /** 507 STORAGE_FULL: the free space the server keeps on its disk, as the refused request met it. */
    data class StorageFull(val floorBytes: Long) : UploadRefusal
    /** 403 NOT_A_MEMBER: the server does not show this match to this account. */
    data object NoAccess : UploadRefusal
    /**
     * 409 QUOTA_EXCEEDED, scope PERSONAL, reason UNFINISHED_UPLOAD: the account already has its one unfinished personal
     * upload (every account opened without an operator code meets this rule). It carries no number:
     * the answer's numbers name the space the account holds, not what this video would need.
     */
    data object OneUnfinished : UploadRefusal
    /**
     * 404 UPLOAD_NOT_FOUND or MATCH_NOT_FOUND: the server had this match and no longer has it. The app opens it again only when the
     * person starts the upload once more.
     */
    data object UploadGone : UploadRefusal

    companion object {
        /**
         * Reads the refusal out of a failed upload. A variant without its numbers, a number that is not a whole
         * number above 0, a quota with a reason this app has no text for (any but UNFINISHED_UPLOAD of the scope
         * PERSONAL) and a scope this app has no text for (TEAM, OPEN_MATCH) give null.
         */
        fun of(error: Throwable): UploadRefusal? {
            if (error !is UploadException || error.failure != UploadFailure.SERVER_REFUSED) return null
            val answer = error.cause as? ApiException ?: return null
            val details = answer.details
            fun bytes(name: String): Long? = when (val value = details.opt(name)) {
                is Int -> value.toLong()
                is Long -> value
                else -> null
            }?.takeIf { it > 0 }
            return when (answer.code) {
                "NOT_A_MEMBER" -> NoAccess
                "UPLOAD_NOT_FOUND", "MATCH_NOT_FOUND" -> UploadGone
                "STORAGE_FULL" -> bytes("floorBytes")?.let(::StorageFull)
                "QUOTA_EXCEEDED" -> when {
                    details.optString("scope") == "PERSONAL" && details.optString("reason") == "UNFINISHED_UPLOAD" -> OneUnfinished
                    !details.isNull("reason") -> null
                    details.optString("scope") == "PERSONAL" ->
                        bytes("usedBytes")?.let { used -> bytes("limitBytes")?.let { limit -> PersonalQuota(used, limit) } }
                    details.optString("scope") == "SERVER" && details.optString("pool") == "PERSONAL" -> bytes("limitBytes")?.let(::ServerQuota)
                    else -> null
                }
                else -> null
            }
        }
    }
}

enum class ServerTest { IDLE, TESTING, OK, OK_NO_PROBE, UNREACHABLE }

enum class SourceProblem { CAMERA_MISSING, CAMERA_EMPTY, CAMERA_NO_SPACE, UNREADABLE }

/** A file of the app's own camera. [endedAtMs] is the time of its last byte, or null when the phone does not tell. */
data class RecordingFile(val name: String, val path: String, val sizeBytes: Long, val endedAtMs: Long? = null)

/** Who reads a recording. SETUP and UPLOAD need the file, so it stays. MATCH: the server has the video, and the phone's players use the file. */
enum class RecordingUse { SETUP, UPLOAD, MATCH, FREE }

/** The copy of the recording [name] that runs, or the last one and how it ended. One copy runs at a time. */
data class RecordingCopy(val name: String, val sizeBytes: Long, val copiedBytes: Long = 0, val result: CopyResult? = null) {
    val running: Boolean get() = result == null
}

/**
 * Why the server did not confirm the removal of a match. UNCONFIRMED: no answer came, so the app
 * does not know what the server holds. VERIFYING: the server is still checking the match's upload.
 * REFUSED: the server answered and deleted nothing. NO_ACCESS: the server does not show the match to
 * this account (403 NOT_A_MEMBER); the match is not deleted, and the phone can only forget it (Telefondan Kaldır).
 */
enum class RemovalFailure { UNCONFIRMED, VERIFYING, REFUSED, NO_ACCESS }

data class RemovalProblem(val matchId: String, val failure: RemovalFailure)

/** Where the app opens. The navigation maps each to its route. */
enum class Entry { WELCOME, START, LOGIN, LEGACY, HOME }

/**
 * A change of the account that the server confirmed. The screen that asked for it says so once;
 * DELETED is said by the login screen the app opens after the deletion. PHONE_DATA_DELETED is the
 * one change the phone makes alone: it deleted the data of an [UnconfirmedDeletion] on the user's
 * word, and the server was not asked.
 */
enum class AccountChange { DISPLAY_NAME, PASSWORD, DELETED, PHONE_DATA_DELETED }

/**
 * Why a new password the server confirmed reached no password manager. The profile names the
 * reason next to the confirmation, so the user knows which password the server now holds.
 */
enum class PasswordNotHandedOver {
    /** Android rebuilt the screen while the change was on its way, and the rebuilt fields are empty by design. */
    SCREEN_REBUILT,
    /** The user left the screen before the answer came, so no screen was there to commit it. */
    SCREEN_LEFT,
    /**
     * The user edited the new password while the change was on its way. The field no longer holds the
     * password the server got, and a commit would hand the edited text over.
     */
    PASSWORD_EDITED,
}

/**
 * An account whose deletion got no answer and whose session then left the phone without a sign
 * that the account is still there. The server may have deleted it, so its
 * folder may be one that no login can reach again. The login screen offers to delete that folder
 * and the account's device token; nothing goes before the user says so. The offer is kept in
 * deletions.ids until the user answers it or the account logs in again, through any restart,
 * and through a new keystore key. [username] is null when the phone can not read it now (the sealed
 * deletions.bin, a new key or a damaged file) or deleted deletions.bin because the keystore could not
 * reseal it when another doubt ended: the offer then names no account.
 */
data class UnconfirmedDeletion(val userId: String, val username: String?)

/**
 * The end of a change whose screen the user left while its request was on its way: [problem] is the
 * answer that ended it, and [outcomeUnknown] says that this answer leaves open whether the server made
 * the change (no answer after the request went out, a 5xx, or an answer the app can not read).
 */
data class OutcomeAfterLeave(val change: AccountChange, val problem: AuthProblem, val outcomeUnknown: Boolean)

/** The question of the first login about the data app 0.7 kept for its one user. */
data class LegacyQuestion(val titles: List<String>, val teams: Int, val recordings: Int, val draft: Boolean)

/** Who is signed in on this phone, and the account call that is on its way. */
data class AccountUi(
    /** The signed-in account. Null until the server confirmed a login or a registration. */
    val user: AccountUser? = null,
    /** An account call is on its way. The form keeps its input and waits for the answer. */
    val busy: Boolean = false,
    /**
     * The server answered the call with SERVER_BUSY, and the app waits out its Retry-After before
     * it sends the request again. The form says so (`server_busy`) instead of waiting for an
     * answer that already came. The next try and the end of the call clear it.
     */
    val retryingAfterBusy: Boolean = false,
    /** Why the last account call failed. The next call and clearAccountProblem() clear it. */
    val problem: AuthProblem? = null,
    /** The server ended the session (401 AUTH_REQUIRED) and the app left the account. The login screen says so (`session_ended`). */
    val sessionEnded: Boolean = false,
    /** After the first login, while the data of app 0.7 waits for the answer to its question. */
    val legacy: LegacyQuestion? = null,
    /** The answer to that question is on its way. Its buttons wait for it; a move that failed gives them back. */
    val legacyMoving: Boolean = false,
    /** The last change the server confirmed. The next call and clearAccountProblem() clear it. */
    val confirmed: AccountChange? = null,
    /** The account whose phone data the login screen offers to delete. A login of that account withdraws the offer. */
    val unconfirmedDeletion: UnconfirmedDeletion? = null,
    /** The account whose phone data the app deleted, for the text of [AccountChange.PHONE_DATA_DELETED]: the other accounts keep theirs. */
    val deletedFromPhone: UnconfirmedDeletion? = null,
    /**
     * The phone could not seal the session at login (the keystore failed). The session lives in
     * memory only, so the next start asks for the password; Home says so. A later save that works clears it.
     */
    val sessionNotKept: Boolean = false,
    /**
     * The server confirmed a new password, and the password manager did not get it: why, by
     * [PasswordNotHandedOver]. The profile says so next to the confirmation. The next call and
     * clearAccountProblem() clear it, as they clear [confirmed].
     */
    val newPasswordNotHandedOver: PasswordNotHandedOver? = null,
    /**
     * How a change of the display name or of the password ended when the user had left its screen while its
     * request was on its way. The profile says so. The next call and clearAccountProblem() clear it.
     */
    val afterLeave: OutcomeAfterLeave? = null,
    /**
     * How the server opens accounts, from health's `accounts.signup` (slice B4). Null while health has not
     * named a mode this app knows: the start and register screens then show only what holds under
     * both. It belongs to the server, not to a session: another server clears it, and a logout keeps it.
     */
    val signup: SignupMode? = null,
)

/**
 * The teams the server holds for the signed-in account (slice B4). They belong to the session: a logout, an ended
 * session, an account deletion and every login empty them. Nothing of them reaches the disk.
 */
data class TeamsUi(
    /** The list as the server last sent it. Null until the server answered: an unread list is no empty one. */
    val teams: List<TeamInfo>? = null,
    /** A read of the list is on its way. */
    val loading: Boolean = false,
    /** Why the last read of the list failed. The next read of the list clears it; a read of one team leaves it alone. */
    val loadProblem: TeamProblem? = null,
    /** The team screen's own read of one team, also while the list is unread. A read of the list leaves it alone. */
    val opened: TeamRead? = null,
    /** A team action is on its way (Takım Kur, a seat change, the settings). Its screen waits and takes no second tap. */
    val busy: Boolean = false,
    /** Why the last team action failed. The next action and clearTeamProblem() clear it. */
    val problem: TeamProblem? = null,
    /**
     * The logos the app read or sent, by team id, each with the version it shows. They live in memory only,
     * and the session's end empties them with the rest.
     */
    val logos: Map<String, TeamLogo> = emptyMap(),
    /** Çıkarılanlar of one team, as the captain's screen last read it. */
    val blocked: BlockedRead? = null,
    /** The logo picked on Takım Kur, ready to go to the server once the team exists. */
    val draftLogo: DraftLogo? = null,
    /** The app reads and encodes the picture that Logo Seç picked. It has sent nothing yet, so the form waits for no server. */
    val preparingLogo: Boolean = false,
    /**
     * The screen whose action the server took and which has not closed yet. The navigation reads it from here: a
     * text size or a language builds the activity anew while a call is on its way, and only the activity that is on the
     * screen when the answer comes can close the screen or open the next one.
     */
    val done: TeamDone? = null,
) {
    /** The new members of the teams this account captains: the Teams tab's badge. */
    val badge: Int get() = teams.orEmpty().sumOf { it.newJoins ?: 0 }

    /** The team [id] as the app knows it: from the list, else as the team screen read it. */
    fun teamOf(id: String): TeamInfo? = teams?.firstOrNull { it.id == id } ?: opened?.team?.takeIf { it.id == id }
}

/** The action of the screen [screen] (its back stack entry, which a rebuilt activity keeps) on the team [teamId] went through. */
data class TeamDone(val screen: String, val teamId: String)

/** A team's logo as the app shows it: the decoded large file and the version it belongs to. */
data class TeamLogo(val version: Int, val image: Bitmap)

/** Çıkarılanlar of the team [teamId]: the list, null until the server answered, and the read's state. */
data class BlockedRead(val teamId: String, val list: List<BlockedMember>? = null, val loading: Boolean = false, val problem: TeamProblem? = null)

/** A picked logo: its square for the screen, and the two files for the server. Takım Kur keeps it until the team is made. */
class DraftLogo(val image: Bitmap, val large: ByteArray, val small: ByteArray)

/**
 * The read of one team that a team screen asked for. Only that screen's next read changes its outcome: a read of
 * the list never does, and the answer of an earlier screen, or of an earlier read, never reaches it.
 */
data class TeamRead(
    /**
     * The team screen that asked: its back stack entry, which stays the same across a rotation and a return from As ve
     * Yedek Yerleri. Null for the team Takım Kur just made, before its screen opened.
     */
    val screen: String?,
    val id: String,
    /** The read on its way, or answered last. The view model counts the reads; 0 for Takım Kur's answer. */
    val number: Long,
    /** The team as this read answered, or as the app knew it when the screen opened. Null after NOT_A_MEMBER or TEAM_NOT_FOUND. */
    val team: TeamInfo? = null,
    /** Why this read failed. Only the screen's next read clears it. */
    val problem: TeamProblem? = null,
    /**
     * The new members this screen's first answer named: the screen's Son katılanlar line. The app marks seen only these,
     * up to the newest join of the same answer. Null until that answer came.
     */
    val recentJoins: Int? = null,
)

/**
 * What the app knows about the account's matches on the server since it started. "Henüz maç yok" is true only after [READ], because
 * the phone alone does not know what another phone sent. A server that has no list to read counts as FAILED.
 */
enum class MatchList { UNREAD, READ, FAILED }

data class AppUiState(
    val matches: List<MatchRecord> = emptyList(),
    /** An answer stays READ when a later question fails: the lists show the last state the server gave. */
    val matchList: MatchList = MatchList.UNREAD,
    val teams: List<Team> = emptyList(),
    val draft: Draft = Draft(),
    /**
     * Whether the review also asks for the type of a point and its player (the detail questions). The person decides once
     * per account, before the first card, and can change it later. Null until then: the review asks before it shows a card.
     */
    val detailQuestions: Boolean? = null,
    val settings: Settings = Settings(),
    val upload: UploadProgress? = null,
    /** False in builds without a server address (release): upload is unavailable there. */
    val serverConfigured: Boolean = true,
    val serverTest: ServerTest = ServerTest.IDLE,
    val recordings: List<RecordingFile> = emptyList(),
    /** The length of each recording, by path. Null: the phone can not read the file. A recording that is not here was not read yet. */
    val recordingLengths: Map<String, Long?> = emptyMap(),
    /** The recordings that ended before the person ended them, by file name. */
    val earlyEnds: Map<String, EarlyEnd> = emptyMap(),
    val recordingCopy: RecordingCopy? = null,
    val readingVideo: Boolean = false,
    /** The recording the phone reads for the setup right now. The setup does not name it before the end of that read. */
    val readingRecording: String? = null,
    /**
     * The recorder ended, and [videoRead]: the phone read the video the user picked or recorded. Both are marks for the
     * navigation, which clears them and closes the recorder or opens the check screen: they reach the navigation of the
     * activity that is on the screen now, also after a rebuild (A-RB-1).
     */
    val captureEnded: Boolean = false,
    val videoRead: Boolean = false,
    val sourceProblem: SourceProblem? = null,
    /** The match whose removal the server did not confirm; the record is kept and the screen says why. */
    val removalProblem: RemovalProblem? = null,
    /** The last change did not reach the disk. It is still in memory and the next change tries again. */
    val saveFailed: Boolean = false,
    val account: AccountUi = AccountUi(),
    /** The server's teams of the signed-in account (slice B4). [teams] are the local rosters of the personal flow. */
    val serverTeams: TeamsUi = TeamsUi(),
    /**
     * The address of this phone's own copy of a match's video, by match, for the players. Null: the server plays it. A match that
     * is not here was not looked for yet ([AppViewModel.findPhoneCopy]).
     */
    val phoneCopies: Map<String, String?> = emptyMap(),
    /** The match whose gallery video the phone compares with the uploaded one now. A player that opened meanwhile would read from the server to its end. */
    val checkingCopy: String? = null,
) {
    /**
     * The screen the app opens on: the welcome until it was seen; without a session
     * the start screen while no account ever logged in on this phone, else the login; the question
     * about the old data while it waits; else Home.
     */
    val entry: Entry get() = when {
        !settings.welcomeSeen -> Entry.WELCOME
        account.user == null -> if (settings.accountSeen) Entry.LOGIN else Entry.START
        account.legacy != null -> Entry.LEGACY
        else -> Entry.HOME
    }

    fun recordingUse(path: String): RecordingUse {
        val users = matches.filter { it.video?.location == path }
        return when {
            draft.video?.location == path -> RecordingUse.SETUP
            users.any { it.check == null } -> RecordingUse.UPLOAD
            users.isNotEmpty() -> RecordingUse.MATCH
            else -> RecordingUse.FREE
        }
    }

    /** Whether the file has to stay: the setup, an upload that has not finished or a copy still reads from it, or the setup is about to. */
    fun recordingInUse(recording: RecordingFile) = recordingUse(recording.path).let { it == RecordingUse.SETUP || it == RecordingUse.UPLOAD } ||
        draft.pendingCapturePath == recording.path || readingRecording == recording.path ||
        (recordingCopy?.running == true && recordingCopy.name == recording.name)
}

/** How much the app knows about the analysis job of the match that is open. */
/** VIDEO_MISSING: the server answered that it no longer holds a usable video for this match. */
/** NO_ACCESS: the server does not show the match to this account (403 NOT_A_MEMBER); asking again gets the same answer. */
enum class JobLoad { LOADING, READY, NO_JOB, NO_ANALYZER, VIDEO_MISSING, UNREACHABLE, NO_ACCESS }

/**
 * STALE: the card changed after the screen read it, and nothing was stored. CARD_GONE: the server no longer has the card, because
 * its rally changed elsewhere, and nothing was stored. The app has read the cards again in both cases.
 */
enum class ReviewProblem { STALE, CARD_GONE, SAVE_FAILED, LOAD_FAILED }

/** The card a review [screen] (its back stack entry) was opened for: the winner question of a rally, or of the rally the set score stops at. */
data class ReviewGoal(val screen: String? = null, val atRally: String? = null, val atScoreStop: Boolean = false)

/**
 * The reads of the cards of one job, by their numbers. Several can be on their way, and the last one to arrive is not always the
 * last one that left: a read that left before a decision still holds the question the person has answered since.
 */
data class CardReads(
    /** The newest read that left. */
    val asked: Long = 0,
    /** The newest read whose outcome is known, or that something newer has made void. Nothing up to it changes the cards any more. */
    val settled: Long = 0,
    /** The last outcome was a failure, so the cards on the screen can be older than the ones the server has. */
    val failed: Boolean = false,
)

/**
 * OUTDATED: an answer came, but not one this app can read as a report. A server before 0.7 answers that way, and so may something else at its address.
 * NO_ACCESS: the server does not show the match to this account (403 NOT_A_MEMBER).
 */
enum class ReportLoad { LOADING, READY, NONE, UNREACHABLE, OUTDATED, NO_ACCESS }

/**
 * OUTDATED: an answer came, but not one this app can read as a rally list. An older server answers that way, and so may something else at its address.
 * NO_ACCESS: the server does not show the match to this account (403 NOT_A_MEMBER).
 */
enum class RalliesLoad { LOADING, READY, UNREACHABLE, OUTDATED, NO_ACCESS }

/**
 * Why a correction of the rally list did not go through. STALE: the list changed after the screen
 * read it, and the app has read it again. OVERLAP: the interval shares time with another rally.
 * OUTSIDE: the interval is empty, outside the video or outside the rally. NOT_READY: a rally still
 * has no winner. DEMO: the list of a demo analysis can not be confirmed. UNREACHABLE: no answer
 * came, and the list that was read afterwards does not show the correction or could not be read.
 * The server may hold the correction all the same; the next attempt finds out. REFUSED: the
 * server answered and changed nothing.
 */
enum class CorrectionProblem { STALE, OVERLAP, OUTSIDE, NOT_READY, DEMO, UNREACHABLE, REFUSED }

/**
 * Why the marks of the marking screen wait on the phone. RETRYING: no answer came, and the app tries again on its own. NOT_TAKEN:
 * the server takes no rally for this match now. VIDEO_GONE: the server no longer has the video, and asking again gets the same answer.
 */
enum class MarkTrouble { RETRYING, NOT_TAKEN, VIDEO_GONE }

/** Analysis, review and report state of the one match that is open on screen. */
data class AnalysisUi(
    val matchId: String? = null,
    val jobLoad: JobLoad = JobLoad.LOADING,
    val job: AnalysisJob? = null,
    val deck: ReviewDeck? = null,
    /** Index of the card on screen. Equal to the deck size when the user has gone past the last card. */
    val cursor: Int = 0,
    val saving: Boolean = false,
    val reviewProblem: ReviewProblem? = null,
    val reportLoad: ReportLoad = ReportLoad.LOADING,
    val report: MatchReport? = null,
    val ralliesLoad: RalliesLoad = RalliesLoad.LOADING,
    /** The rally list as the server last sent it. Every correction names its version. */
    val rallies: RallyList? = null,
    val correcting: Boolean = false,
    val correctionProblem: CorrectionProblem? = null,
    /** With OVERLAP: the number of the rally that is in the way, when it is on the list. */
    val overlapsRally: Int? = null,
    /** The screen (its back stack entry) whose correction the server applied. That screen clears this and closes. */
    val correctedOn: String? = null,
    /** The screen that sent the correction [correctionProblem] is about. */
    val problemOn: String? = null,
    val cardReads: CardReads = CardReads(),
    /** What a review screen was opened for and has not shown yet. A failed read leaves it here for the next one. */
    val reviewGoal: ReviewGoal? = null,
    /** The review screen that has shown its first cards, or whose user went on without them. From then on the user decides which card it shows. */
    val reviewOpenedOn: String? = null,
    /** The rallies a person marked while watching go to the server now, one after the other. [correcting] stands with it while one is on its way. */
    val sendingMarks: Boolean = false,
    val markTrouble: MarkTrouble? = null,
) {
    /** A correction of the screen that is open is on its way, and that screen waits for the answer. The marks go by themselves. */
    val ownCorrection: Boolean get() = correcting && !sendingMarks

    /** The server takes no rally for this match now, so the app leads nobody to the marking screen. */
    val markingShut: Boolean get() =
        if (job != null) !job.offersMarking else jobLoad == JobLoad.NO_JOB || jobLoad == JobLoad.NO_ANALYZER || jobLoad == JobLoad.VIDEO_MISSING

    /** Why the marks of this match do not go to the server however long the person waits. Null while the app sends them or tries to. */
    val marksBarred: MarkTrouble? get() = when {
        jobLoad == JobLoad.VIDEO_MISSING -> MarkTrouble.VIDEO_GONE
        markingShut -> MarkTrouble.NOT_TAKEN
        else -> markTrouble.takeUnless { it == MarkTrouble.RETRYING }
    }

    val card: ReviewCard? get() = deck?.cards?.getOrNull(cursor)

    /** Newer cards than the ones on the screen are on their way. */
    val readingCards: Boolean get() = cardReads.asked > cardReads.settled

    /** This state once the review no longer has to go to the card it was opened for. */
    fun withoutGoal() = if (reviewGoal == null) this else copy(reviewGoal = null, reviewOpenedOn = reviewGoal.screen)

    /**
     * The rally list, unless the app knows that the server has moved on from it. Every winner
     * decision moves the list on, so a list that was read before a decision is no longer the one
     * the server holds, and a correction made on it would be refused. A list that is newer than
     * the job in memory is fine: the answer to a decision can get lost, and then the job stays
     * behind while the list that is read next does not.
     */
    val currentRallies: RallyList? get() = rallies?.takeIf { it.version >= (job?.rallyListVersion ?: 0) }

    /** Why the match has no job to work on, once the app knows that none is on its way. Null while a job is there or expected. */
    val jobProblem: JobLoad? get() = jobLoad.takeIf { job == null && it != JobLoad.LOADING && it != JobLoad.READY }

    /**
     * This state with [job] in it. Cards, a rally list and a correction on its way belong to one
     * job: when the match gets another job, none of them describes it, and a list version of the
     * old job says nothing about the list of the new one.
     */
    fun withJob(job: AnalysisJob?): AnalysisUi {
        val load = if (job == null) JobLoad.NO_JOB else JobLoad.READY
        if (job?.id == this.job?.id) return copy(job = job, jobLoad = load)
        return copy(
            job = job, jobLoad = load, deck = null, cursor = 0, saving = false, reviewProblem = null,
            rallies = null, ralliesLoad = RalliesLoad.LOADING, correcting = false, correctionProblem = null, overlapsRally = null,
            correctedOn = null, problemOn = null, cardReads = CardReads(), reviewGoal = null,
        )
    }
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    companion object {
        /** How often an account call meets SERVER_BUSY before the screen hears of it. Each try waits the server's Retry-After first. */
        const val BUSY_TRIES = 5
        private const val LONGEST_BUSY_WAIT_SECONDS = 10

        /**
         * The refusals of POST /me/delete that the server gives only after it found the session
         * (backend/app/accounts.py, delete_account): the account was still there. A 422 comes
         * before that check, so it shows nothing; it and every other 4xx but 401 put the mark back
         * to what it was before the request.
         */
        private val ANSWERS_OF_A_LIVE_SESSION = setOf("PASSWORD_WRONG", "TOO_MANY_ATTEMPTS", "SERVER_BUSY")
    }

    // What lives where: device.json for the phone, session.bin and device.bin sealed
    // with the keystore's key, and one folder per account. The app reads only the signed-in account's folder.
    private val cipher: SessionCipher = (application as? SessionCipherSource)?.sessionCipher ?: KeystoreSessionCipher()
    private val folders = AccountFiles(application.filesDir)
    private val device = DeviceStore(File(application.filesDir, "device.json"), folders.legacyStore)
    private val sessions = SessionStore(File(application.filesDir, "session.bin"), cipher)
    private val deviceTokens = DeviceTokenStore(File(application.filesDir, "device.bin"), cipher)
    private val doubtStore = DeletionDoubtStore(File(application.filesDir, "deletions.bin"), cipher)
    private val registrations = UnansweredRegistrationStore(File(application.filesDir, "registrations.bin"), cipher)
    /**
     * Where a phone without a session would put a recording. The screens never let it record without
     * one; should it happen, the file stays in the cache and in no account.
     */
    private val signedOut = AccountSpace(File(application.cacheDir, "signed-out"))

    /** The signed-in session and its folder. Both change together, under [storeLock]. */
    @Volatile private var session: Session? = null
    @Volatile private var space: AccountSpace? = null
    /**
     * The accounts whose deletion is in doubt, newest first, as deletions.bin keeps them. The
     * login screen offers the first; the others wait their turn. Changed under [accountLock].
     */
    @Volatile private var inDoubt: List<UnconfirmedDeletion> = emptyList()
    private val storeLock = Any()
    private val accountLock = Any()

    private val inspector = VideoInspector(application) { (space ?: signedOut).thumbnails }
    /** Reads the pictures the photo picker hands the app (a team's logo). */
    private val resolver = application.contentResolver
    private val recordingsFolder: File get() = (space ?: signedOut).recordings
    @Volatile private var uploadJob: Job? = null
    /** The read of a picked or recorded video on its way. It ends with the account whose draft waits for it. */
    @Volatile private var readJob: Job? = null

    @Volatile private var copyJob: Job? = null
    /** The person asked for the end of the copy. The job goes on until the half file is gone. */
    @Volatile private var stopCopy = false

    /** Tests put one here that tells when a file changed last. The phone they run on does not. */
    @Volatile internal var phoneCopy = PhoneCopy(application.contentResolver)
    /** The comparison of a gallery video with the digest the server confirmed, and the match it is for. */
    @Volatile private var copyCheck: Pair<String, Job>? = null
    /** The matches whose copy failed the comparison or a player. Their players ask the server until the app starts again. */
    private val refusedCopies: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private val _state: MutableStateFlow<AppUiState>
    val state: StateFlow<AppUiState>

    init {
        val settings = device.load()
        // A session whose account id can not name a folder is no session: nothing of it is read or written.
        val saved = sessions.load()?.takeIf { runCatching { folders.of(it.userId) }.isSuccess }
        session = saved
        space = saved?.let { folders.of(it.userId) }
        // A doubt whose id names no folder could never be acted on. The signed-in account is plainly still there: a
        // login of it left a doubt behind only when the file could not be written then, so the doubt leaves it now.
        val doubts = doubtStore.load().map { (id, name) -> UnconfirmedDeletion(id, name) }
        inDoubt = doubts.filter { doubt -> runCatching { folders.of(doubt.userId) }.isSuccess && doubt.userId != saved?.userId }
        if (saved != null && doubts.any { it.userId == saved.userId }) runCatching { doubtStore.remove(saved.userId) }
        val stored = space?.store?.load() ?: StoredState()
        // The question about the old data waits for its answer through a restart, for the account it was put to only.
        val asked = settings.legacyAskedUser
        val legacy = if (saved != null && !settings.legacyHandled && (asked == null || asked == sha256Hex(saved.userId))) {
            runCatching { folders.legacyContent() }.getOrNull()
        } else {
            null
        }
        _state = MutableStateFlow(
            AppUiState(
                matches = stored.matches, teams = stored.teams, draft = stored.draft, detailQuestions = stored.detailQuestions, earlyEnds = stored.knownEarlyEnds(), settings = settings,
                serverConfigured = baseUrl(settings.serverTarget).isNotBlank(), recordings = listRecordings(),
                account = AccountUi(
                    user = saved?.let { AccountUser(it.userId, it.username, it.displayName, it.passwordTemporary) }, legacy = legacy?.let(::question),
                    unconfirmedDeletion = inDoubt.firstOrNull(),
                ),
            )
        )
        state = _state.asStateFlow()
        // A question put before the phone remembered whom it was put to belongs to the account that sees it now.
        if (legacy != null && asked == null) saved?.let { changeDevice { settings -> settings.copy(legacyAskedUser = sha256Hex(it.userId)) } }
        claimRecording()
        endInterruptedCopy()
    }

    /**
     * Tests point the view model at a stand-in server with this. It is null everywhere else. A new address is another
     * server, so the sign-up mode of the old one goes, and is read again once a screen asked for it (a
     * flow test sets the address after the start screen's first read went to the build's address).
     */
    @Volatile internal var baseUrlOverride: String? = null
        set(value) {
            if (field == value) return
            field = value
            anotherServer()
        }

    /** Tests shorten the wait of a correction with this, so that a server that stays silent costs them no minute. */
    internal var correctionTimeoutMs: Int? = null

    private fun baseUrl(target: ServerTarget) =
        baseUrlOverride ?: if (target == ServerTarget.EMULATOR) BuildConfig.API_URL_EMULATOR else BuildConfig.API_URL_USB

    /**
     * A client for the server, with the session's token when one is signed in. A call that gets
     * 401 AUTH_REQUIRED ends that session (and only that one) before it throws.
     */
    fun api() = client(endsSession = true)

    private fun client(endsSession: Boolean) = ApiClient(
        baseUrl(_state.value.settings.serverTarget), correctionTimeoutMs ?: ApiClient.CORRECTION_TIMEOUT_MS,
        token = session?.token, onAuthRequired = if (endsSession) ::onSessionEnded else null,
    )

    /** The headers the video players send with every request: the session, when one is signed in. */
    fun playbackHeaders(): Map<String, String> = session?.let { mapOf("Authorization" to "Bearer ${it.token}") }.orEmpty()

    /**
     * Looks for this phone's own copy of the video of [matchId], for the players ([AppUiState.phoneCopies]). A screen with a player
     * asks when it opens. A recording of the app answers at once. A gallery video has to be read to its end the first time, which
     * can take longer than the first clip, so the players ask the server until it is proven. A file that has changed since its proof
     * has to be proven again: the players leave it before the phone starts to read, and a file that has not changed interrupts none.
     */
    fun findPhoneCopy(matchId: String) {
        val match = _state.value.matches.firstOrNull { it.localId == matchId } ?: return
        val sha256 = match.session.sha256
        val video = match.video
        if (video == null || match.check?.status != VideoCheck.READY || matchId in refusedCopies) return setPhoneCopy(matchId, null)
        if (video.source == VideoSource.CAMERA) return setPhoneCopy(matchId, phoneCopy.find(video, sha256)?.toString())
        if (_state.value.phoneCopies[matchId] == null) setPhoneCopy(matchId, null)
        copyCheck?.let { (id, job) -> if (id == matchId && job.isActive) return else job.cancel() }
        _state.update { it.copy(checkingCopy = matchId) }
        copyCheck = matchId to viewModelScope.launch {
            val found = withContext(Dispatchers.IO) { phoneCopy.find(video, sha256, onRead = { withdrawPhoneCopy(matchId) }) { !isActive } }
            _state.update { if (it.checkingCopy == matchId) it.copy(checkingCopy = null) else it }
            // A player may have failed on the copy meanwhile.
            if (matchId in refusedCopies) return@launch
            if (found == null) refusedCopies += matchId
            setPhoneCopy(matchId, found?.toString())
        }
    }

    /** A player could not read the phone's copy of the video. The app does not offer it again: the players go on with the server. */
    fun phoneCopyFailed(matchId: String) {
        refusedCopies += matchId
        setPhoneCopy(matchId, null)
    }

    private fun setPhoneCopy(matchId: String, address: String?) = _state.update { it.copy(phoneCopies = it.phoneCopies + (matchId to address)) }

    /** Takes an address away and adds nothing, so a look that outlives its session leaves no trace in the next one. */
    private fun withdrawPhoneCopy(matchId: String) =
        _state.update { if (it.phoneCopies[matchId] == null) it else it.copy(phoneCopies = it.phoneCopies + (matchId to null)) }

    /** Base address for streaming a video from the server (review clips). */
    fun serverBaseUrl(): String = baseUrl(_state.value.settings.serverTarget)

    /**
     * Every change to matches, teams, the draft or the detail questions goes through here so it reaches the signed-in
     * account's folder. Without a session nothing reaches the disk.
     */
    private fun change(transform: (AppUiState) -> AppUiState) {
        _state.update(transform)
        // Changes arrive from the main thread and from the upload thread. Writing whatever is
        // current under one lock means a slower writer can never put an older state on disk. An
        // account switch takes the same lock, so one account's state never lands in another's folder.
        val saved = synchronized(storeLock) {
            val current = _state.value
            // A full disk must not take the app down in the middle of a keystroke or an upload.
            space?.let { runCatching { it.store.save(StoredState(current.matches, current.teams, current.draft, current.detailQuestions, current.earlyEnds)) }.isSuccess } ?: true
        }
        if (_state.value.saveFailed == saved) _state.update { it.copy(saveFailed = !saved) }
    }

    /** Every change to what the phone itself remembers goes through here (device.json). */
    private fun changeDevice(transform: (Settings) -> Settings) {
        _state.update { it.copy(settings = transform(it.settings)) }
        val saved = synchronized(storeLock) { runCatching { device.save(_state.value.settings) }.isSuccess }
        if (!saved) _state.update { it.copy(saveFailed = true) }
    }

    // ----- New analysis draft -----

    fun editDraft(transform: (Draft) -> Draft) = change { it.copy(draft = transform(it.draft)) }

    /** Picks a saved team for one side of the draft, or clears the choice when [team] is null. */
    fun chooseTeam(home: Boolean, team: Team?) = editDraft {
        if (home) it.copy(homeTeam = team?.name.orEmpty(), homeTeamId = team?.id)
        else it.copy(awayTeam = team?.name.orEmpty(), awayTeamId = team?.id)
    }

    /** Kurulumu Sil. The recording of the setup stays in Profil: only the picture the app took from the video goes with the setup. */
    fun discardDraft() {
        // A read on its way would put its video into the setup that starts next.
        readJob?.cancel()
        val draft = _state.value.draft
        draft.video?.thumbnailPath?.let { File(it).delete() }
        // The empty file of a recording that never began (prepareCapture).
        draft.pendingCapturePath?.let(::File)?.takeIf { it.length() == 0L }?.delete()
        change { it.copy(draft = Draft(), readingVideo = false, readingRecording = null, videoRead = false, sourceProblem = null, recordings = listRecordings()) }
    }

    /** Creates the private file the in-app recorder writes to. The stored draft names it, so that a next start can take it over ([claimRecording]). */
    fun prepareCapture(): File {
        recordingsFolder.mkdirs()
        // An earlier attempt that recorded nothing leaves an empty placeholder behind.
        _state.value.draft.pendingCapturePath?.let(::File)?.takeIf { it.length() == 0L }?.delete()
        val target = File(recordingsFolder, "kayit-${System.currentTimeMillis()}.mp4")
        change {
            it.copy(
                draft = it.draft.copy(pendingCapturePath = target.absolutePath, pendingEarlyEnd = EarlyEnd.UNKNOWN), sourceProblem = null,
                earlyEnds = it.earlyEnds + (target.name to EarlyEnd.UNKNOWN),
            )
        }
        return target
    }

    fun onCameraMissing() = _state.update { it.copy(sourceProblem = SourceProblem.CAMERA_MISSING) }

    /** The recorder ended. The file decides whether something was recorded, not the recorder's last callback. [earlyEnd] is null when the person ended it. */
    fun onCaptureFinished(earlyEnd: EarlyEnd? = null) {
        _state.update { it.copy(captureEnded = true) }
        val path = _state.value.draft.pendingCapturePath ?: return
        val file = File(path)
        if (file.length() <= 0) {
            file.delete()  // the empty placeholder the recorder never filled
            val problem = if (earlyEnd == EarlyEnd.SPACE) SourceProblem.CAMERA_NO_SPACE else SourceProblem.CAMERA_EMPTY
            change { it.copy(draft = it.draft.copy(pendingCapturePath = null, pendingEarlyEnd = null), sourceProblem = problem, earlyEnds = it.earlyEnds - file.name) }
            return
        }
        change {
            it.copy(
                draft = it.draft.copy(pendingEarlyEnd = earlyEnd),
                earlyEnds = if (earlyEnd == null) it.earlyEnds - file.name else it.earlyEnds + (file.name to earlyEnd),
            )
        }
        readVideo { inspector.describeRecording(file)?.copy(earlyEnd = earlyEnd) }
    }

    fun onVideoPicked(uri: Uri) = readVideo { inspector.describePicked(uri) }

    /** Bu Kayıtla Maç Kur: puts a recording that no match uses into the setup, in the place of the video that stood there. */
    fun useRecording(path: String) {
        val file = File(path)
        if (file.parentFile != recordingsFolder || _state.value.readingVideo || _state.value.recordingUse(path) != RecordingUse.FREE) return
        val earlyEnd = _state.value.earlyEnds[file.name]
        readVideo(recording = path) { inspector.describeRecording(file)?.takeIf { it.durationMs != null }?.copy(earlyEnd = earlyEnd) }
    }

    fun clearCaptureEnded() = _state.update { it.copy(captureEnded = false) }

    fun clearVideoRead() = _state.update { it.copy(videoRead = false) }

    /**
     * Takes over the recording a stored draft still waits for: the app or the session ended before the recorder's file reached
     * the draft. The source screen then offers it, and nothing opens by itself. A recorder that was cut off can leave a file
     * no player reads. The phone finds no length in such a file, so the draft stays as it was, and Profil still lists the file.
     */
    private fun claimRecording() {
        val path = _state.value.draft.pendingCapturePath ?: return
        val file = File(path).takeIf { it.length() > 0 } ?: return
        val earlyEnd = _state.value.draft.pendingEarlyEnd
        readVideo(claimed = path) { inspector.describeRecording(file)?.takeIf { it.durationMs != null }?.copy(earlyEnd = earlyEnd) }
    }

    /**
     * Reads a video into the draft. The user just picked or recorded it, so the end of the read opens the check screen or says
     * what went wrong. Nobody waits for a [claimed] recording. It goes into the draft only while the draft still waits for that
     * file: the user may have started the next recording meanwhile, and the draft then waits for the new one. [recording] is a file
     * of Profil the draft does not name yet, so that it stays on the phone until the end of the read.
     */
    private fun readVideo(claimed: String? = null, recording: String? = null, describe: () -> LocalVideo?) {
        val userWaits = claimed == null
        _state.update { it.copy(readingVideo = true, readingRecording = recording, videoRead = false, sourceProblem = null) }
        readJob = viewModelScope.launch {
            val video = withContext(Dispatchers.IO) {
                // The setup this read was for can be gone by now, and nobody else knows the picture.
                runCatching(describe).getOrNull().also { read -> if (!isActive) read?.thumbnailPath?.let { File(it).delete() } }
            }
            val before = _state.value.draft.video?.thumbnailPath
            change {
                if (!userWaits && it.draft.pendingCapturePath != claimed) return@change it.copy(readingVideo = false, readingRecording = null)
                it.copy(
                    readingVideo = false, readingRecording = null, videoRead = userWaits && video != null,
                    draft = it.draft.copy(video = video ?: it.draft.video, pendingCapturePath = null, pendingEarlyEnd = null),
                    sourceProblem = if (userWaits && video == null) SourceProblem.UNREADABLE else null,
                    recordings = listRecordings(),
                )
            }
            // Every read takes a picture of its own. Only the one of the video in the setup stays.
            val kept = _state.value.draft.video?.thumbnailPath
            listOfNotNull(before, video?.thumbnailPath).filter { it != kept }.forEach { File(it).delete() }
        }
    }

    // ----- Upload -----

    /** Turns the draft into a match and starts its upload. Returns the new match id. */
    fun startUpload(): String? {
        val draft = _state.value.draft
        val video = draft.video ?: return null
        val match = MatchRecord(
            localId = UUID.randomUUID().toString(), homeTeam = draft.homeTeam.trim(), awayTeam = draft.awayTeam.trim(),
            createdAtMs = System.currentTimeMillis(), video = video,
            name = draft.name.trim().ifBlank { null },
            playedOn = draft.playedOn.ifBlank { LocalDate.now().toString() },
            venue = draft.venue.trim().ifBlank { null },
            kind = draft.kind, homeTeamId = draft.homeTeamId, awayTeamId = draft.awayTeamId,
            rules = draft.rules,
        )
        change { it.copy(matches = listOf(match) + it.matches, draft = Draft()) }
        resumeUpload(match.localId)
        return match.localId
    }

    fun resumeUpload(matchId: String) {
        if (uploadJob?.isActive == true) return
        val match = _state.value.matches.firstOrNull { it.localId == matchId } ?: return
        // A match without a video on this phone has nothing to send.
        val video = match.video ?: return
        if (match.check != null) return
        val format = uploadFormat(video.mimeType, video.fileName)
        val total = video.sizeBytes
        _state.update { it.copy(upload = UploadProgress(matchId, UploadPhase.CONNECTING, match.session.sentBytes, total, running = true)) }
        // Every request of this upload carries the session it began with, whoever is signed in when it leaves.
        val api = api()
        uploadJob = viewModelScope.launch {
            val job = coroutineContext[Job]!!
            val outcome = withContext(Dispatchers.IO) {
                try {
                    if (format == null) throw UploadException(UploadFailure.SOURCE_UNREADABLE)
                    val check = UploadEngine(api, uploadClock).run(
                        initial = match.session,
                        match = MatchInfo(match.homeTeam, match.awayTeam, match.name, match.playedOn, match.venue, match.kind.name, match.rules),
                        fileName = "video.${format.extension}", mimeType = format.mimeType,
                        bytes = VideoBytes(total) { inspector.open(video) },
                        // A match that was gone from the server is there again once the server confirmed it.
                        onSession = { session ->
                            change { state ->
                                state.copy(matches = state.matches.map { m -> if (m.localId == matchId) m.copy(session = session, gone = m.gone && !session.matchConfirmed) else m })
                            }
                        },
                        onProgress = { phase, done, all ->
                            // The engine sends or verifies only once the server opened or resumed this match's upload
                            // for this account: the server shows the match to it again.
                            if (phase == UploadPhase.SENDING || phase == UploadPhase.VERIFYING) markAccess(matchId, noAccess = false)
                            changeUpload(matchId) { it.copy(phase = phase, doneBytes = done, totalBytes = all) }
                        },
                        cancelled = { !job.isActive || stopRequested },
                        onConnection = { lost, sinceMs -> changeUpload(matchId) { it.copy(connectionLost = lost, waitingLong = sinceMs >= LONG_WAIT_MS) } },
                    )
                    // The analysis starts here, whatever screen is open. The check comes out together with the job, so a
                    // status screen that waits for the check finds the job and asks for no second one.
                    Result.success(check to if (job.isActive && !stopRequested) firstJob(api, check) else null)
                } catch (error: IOException) {
                    Result.failure(error)
                }
            }
            outcome.onSuccess { (check, analysis) ->
                change { state ->
                    state.copy(
                        upload = null,
                        // The server took the video of the match for this account, so it shows the match to it.
                        matches = state.matches.map { m ->
                            if (m.localId == matchId) m.copy(check = check, checkedAtMs = System.currentTimeMillis(), noAccess = false, analysis = analysis?.summary ?: m.analysis) else m
                        },
                    )
                }
            }.onFailure { error ->
                when (UploadRefusal.of(error)) {
                    UploadRefusal.NoAccess -> markAccess(matchId, noAccess = true)
                    UploadRefusal.UploadGone -> change { state -> state.copy(matches = state.matches.map { if (it.localId == matchId) it.lost() else it }) }
                    else -> {}
                }
                val sent = _state.value.matches.firstOrNull { it.localId == matchId }?.session?.sentBytes ?: 0
                _state.update { state ->
                    val current = (state.upload ?: UploadProgress(matchId)).copy(connectionLost = false, waitingLong = false)
                    state.copy(
                        upload = when (error) {
                            is UploadCancelled -> current.copy(running = false, phase = null, doneBytes = sent)
                            is UploadException -> current.copy(
                                running = false, phase = null, doneBytes = sent, failure = error.failure, serverCode = error.serverCode, refusal = UploadRefusal.of(error),
                            )
                            else -> current.copy(running = false, phase = null, doneBytes = sent, failure = UploadFailure.SERVER_UNREACHABLE)
                        }
                    )
                }
            }
        }
    }

    /** How long one question of the lists waits for its answer. A test waits less. */
    @Volatile internal var refreshTimeoutMs = REFRESH_TIMEOUT_MS

    /** The time a running upload waits on. A test puts its own clock here. */
    @Volatile internal var uploadClock = WaitClock()

    /** What a running upload says about itself. An upload whose account left can still speak once, and is then not on screen any more. */
    private fun changeUpload(matchId: String, transform: (UploadProgress) -> UploadProgress) =
        _state.update { state -> state.copy(upload = state.upload?.let { if (it.matchId == matchId) transform(it) else it }) }

    @Volatile private var stopRequested = false

    /** Stops the running upload at the next chunk boundary, or in the middle of a wait for the connection. The server keeps what it has. */
    private suspend fun stopUpload() {
        stopRequested = true
        uploadJob?.join()
        stopRequested = false
    }

    fun pauseUpload() {
        _state.update { it.copy(upload = it.upload?.copy(pausedByUser = true)) }
        viewModelScope.launch { stopUpload() }
    }

    // ----- Matches -----

    /**
     * Removes a match: stops its upload if one is running, has the server delete everything it
     * holds for the match (the record, the video or its unfinished part, the analyses and the
     * decisions) and then forgets the record. If the server did not delete it nothing is
     * forgotten, so the app never claims a deletion that did not happen.
     */
    fun removeMatch(matchId: String, onDone: () -> Unit) {
        viewModelScope.launch {
            if (_state.value.upload?.matchId == matchId) stopUpload()
            val match = _state.value.matches.firstOrNull { it.localId == matchId } ?: return@launch
            val failure = withContext(Dispatchers.IO) {
                try {
                    match.session.serverMatchId?.let { api().deleteMatch(it) }
                    null
                } catch (error: ApiException) {
                    when (error.code) {
                        // Only the server's own "no such match" means the match is already gone. Any
                        // other answer, a 404 from a wrong address included, deleted nothing.
                        "MATCH_NOT_FOUND" -> null
                        "UPLOAD_FINALIZING" -> RemovalFailure.VERIFYING
                        // The match is there and this account may not see it: nothing was deleted.
                        "NOT_A_MEMBER" -> RemovalFailure.NO_ACCESS
                        else -> RemovalFailure.REFUSED
                    }
                } catch (error: IOException) {
                    // No answer: the server may be off, or it deleted the match and the answer was lost.
                    RemovalFailure.UNCONFIRMED
                }
            }
            if (failure == null) {
                forget(match)
                onDone()
            } else {
                if (failure == RemovalFailure.NO_ACCESS) markAccess(matchId, noAccess = true)
                _state.update { it.copy(removalProblem = RemovalProblem(matchId, failure)) }
            }
        }
    }

    /**
     * Telefondan Kaldır: forgets a match the server does not show to this account. It stops the
     * match's upload if one runs and sends nothing to the server, so it claims no deletion there. The user's
     * video file stays on the phone, as with every removal.
     */
    fun removeFromPhone(matchId: String) {
        viewModelScope.launch {
            if (_state.value.upload?.matchId == matchId) stopUpload()
            _state.value.matches.firstOrNull { it.localId == matchId }?.let(::forget)
        }
    }

    private fun forget(match: MatchRecord) {
        // The thumbnail is the app's own derived file. The user's recording stays on the phone.
        match.video?.thumbnailPath?.let { File(it).delete() }
        change { state ->
            state.copy(
                matches = state.matches.filterNot { it.localId == match.localId },
                upload = state.upload?.takeUnless { it.matchId == match.localId },
                removalProblem = null,
            )
        }
    }

    fun clearRemovalFailure() = _state.update { it.copy(removalProblem = null) }

    // ----- Profile -----

    /**
     * Chooses the server of a debug build. A session belongs to the server that opened it, so the
     * choice waits for a logout: otherwise its token would go to the other address, in plain HTTP,
     * and that server's 401 would end a session that is still alive. It also
     * waits while an account call is on its way: a login sent to one server must not sign in a
     * session that then talks to the other.
     */
    fun setServerTarget(target: ServerTarget) = synchronized(accountLock) {
        if (session != null || _state.value.account.busy) return@synchronized
        val another = target != _state.value.settings.serverTarget
        changeDevice { it.copy(serverTarget = target) }
        _state.update { it.copy(serverTest = ServerTest.IDLE, serverConfigured = baseUrl(target).isNotBlank()) }
        // The register screen's server choice switches the server while the screen stays open.
        if (another) anotherServer()
    }

    // ----- The sign-up mode (slice B4) -----

    /**
     * A screen that shows the sign-up mode asked for it. Only from then on does a change of the server read the mode again:
     * before it, an address alone asks the server nothing, and the request lists the view model tests pin stay as they are.
     */
    @Volatile private var signupWanted = false

    /**
     * Reads health's sign-up mode for the start and register screens, which call this when they open. While a session is
     * signed in neither screen shows, and nothing goes out. The answer counts only for the address it was asked of: one
     * that arrives after the server changed is dropped. A failed read, or a mode this app does not know, leaves the
     * mode as it was, so the screens keep the texts of the last mode the server named, or the unread ones.
     */
    fun readSignupMode() {
        signupWanted = true
        if (session != null) return
        val address = baseUrl(_state.value.settings.serverTarget)
        if (address.isBlank()) return
        viewModelScope.launch {
            val mode = withContext(Dispatchers.IO) {
                try {
                    ApiClient(address).health().signup
                } catch (error: IOException) {
                    null
                } catch (error: org.json.JSONException) {
                    null
                }
            } ?: return@launch
            noteSignupMode(address, mode)
        }
    }

    /** Takes [mode] as the mode of the server at [address], unless the app talks to another server by now. */
    private fun noteSignupMode(address: String, mode: SignupMode) = _state.update { state ->
        if (baseUrl(state.settings.serverTarget) != address) state else state.copy(account = state.account.copy(signup = mode))
    }

    /**
     * Another server: the mode the last one named no longer holds, and nor do the teams it sent. A screen that wanted
     * either gets it read again. setServerTarget runs only without a session, so its reset of the teams is defensive; the
     * test hook [baseUrlOverride] can change the address under a session.
     */
    private fun anotherServer() {
        _state.update { it.copy(account = it.account.copy(signup = null)) }
        if (signupWanted) readSignupMode()
        resetTeams()
        if (teamsWanted) loadTeams()
    }

    fun markWelcomeSeen() = changeDevice { it.copy(welcomeSeen = true) }

    /**
     * Marks a match the server does not show to this account (403 NOT_A_MEMBER), or clears the mark once the server
     * shows the match again. The mark is saved, so the lists show the refusal and not an older analysis state.
     */
    private fun markAccess(matchId: String, noAccess: Boolean) {
        if (_state.value.matches.none { it.localId == matchId && it.noAccess != noAccess }) return
        change { state -> state.copy(matches = state.matches.map { if (it.localId == matchId) it.copy(noAccess = noAccess) else it }) }
    }

    /** Remembers the last job state the analysis screens saw, so lists can show it offline. */
    fun rememberAnalysis(matchId: String, summary: AnalysisSummary?) = change { state ->
        state.copy(matches = state.matches.map { if (it.localId == matchId && it.analysis != summary) it.withAnalysis(summary) else it })
    }

    /** The round of [refreshMatches] that runs. */
    @Volatile private var refreshJob: Job? = null

    /**
     * The match on whose screens the person is, or null on every other screen. The app tells it with every step (VolleyStatApp):
     * a round takes no record away under an open screen, which would close without a word.
     */
    @Volatile var openMatch: String? = null

    /**
     * Asks the server for the matches of the account and brings the phone's records together with them (mergeServerMatches). Then it
     * asks by name about each match that stays here and is not in the answer, and about each file without a job, which gets its first
     * one here. The lists ask when they open and on every resume, and nothing asks while the app is in the background. A call during a
     * round changes nothing: the round reads the same matches.
     *
     * A server before 0.14 has no list. The round then asks about every match that waited for the server when the phone last looked:
     * a job that was queued or ran, and a file without a job.
     *
     * An answer counts only for the account that asked and for a match that still says what it said when the question left:
     * the status screen may know more by now, and a removed match does not come back. A failure shows nothing while the lists have
     * matches, because nobody asked for anything here, and the lists keep the last state the server gave.
     *
     * While the question about the data of app 0.7 is open nothing asks: the old data can hold the videos of these matches, and the
     * records of the account wait for it.
     */
    fun refreshMatches() {
        val token = session?.token ?: return
        if (refreshJob?.isActive == true || _state.value.account.legacy != null) return
        val api = api()
        refreshJob = viewModelScope.launch {
            suspend fun <T> question(ask: () -> T): Result<T> = withContext(Dispatchers.IO) {
                try {
                    Result.success(ask())
                } catch (error: IOException) {
                    Result.failure(error)
                } catch (error: JSONException) {
                    Result.failure(error)
                }
            }
            /** No answer came. The next question would wait as long for the same nothing. */
            fun Throwable?.lostConnection() = this is IOException && this !is ApiException

            _state.update { if (it.matchList == MatchList.FAILED) it.copy(matchList = MatchList.UNREAD) else it }
            val known = _state.value.matches
            val list = question { api.matches(refreshTimeoutMs) }
            if (session?.token != token) return@launch
            var unlisted = emptyList<String>()
            val listed = list.getOrNull()
            if (listed != null) {
                change { state ->
                    if (session?.token != token) return@change state
                    val upload = state.upload
                    val merged = mergeServerMatches(state.matches, known, listed, upload?.takeIf { it.running }?.matchId, openMatch)
                    unlisted = merged.ask
                    // The server has the whole video of an upload that stopped here, so nothing is left to say about how it stopped.
                    val arrived = upload?.running == false && merged.matches.any { it.localId == upload.matchId && it.check != null }
                    state.copy(matches = merged.matches, matchList = MatchList.READ, upload = if (arrived) null else upload)
                }
            } else {
                _state.update { if (session?.token != token || it.matchList == MatchList.READ) it else it.copy(matchList = MatchList.FAILED) }
                if (list.exceptionOrNull().lostConnection()) return@launch
            }

            for (id in unlisted) {
                val asked = _state.value.matches.firstOrNull { it.localId == id } ?: continue
                val matchId = asked.session.serverMatchId ?: continue
                val error = question { api.findMatch(matchId, refreshTimeoutMs) }.exceptionOrNull()
                if (session?.token != token) return@launch
                fun take(transform: (MatchRecord) -> MatchRecord) = change { state ->
                    if (session?.token != token || state.upload?.let { it.running && it.matchId == id } == true) state
                    else state.copy(matches = state.matches.map { if (it == asked) transform(it) else it })
                }
                when ((error as? ApiException)?.code) {
                    "NOT_A_MEMBER" -> take { it.copy(noAccess = true) }
                    "MATCH_NOT_FOUND" -> take { it.lost() }
                    else -> if (error.lostConnection()) return@launch
                }
            }

            // The list has the state of every job. Without it each one is asked about.
            fun waiting(match: MatchRecord) = match.status == MatchStatus.FILE_ACCEPTED || (listed == null && match.status == MatchStatus.ANALYZING)
            // One "no analyzer" speaks for every match of the round.
            var analyzer = true
            for (id in _state.value.matches.filter(::waiting).map { it.localId }) {
                val asked = _state.value.matches.firstOrNull { it.localId == id }?.takeIf(::waiting) ?: continue
                val videoId = asked.check?.videoId ?: continue
                val answer = question { jobOf(api, videoId, startIfMissing = analyzer, timeoutMs = refreshTimeoutMs) }
                if (session?.token != token) return@launch
                fun take(transform: (MatchRecord) -> MatchRecord) = change { state ->
                    if (session?.token != token) state
                    else state.copy(matches = state.matches.map { if (it.localId == id && it.check == asked.check && it.analysis == asked.analysis) transform(it) else it })
                }
                val error = answer.exceptionOrNull()
                val job = answer.getOrNull()
                when {
                    job != null -> if (job.summary != asked.analysis) take { it.withAnalysis(job.summary) }
                    (error as? ApiException)?.code == "NOT_A_MEMBER" -> take { it.copy(noAccess = true) }
                    (error as? ApiException)?.code == "MODEL_NOT_CONFIGURED" -> analyzer = false
                    error.lostConnection() -> return@launch
                }
            }
        }
    }

    // ----- Analysis, review and report of the open match -----

    private val _analysis = MutableStateFlow(AnalysisUi())
    val analysis: StateFlow<AnalysisUi> = _analysis.asStateFlow()
    @Volatile private var watchJob: Job? = null

    private fun videoIdOf(matchId: String) = _state.value.matches.firstOrNull { it.localId == matchId }?.check
        ?.takeIf { it.status == VideoCheck.READY }?.videoId

    /**
     * The one way to a job: the job the video has, or a new one with [startIfMissing]. The upload, the status screen and
     * the lists can ask at the same moment, so all of them name the first job of a video with the same key: the server
     * keeps the keys per video and answers every one of them with one job. [restartKey] asks for a new job after one that
     * ended without a result.
     */
    private fun jobOf(api: ApiClient, videoId: String, startIfMissing: Boolean, restartKey: String? = null, timeoutMs: Int = 60_000): AnalysisJob? =
        if (restartKey != null) api.startAnalysis(videoId, restartKey)
        else api.latestAnalysis(videoId, timeoutMs) ?: if (startIfMissing) api.startAnalysis(videoId, FIRST_JOB_KEY, timeoutMs) else null

    /**
     * The job of a video the server has just accepted, or null when there is none: the server has no analyzer, or the
     * request failed. The upload is done all the same, and the status screen or the next look at the lists asks again.
     */
    private fun firstJob(api: ApiClient, check: VideoCheck): AnalysisJob? {
        val videoId = check.videoId.takeIf { check.status == VideoCheck.READY } ?: return null
        return try {
            jobOf(api, videoId, startIfMissing = true)
        } catch (error: IOException) {
            null
        } catch (error: JSONException) {
            null
        }
    }

    /** The server answered about the match's job, so it shows the match to this account. */
    private fun publish(matchId: String, job: AnalysisJob?) {
        _analysis.update { if (it.matchId == matchId) it.withJob(job) else it }
        rememberAnalysis(matchId, job?.summary)
        markAccess(matchId, noAccess = false)
    }

    /**
     * Follows the job of a match while its screen is open: asks for one if the video never had
     * one, then polls while the server is still working. Only the server's own states are shown.
     */
    fun watchAnalysis(matchId: String, startIfMissing: Boolean = true) = watch(matchId, startIfMissing, startNow = false)

    /**
     * The retry button of the status screen. A new job is asked for only when the last one ended
     * without a result or the video has none. After a lost connection the app asks again for the
     * job it was following: a new job there would replace one the user may already have reviewed.
     */
    fun restartAnalysis(matchId: String) {
        val ui = _analysis.value.takeIf { it.matchId == matchId }
        val ended = ui?.job?.state == AnalysisSummary.FAILED || ui?.job?.state == AnalysisSummary.CANCELLED
        val startNow = ui != null && (ui.jobLoad == JobLoad.NO_JOB || (ui.jobLoad == JobLoad.READY && ended))
        _analysis.update { if (it.matchId == matchId) it.copy(jobLoad = JobLoad.LOADING) else it }
        watch(matchId, startIfMissing = true, startNow = startNow)
    }

    private fun watch(matchId: String, startIfMissing: Boolean, startNow: Boolean) {
        if (_analysis.value.matchId != matchId) _analysis.value = AnalysisUi(matchId = matchId)
        watchJob?.cancel()
        val videoId = videoIdOf(matchId) ?: return
        watchJob = viewModelScope.launch {
            // One key for the whole watch: when the answer to a start request is lost, the retry
            // gets the same job back instead of a second analysis.
            var restartKey = if (startNow) UUID.randomUUID().toString() else null
            while (isActive) {
                val outcome = withContext(Dispatchers.IO) {
                    try {
                        Result.success(jobOf(api(), videoId, startIfMissing, restartKey))
                    } catch (error: IOException) {
                        Result.failure(error)
                    }
                }
                val job = outcome.getOrNull()
                val error = outcome.exceptionOrNull()
                when {
                    // An answer the server would repeat ends the watch. Only a lost connection is tried again.
                    jobRefused(matchId, error) != null -> return@launch
                    error != null -> _analysis.update { if (it.matchId == matchId) it.copy(jobLoad = JobLoad.UNREACHABLE) else it }
                    else -> {
                        restartKey = null
                        publish(matchId, job)
                    }
                }
                if (error == null && job?.running != true) return@launch
                delay(if (error != null) 5_000 else 2_000)
            }
        }
    }

    /** Takes down an answer to the read of the job that the server would repeat, and names it. Null when the next read can bring another one. */
    private fun jobRefused(matchId: String, error: Throwable?): JobLoad? {
        val refusal = when ((error as? ApiException)?.code) {
            "MODEL_NOT_CONFIGURED" -> JobLoad.NO_ANALYZER
            "VIDEO_NOT_FOUND", "VIDEO_NOT_READY", "VIDEO_FILE_MISSING" -> JobLoad.VIDEO_MISSING
            "NOT_A_MEMBER" -> JobLoad.NO_ACCESS
            else -> return null
        }
        // The job is gone, and with it what belonged to it: a list without a job can not be corrected.
        _analysis.update { if (it.matchId == matchId) it.withJob(null).copy(jobLoad = refusal) else it }
        if (refusal == JobLoad.NO_ACCESS) markAccess(matchId, noAccess = true)
        return refusal
    }

    fun stopWatchingAnalysis() {
        watchJob?.cancel()
    }

    /** The cards the review asks the server for: the winner questions alone, or the detail questions with them. */
    private val cardScope get() = if (_state.value.detailQuestions == true) "ALL" else "SCORE"

    /**
     * Whether the review also asks for the type of a point and its player. The account keeps the answer. Cards that are
     * already there are read again for it; without cards the review reads them when it opens.
     */
    fun setDetailQuestions(asked: Boolean) {
        change { it.copy(detailQuestions = asked) }
        // A read that is on its way asked with the old choice, and its cards will not be shown.
        if (_analysis.value.run { deck != null || readingCards }) loadReview(keepCursor = true)
    }

    /** Counts the reads of the cards. A read takes its number when it leaves. */
    private val cardReadNumbers = AtomicLong()

    /** Whether the cards of read [number], asked for with [scope], may take the place of the ones on the screen. */
    private fun AnalysisUi.takesCards(number: Long, scope: String) = number > cardReads.settled && scope == cardScope

    /**
     * Loads the cards and puts the cursor on the first one that still needs an answer. With [atRally] the winner question of
     * that rally comes up, answered or not. With [atScoreStop] the winner question of the rally comes up that the set score
     * stops at now; when nothing stops it any more, the first card that needs an answer. A read that fails leaves this goal to
     * the next one, until the person goes on without it. [screen] is the review's back stack entry.
     *
     * With [keepCursor] the card on screen stays on screen, wherever the new cards put it; when it is gone, the winner question
     * of its rally takes its place, and when the rally is gone too, the first card that needs an answer.
     */
    fun loadReview(keepCursor: Boolean = false, atRally: String? = null, atScoreStop: Boolean = false, screen: String? = null) {
        _analysis.update { current ->
            when {
                !keepCursor -> current.copy(reviewGoal = ReviewGoal(screen, atRally, atScoreStop), reviewOpenedOn = null)
                // The goal of another review, which was left before its cards came, is not where this one goes.
                screen != null && current.reviewGoal?.screen != screen -> current.copy(reviewGoal = null)
                else -> current
            }
        }
        readCards()
    }

    /** One read of the cards for [loadReview]. [said] is what the screen says beside the new cards: why it had to read them again. */
    private fun readCards(said: ReviewProblem? = null) {
        val ui = _analysis.value
        val matchId = ui.matchId ?: return
        val jobId = ui.job?.id ?: return
        val scope = cardScope
        val number = cardReadNumbers.incrementAndGet()
        _analysis.update { if (it.matchId == matchId && it.job?.id == jobId) it.copy(cardReads = it.cardReads.copy(asked = number)) else it }
        viewModelScope.launch {
            val deck = withContext(Dispatchers.IO) { runCatching { api().reviewCards(jobId, scope) }.getOrNull() }
            _analysis.update { current ->
                // The cards belong to the match and the job they were asked for. By the time a slow
                // answer arrives another match may be open, and its screen must never get these cards.
                if (current.matchId != matchId || current.job?.id != jobId) return@update current
                // The person switched the detail questions while these cards were on their way, or answered a card, or a newer
                // read came first. The read that belongs to that brings the right ones, and these must not take their place.
                if (!current.takesCards(number, scope)) return@update current
                val reads = current.cardReads.copy(settled = number, failed = deck == null)
                if (deck == null) return@update current.copy(cardReads = reads, reviewProblem = ReviewProblem.LOAD_FAILED)
                fun indexOf(found: (ReviewCard) -> Boolean) = deck.cards.indexOfFirst(found).takeIf { it >= 0 }
                val shown = current.card
                val goal = current.reviewGoal
                val cursor = when {
                    goal?.atRally != null -> indexOf { it.rallyId == goal.atRally && it.questionType == ReviewCard.RALLY_WINNER }
                    goal?.atScoreStop == true -> deck.tally().stop?.let { stop -> indexOf { it.id == stop.id } }
                    goal != null || current.deck == null -> null
                    // Past the last card stays past the last card.
                    shown == null -> deck.cards.size
                    // A correction renumbers the rallies, so the card is found by what it is and not by where it
                    // was. A card that left the deck gives way to the winner question of its own rally: the place
                    // it stood at may now hold the card of another rally.
                    else -> indexOf { it.id == shown.id } ?: indexOf { it.rallyId == shown.rallyId && it.questionType == ReviewCard.RALLY_WINNER }
                } ?: indexOf { it.open } ?: deck.cards.size
                current.withoutGoal().copy(deck = deck, cursor = cursor, cardReads = reads, reviewProblem = said)
            }
        }
    }

    /** Asks again for what the review screen is missing: the job first, then its cards. The cards then come up where the failed read would have put them. */
    fun retryReview(matchId: String) {
        val ui = _analysis.value
        if (ui.matchId != matchId || ui.job == null) {
            watchAnalysis(matchId, startIfMissing = false)
        } else {
            _analysis.update { it.copy(reviewProblem = null) }
            readCards()
        }
    }

    fun moveReview(step: Int) = _analysis.update {
        // What was said about one card ends with it. Cards that did not come are a matter of every card, and of the end.
        val problem = if (it.cardReads.failed) ReviewProblem.LOAD_FAILED else null
        it.withoutGoal().copy(cursor = (it.cursor + step).coerceIn(0, it.deck?.cards?.size ?: 0), reviewProblem = problem)
    }

    /**
     * The decision that is on its way, with its idempotency key. The same decision sent again
     * reuses the key, so a decision whose answer was lost is answered from the server's record
     * instead of being refused as a stale version.
     */
    @Volatile private var pendingDecision: Pair<String, String>? = null

    /** One winner, type or player, from the review or from a mark. The caller keeps [key] for the retry of the same decision. */
    private suspend fun sendDecision(cardId: String, selection: String, version: Int, key: String): Result<AnalysisJob> = withContext(Dispatchers.IO) {
        try {
            Result.success(api().decide(cardId, selection, version, key))
        } catch (error: IOException) {
            Result.failure(error)
        }
    }

    /** One tap is one decision: it is saved at once and the next open card comes up. */
    fun answerReview(selection: String) {
        val ui = _analysis.value
        val card = ui.card ?: return
        val matchId = ui.matchId ?: return
        val jobId = ui.job?.id ?: return
        if (ui.saving) return
        val decision = "${card.id}|$selection|${card.version}"
        val key = pendingDecision?.takeIf { it.first == decision }?.second ?: UUID.randomUUID().toString().also { pendingDecision = decision to it }
        _analysis.update { it.withoutGoal().copy(saving = true, reviewProblem = null) }
        viewModelScope.launch {
            val decided = sendDecision(card.id, selection, card.version, key)
            val job = decided.getOrElse { error ->
                // A refusal is the server's final word on this key. A lost connection is not: the
                // server may have stored the decision, so the key is kept for the retry.
                if (error is ApiException) pendingDecision = null
                // Both mean that this phone shows cards the server no longer has. Sending the same answer again can not help, reading them can.
                val moved = when ((error as? ApiException)?.code) {
                    "REVIEW_STALE_VERSION" -> ReviewProblem.STALE
                    "CARD_NOT_FOUND" -> ReviewProblem.CARD_GONE
                    else -> null
                }
                _analysis.update { if (it.matchId == matchId) it.copy(saving = false, reviewProblem = moved ?: ReviewProblem.SAVE_FAILED) else it }
                if (moved != null && _analysis.value.matchId == matchId) readCards(said = moved)
                return@launch
            }
            // The decision is stored from here on, whatever happens to the reload of the cards.
            publish(matchId, job)
            val scope = cardScope
            // Every read that left before this moment can still hold the question as it was. This one can not.
            val before = cardReadNumbers.get()
            val number = cardReadNumbers.incrementAndGet()
            _analysis.update { if (it.matchId == matchId && it.job?.id == jobId) it.copy(cardReads = it.cardReads.copy(asked = number, settled = before)) else it }
            val deck = withContext(Dispatchers.IO) { runCatching { api().reviewCards(jobId, scope) }.getOrNull() }
            _analysis.update { current ->
                if (current.matchId != matchId || current.job?.id != jobId) return@update current
                val newest = current.takesCards(number, scope)
                // The screen still shows the card as it was. The key stays, so the same tap again is
                // answered from the server's record.
                if (deck == null && newest) {
                    return@update current.copy(saving = false, cardReads = current.cardReads.copy(settled = number, failed = true), reviewProblem = ReviewProblem.LOAD_FAILED)
                }
                pendingDecision = null
                // As in readCards: the read that followed the switch brings the cards of now.
                if (scope != cardScope) return@update current.copy(saving = false)
                // A read that left after this one can arrive before it. Its cards know the answer too, and the review goes on from them.
                val cards = (if (newest) deck else current.deck) ?: return@update current.copy(saving = false)
                if (!newest && current.card?.id != card.id) return@update current.copy(saving = false)
                // The answer may have created follow-up cards right after this one; otherwise move on.
                val here = cards.cards.indexOfFirst { it.id == card.id }
                val next = cards.cards.withIndex().firstOrNull { (index, candidate) -> index > here && candidate.open }?.index ?: cards.cards.size
                val reads = if (newest) current.cardReads.copy(settled = number, failed = false) else current.cardReads
                current.copy(deck = cards, cursor = next, saving = false, cardReads = reads, reviewProblem = if (reads.failed) ReviewProblem.LOAD_FAILED else null)
            }
        }
    }

    // ----- Corrections of the rally list -----

    /** Reads the rally list of the open match's job. */
    fun loadRallies(matchId: String) {
        val ui = _analysis.value
        val jobId = ui.job?.id?.takeIf { ui.matchId == matchId } ?: return
        _analysis.update { it.copy(ralliesLoad = RalliesLoad.LOADING) }
        viewModelScope.launch {
            val read = withContext(Dispatchers.IO) { runCatching { api().rallies(jobId) } }
            val list = read.getOrNull()
            // No answer and a refusal are both failures of the connection or of the request. An answer that came
            // and can not be read as a list is another matter: asking again will not change it. Nor will asking
            // again for a match the server does not show to this account.
            val failure = when {
                (read.exceptionOrNull() as? ApiException)?.code == "NOT_A_MEMBER" -> RalliesLoad.NO_ACCESS
                read.exceptionOrNull() is IOException -> RalliesLoad.UNREACHABLE
                else -> RalliesLoad.OUTDATED
            }
            if (list != null) markAccess(matchId, noAccess = false) else if (failure == RalliesLoad.NO_ACCESS) markAccess(matchId, noAccess = true)
            if (list != null) rememberList(matchId, jobId, list)
            _analysis.update { current ->
                if (current.matchId != matchId || current.job?.id != jobId) return@update current
                when {
                    // A list the server no longer shows to this account is not shown either, and no correction is made on it.
                    failure == RalliesLoad.NO_ACCESS && list == null -> current.copy(ralliesLoad = failure, rallies = null)
                    list == null -> current.copy(ralliesLoad = failure)
                    else -> current.copy(rallies = newer(list, current.rallies), ralliesLoad = RalliesLoad.READY)
                }
            }
        }
    }

    /** Asks again for what a screen of the rally list is missing: the job first, then its list. */
    fun retryRallies(matchId: String) {
        val ui = _analysis.value
        if (ui.matchId != matchId || ui.job == null) watchAnalysis(matchId, startIfMissing = false) else loadRallies(matchId)
    }

    /** Two reads of the list can answer in the wrong order. The list never goes back to an older version. */
    private fun newer(read: RallyList, held: RallyList?) = if (held != null && held.version > read.version) held else read

    // Each correction says how it is recognised on a list: the ids of the rallies it leaves
    // there, or null when the list does not show it. That is how the app finds a correction
    // whose answer was lost.
    // Each also names the [screen] that sent it, by its back stack entry. The state carries the outcome
    // back to that screen (correctedOn and problemOn), also when Android rebuilt the activity meanwhile.

    fun addRally(startMs: Long, endMs: Long, screen: String? = null, onDone: () -> Unit = {}) =
        correct(screen, onDone, found = { list -> list.rallies.filter { !it.fromAnalyzer && it.startMs == startMs && it.endMs == endMs }.map { it.id }.ifEmpty { null } }) { api, jobId, version ->
            api.addRally(jobId, startMs, endMs, version)
        }

    fun moveRally(rallyId: String, startMs: Long, endMs: Long, screen: String? = null, onDone: () -> Unit = {}) =
        correct(screen, onDone, found = { list -> list.rallies.filter { it.id == rallyId && it.startMs == startMs && it.endMs == endMs }.map { it.id }.ifEmpty { null } }) { api, _, version ->
            api.moveRally(rallyId, startMs, endMs, version)
        }

    /** The later part keeps the id of the rally and starts where the cut was made. The new part ends there. */
    fun splitRally(rallyId: String, atMs: Long, screen: String? = null, onDone: () -> Unit = {}) =
        correct(screen, onDone, found = { list ->
            list.rallies.firstOrNull { it.id == rallyId && it.startMs == atMs }?.let { later -> listOfNotNull(list.rallies.firstOrNull { it.endMs == atMs }?.id, later.id) }
        }) { api, _, version -> api.splitRally(rallyId, atMs, version) }

    /** The rally stays and starts where the rally before it started. */
    fun mergeWithPrevious(rallyId: String, screen: String? = null, onDone: () -> Unit = {}) {
        val before = _analysis.value.rallies?.rallies.orEmpty()
        val startOfPrevious = before.firstOrNull { it.id == rallyId }?.let { rally -> before.firstOrNull { it.sequence == rally.sequence - 1 } }?.startMs
        correct(screen, onDone, found = { list -> list.rallies.filter { startOfPrevious != null && it.id == rallyId && it.startMs == startOfPrevious }.map { it.id }.ifEmpty { null } }) { api, _, version ->
            api.mergeWithPrevious(rallyId, version)
        }
    }

    /** The user's statement that the list holds every rally of the video, for the list that is on screen. */
    fun confirmRallyList(screen: String? = null, onDone: () -> Unit = {}) =
        correct(screen, onDone, found = { list -> emptyList<String>().takeIf { list.confirmed } }) { api, jobId, version ->
            Correction(emptyList(), emptyList(), api.confirmRallyList(jobId, version))
        }

    /**
     * Sets the rule the server counts the sets of the open match with. The server recounts the
     * list and moves it on, so a confirmation given under the old rule lapses. Answers and
     * corrections stay, so the cards are not read again. A lost answer is found on the list: the
     * list names the rule it was counted with.
     */
    fun changeMatchRules(rules: MatchRules, screen: String? = null, onDone: () -> Unit = {}) {
        val matchId = _analysis.value.matchId ?: return
        val serverMatchId = _state.value.matches.firstOrNull { it.localId == matchId }?.session?.serverMatchId ?: return
        // The request names the rule of the list the app last read: the one the list on screen was counted with.
        val seen = _analysis.value.rallies?.rules ?: return
        correct(screen, onDone, found = { list -> emptyList<String>().takeIf { list.rules == rules } }, readsCards = false) { api, _, _ ->
            api.putMatchRules(serverMatchId, rules, seen)
            Correction(emptyList(), emptyList(), job = null)
        }
    }

    fun clearCorrectionProblem() = _analysis.update { it.copy(correctionProblem = null, overlapsRally = null, problemOn = null) }

    fun clearCorrected() = _analysis.update { it.copy(correctedOn = null) }

    /** What became of one correction, and the list that was read after it. */
    private class SentCorrection(val answer: Result<Correction>, val list: RallyList?, found: (RallyList) -> List<String>?) {
        val refusal = (answer.exceptionOrNull() as? ApiException)?.code
        /** The list, or the rule it was counted with, moved on since the screen read it. */
        val stale = refusal == "RALLY_LIST_STALE" || refusal == "MATCH_RULES_STALE"
        private val onList = if (answer.isFailure && (refusal == null || stale)) list?.let(found) else null
        val applied = answer.isSuccess || onList != null
        /** The rallies the correction left on the list. */
        val affected = answer.getOrNull()?.affected?.map { it.id } ?: onList.orEmpty()
        val job = answer.getOrNull()?.job
    }

    /** One correction request and the read of the list after it: the same steps for a screen ([correct]) and for the marks ([sendMarks]). */
    private suspend fun sendCorrection(jobId: String, version: Int, found: (RallyList) -> List<String>?, send: (ApiClient, String, Int) -> Correction): SentCorrection {
        val sent = withContext(Dispatchers.IO) {
            try {
                Result.success(send(api(), jobId, version))
            } catch (error: IOException) {
                Result.failure(error)
            } catch (error: JSONException) {
                // The server answered with something this app can not read. The list read below tells whether the correction was made.
                Result.failure(error)
            }
        }
        // The screen that sent the correction keeps the user until the last of these reads is over, so each of them waits the short wait.
        val reloaded = withContext(Dispatchers.IO) { runCatching { api().let { it.rallies(jobId, it.correctionTimeoutMs) } }.getOrNull() }
        return SentCorrection(sent, reloaded, found)
    }

    /**
     * Sends one correction made on the list that is on screen. Whatever the outcome, the list is
     * read again afterwards, so the screen shows what the server holds. A correction is never
     * sent a second time by the app.
     *
     * When no answer came, the app looks for the correction on the list it reads next ([found]).
     * A list version that moved on would not tell: a winner decision that was still on its way
     * moves it too. The app looks the same way when the server says that the list has moved on:
     * that is the answer to a second attempt whose first attempt got through unseen, and telling
     * the user to redo the correction would apply it to another rally.
     */
    private fun correct(
        screen: String?,
        onDone: () -> Unit,
        found: (RallyList) -> List<String>?,
        readsCards: Boolean = true,
        send: (ApiClient, String, Int) -> Correction,
    ) {
        val ui = _analysis.value
        val matchId = ui.matchId ?: return
        val jobId = ui.job?.id ?: return
        val list = ui.rallies ?: return
        if (ui.correcting) return
        _analysis.update { it.copy(correcting = true, correctionProblem = null, overlapsRally = null, correctedOn = null, problemOn = null) }
        viewModelScope.launch {
            val sent = sendCorrection(jobId, list.version, found, send)
            val reloaded = sent.list
            val refusal = sent.refusal
            val stale = sent.stale
            val applied = sent.applied
            if (reloaded != null) rememberList(matchId, jobId, reloaded)
            val problem = when {
                applied -> null
                refusal == null -> CorrectionProblem.UNREACHABLE
                // The list moved on and the list of now did not arrive: there is nothing to redo the correction on.
                stale && reloaded == null -> CorrectionProblem.UNREACHABLE
                stale -> CorrectionProblem.STALE
                else -> when (refusal) {
                    "RALLY_OVERLAP" -> CorrectionProblem.OVERLAP
                    "INVALID_INTERVAL", "SPLIT_POINT_OUTSIDE" -> CorrectionProblem.OUTSIDE
                    "LIST_NOT_READY" -> CorrectionProblem.NOT_READY
                    "MOCK_LIST_NOT_CONFIRMABLE" -> CorrectionProblem.DEMO
                    else -> CorrectionProblem.REFUSED
                }
            }
            val blocker = (sent.answer.exceptionOrNull() as? ApiException)?.takeIf { problem == CorrectionProblem.OVERLAP }?.details?.optString("rallyId")
            val affected = sent.affected
            val job = sent.job
            // The correction may have changed the cards as well. As after an answer, a read that left before now no longer counts.
            val before = cardReadNumbers.get()
            val number = cardReadNumbers.incrementAndGet()
            val scope = cardScope
            val read = if (applied && readsCards) withContext(Dispatchers.IO) { runCatching { api().let { it.reviewCards(jobId, scope, it.correctionTimeoutMs) } }.getOrNull() } else null
            var shown = false
            _analysis.update { current ->
                if (current.matchId != matchId || current.job?.id != jobId) return@update current
                shown = true
                val rallies = when {
                    reloaded != null -> newer(reloaded, current.rallies)
                    // The server applied the correction and the list of now did not arrive. The list in
                    // memory is the one from before the correction, so it is not shown as the list.
                    applied -> null
                    else -> current.rallies
                }
                val deck = read?.takeIf { current.takesCards(number, scope) }
                val reads = when {
                    deck != null -> CardReads(asked = maxOf(current.cardReads.asked, number), settled = number)
                    applied && readsCards -> current.cardReads.copy(settled = maxOf(current.cardReads.settled, before))
                    else -> current.cardReads
                }
                val cursor = deck?.cards?.let { cards ->
                    fun indexOf(found: (ReviewCard) -> Boolean) = cards.indexOfFirst(found).takeIf { it >= 0 }
                    // The corrected rally asks its question first. When it has nothing to ask, the
                    // review stays on that rally, and without a corrected rally on the card it showed.
                    indexOf { it.open && it.rallyId in affected }
                        ?: indexOf { it.rallyId in affected && it.questionType == ReviewCard.RALLY_WINNER }
                        ?: current.card?.let { shown -> indexOf { it.id == shown.id } }
                        ?: indexOf { it.open } ?: cards.size
                }
                // A person who corrects a rally from its card has gone on with that card, whether the new cards came or not.
                val goneOn = applied && readsCards
                // The job of the answer comes to the screen together with its list. A job that ran ahead of
                // the list would make the list look old, and the editor would show "loading" over its video.
                (if (goneOn) current.withoutGoal() else current).copy(
                    job = job ?: current.job, cardReads = reads,
                    rallies = rallies, ralliesLoad = if (reloaded == null) RalliesLoad.UNREACHABLE else RalliesLoad.READY,
                    deck = deck ?: current.deck, cursor = cursor ?: current.cursor,
                    correcting = false, correctionProblem = problem,
                    overlapsRally = rallies?.rallies?.firstOrNull { it.id == blocker }?.sequence,
                    correctedOn = screen.takeIf { applied }, problemOn = screen.takeUnless { applied },
                )
            }
            if (shown && job != null) rememberAnalysis(matchId, job.summary)
            if (applied && shown) {
                if (job == null) watch(matchId, startIfMissing = false, startNow = false)
                onDone()
            }
        }
    }

    // ----- The rallies a person marks while watching (model/Marking.kt) -----

    private fun markingOf(matchId: String) = _state.value.matches.firstOrNull { it.localId == matchId }?.marking

    private fun AppUiState.withMarking(matchId: String, transform: (Marking) -> Marking) =
        copy(matches = matches.map { match -> if (match.localId == matchId && match.marking != null) match.copy(marking = transform(match.marking)) else match })

    /**
     * What a tap of the marking screen does to the marks of [matchId]. A tap the rules refuse changes nothing and returns null.
     * Everything a tap changes is on the disk when this returns: a phone that ends the app loses no mark.
     */
    fun mark(matchId: String, tap: (Marking) -> Marking?): Marking? {
        val held = markingOf(matchId) ?: return null
        val next = tap(held) ?: return null
        if (next != held) change { it.withMarking(matchId) { next } }
        return next
    }

    /**
     * The marking screen opens, at [atMs] of the video or where the person stopped. A serve without an end comes before both: the
     * rally it opened reaches at most to the next one of the list, so at a place behind that nobody could end it.
     */
    fun openMarking(matchId: String, atMs: Long? = null) {
        val match = _state.value.matches.firstOrNull { it.localId == matchId } ?: return
        val ui = _analysis.value.takeIf { it.matchId == matchId }
        val stored = match.marking ?: Marking(durationMs = match.check?.durationMs ?: 0)
        val list = ui?.rallies?.let { list -> ui.job?.let { stored.withList(it.id, list) } } ?: stored
        val opened = list.released().let { if (atMs == null) it else it.copy(atMs = it.openServeMs ?: atMs) }
        if (opened != match.marking) change { state -> state.copy(matches = state.matches.map { if (it.localId == matchId) it.copy(marking = opened) else it }) }
    }

    /** Keeps what the server's list holds now beside the marks, so that the marking screen opens and marks without a connection. */
    private fun rememberList(matchId: String, jobId: String, list: RallyList) {
        mark(matchId) { it.withList(jobId, list) }
    }

    /** The match screens on which the marks may go to the server, by match, and how many of them a person marks on right now. */
    private val markScreens = mutableMapOf<String, Int>()
    private var markingOpen = 0
    @Volatile private var markJob: Job? = null
    private var markJobOf: String? = null
    /** A new mark, or a screen that opened: a wait of the queue ends. */
    private val markWake = Channel<Unit>(Channel.CONFLATED)
    /** The server's list moved on with a mark, and the screens that read the list, the cards or the report have not read it again. */
    private var marksWentThrough = false
    /** Tests shorten the waits between two tries with this. */
    internal var markWaitsMs = listOf(10_000L, 30_000L, 60_000L)

    /**
     * A screen of the match is open on which its marks may go to the server: the marking screen itself ([marking]), the rally list,
     * the status and the report. The review, the range editor and the rule screen are none of them. They work on the list they
     * show, so the queue finishes the mark it is at and rests there.
     */
    fun marksMayGo(matchId: String, marking: Boolean = false) {
        markScreens[matchId] = (markScreens[matchId] ?: 0) + 1
        if (marking) markingOpen++
        sendMarks(matchId)
    }

    /** That screen closed. */
    fun marksRest(matchId: String, marking: Boolean = false) {
        val left = (markScreens[matchId] ?: 0) - 1
        if (left > 0) markScreens[matchId] = left else markScreens -= matchId
        if (!marking) return
        markingOpen = maxOf(0, markingOpen - 1)
        // Marks went through while the person was marking, and the screen below shows the numbers from before them.
        if (markingOpen == 0 && marksWentThrough && matchId in markScreens) sendMarks(matchId)
    }

    /** Sends the marks that may go, one after the other. A call while the queue runs only ends a wait of it. */
    fun sendMarks(matchId: String) {
        if (markJob?.isActive == true && markJobOf == matchId) {
            markWake.trySend(Unit)
            return
        }
        markJob?.cancel()
        markJobOf = matchId
        // The screen that opens reads the job of its match in the same moment. Marks that wait for a job can not wait for the screen.
        if (_analysis.value.matchId != matchId && markingOf(matchId)?.next != null) watchAnalysis(matchId, startIfMissing = false)
        markJob = viewModelScope.launch { runMarks(matchId) }
    }

    /** What became of the mark the queue was at. AGAIN: the app knows more now, so the same mark can go at once. */
    private enum class MarkEnd { THROUGH, REFUSED, AGAIN, NO_ANSWER, NO_JOB, NOT_TAKEN, VIDEO_GONE, NO_ACCESS }

    /** What the app knows about the match, as far as it decides whether its marks can go. */
    private data class MarkGround(val open: Boolean, val job: Triple<String, String, Boolean>?, val hidden: Boolean)

    private fun markGround(matchId: String, ui: AnalysisUi, state: AppUiState) = MarkGround(
        ui.matchId == matchId, ui.job?.let { Triple(it.id, it.state, it.offersMarking) }, state.matches.any { it.localId == matchId && it.noAccess },
    )

    private suspend fun runMarks(matchId: String) {
        fun here() = _analysis.value.matchId == matchId && matchId in markScreens
        fun say(change: (AnalysisUi) -> AnalysisUi) = _analysis.update { if (it.matchId == matchId) change(it) else it }
        // What woke the queue that ran before this one is no news to this one.
        markWake.tryReceive()
        var failures = 0
        var again = 0
        // Every reason that holds the marks back can end: an operator gives the match or its video back, somebody starts a new
        // analysis. What the app has in memory does not hear of it, so a queue that starts there asks the server once.
        var ask = true
        try {
            while (here()) {
                if (markingOf(matchId)?.next == null) {
                    // Where nothing waits, nothing holds a mark back either.
                    say { it.copy(markTrouble = null) }
                    if (!marksWentThrough || markingOpen > 0) break
                    say { it.copy(sendingMarks = true, correcting = true) }
                    readAfterMarks(matchId)
                    say { it.copy(sendingMarks = false, correcting = false) }
                    // A mark can have come while that was read.
                    continue
                }
                // A correction of the person comes first. It works on the list it was made on.
                if (_analysis.value.correcting) {
                    _analysis.first { it.matchId != matchId || !it.correcting }
                    continue
                }
                say { it.copy(sendingMarks = true) }
                val end = sendMark(matchId, ask)
                // A question that got lost is still open.
                if (end != MarkEnd.NO_ANSWER) ask = false
                say { it.copy(correcting = false) }
                if (end == MarkEnd.AGAIN && ++again < MARK_TRIES) continue
                again = 0
                when (end) {
                    MarkEnd.THROUGH, MarkEnd.REFUSED -> {
                        failures = 0
                        if (end == MarkEnd.THROUGH) marksWentThrough = true
                        say { it.copy(markTrouble = null) }
                    }
                    MarkEnd.AGAIN, MarkEnd.NO_ANSWER, MarkEnd.NO_JOB -> {
                        // The screens read the job when they open, and that takes a moment. Only a read that failed is a trouble.
                        val trouble = end != MarkEnd.NO_JOB || _analysis.value.jobLoad == JobLoad.UNREACHABLE
                        say { it.copy(sendingMarks = false, markTrouble = if (trouble) MarkTrouble.RETRYING else it.markTrouble) }
                        val wait = markWaitsMs[minOf(failures++, markWaitsMs.lastIndex)]
                        withTimeoutOrNull(wait) { if (end == MarkEnd.NO_JOB) somethingChanged(matchId) else markWake.receive() }
                    }
                    MarkEnd.NOT_TAKEN, MarkEnd.VIDEO_GONE, MarkEnd.NO_ACCESS -> {
                        val trouble = when (end) {
                            MarkEnd.VIDEO_GONE -> MarkTrouble.VIDEO_GONE
                            // The server takes rallies, only not from this account. The screens say that with the match itself.
                            MarkEnd.NO_ACCESS -> null
                            else -> MarkTrouble.NOT_TAKEN
                        }
                        say { it.copy(sendingMarks = false, markTrouble = trouble) }
                        if (_analysis.value.job?.running != true) {
                            // Asking again gets the same answer until something happens, so the queue stands and lets no time tick. How the match
                            // stands after that only the server can say. A wake that came while the answer was on its way is waiting already:
                            // that answer can be older than it.
                            somethingChanged(matchId)
                            ask = true
                        } else if (withTimeoutOrNull(markWaitsMs.first()) { somethingChanged(matchId) } == null) {
                            // A run ends without a tap, and no screen but the status follows it. The queue looks for itself.
                            readJob(matchId)
                        }
                    }
                }
            }
        } finally {
            say { it.copy(sendingMarks = false, correcting = it.correcting && !it.sendingMarks) }
        }
    }

    /**
     * Waits until the app knows something else about the match, or until something wakes the queue: a screen opened, or the person came
     * back to the app or made a mark.
     */
    private suspend fun somethingChanged(matchId: String) = coroutineScope {
        val then = markGround(matchId, _analysis.value, _state.value)
        val change = launch { combine(_analysis, _state) { ui, state -> markGround(matchId, ui, state) }.first { it != then } }
        // A wake that comes in the same moment as a change stays in the channel for the next turn.
        select { change.onJoin {}; markWake.onReceive {} }
        change.cancel()
    }

    /** Why no mark of the match can go, as far as the app knows. Null when one can, or when the app has no job yet. */
    private fun heldBack(): MarkEnd? = _analysis.value.run {
        when {
            job != null -> MarkEnd.NOT_TAKEN.takeUnless { job.offersMarking }
            jobLoad == JobLoad.NO_ACCESS -> MarkEnd.NO_ACCESS
            jobLoad == JobLoad.VIDEO_MISSING -> MarkEnd.VIDEO_GONE
            else -> null
        }
    }

    /** The first mark that may go: its interval, and then its winner. With [ask] the server has the last word on what holds the marks back. */
    private suspend fun sendMark(matchId: String, ask: Boolean): MarkEnd {
        heldBack()?.let { known ->
            if (!ask) return known
            readJob(matchId)?.let { return it }
            heldBack()?.let { return it }
        }
        val job = _analysis.value.job ?: run {
            // The report reads no job by itself.
            if (watchJob?.isActive != true) watchAnalysis(matchId, startIfMissing = false)
            return MarkEnd.NO_JOB
        }
        val mark = markingOf(matchId)?.next ?: return MarkEnd.THROUGH
        // Written down before the request leaves: from here on the server may have the rally, whatever becomes of the app.
        mark(matchId) { marking -> marking.changeMark(mark.startMs) { it.copy(asked = true) } }
        _analysis.update { if (it.matchId == matchId) it.copy(correcting = true) else it }
        val waited = mark.rallyId?.takeIf { mark.jobId == job.id }
        val rallyId = waited ?: when (val placed = placeMark(matchId, job, mark)) {
            is Placed.At -> placed.rallyId
            is Placed.Not -> return placed.end
        }
        // Without a winner the interval is all there is to send: the review asks for the rest.
        if (mark.winner == null) return MarkEnd.THROUGH.also { mark(matchId) { marking -> marking.changeMark(mark.startMs) { null } } }
        return nameWinner(matchId, job.id, rallyId, mark, mark.winner, waited != null)
    }

    private sealed interface Placed {
        class At(val rallyId: String) : Placed
        class Not(val end: MarkEnd) : Placed
    }

    /** Puts the interval of [mark] on the list of [job]: the rally the server made of it, or why there is none. */
    private suspend fun placeMark(matchId: String, job: AnalysisJob, mark: RallyMark): Placed {
        fun found(list: RallyList) = list.rallies.firstOrNull { !it.fromAnalyzer && it.startMs == mark.startMs && it.endMs == mark.endMs }?.id
        if (mark.asked) {
            // A request for it has left the phone before, and nobody knows what came of it. The list does.
            val read = readList(matchId, job.id)
            val list = read.getOrElse { return Placed.Not(endOf(matchId, it) ?: MarkEnd.NO_ANSWER) }
            found(list)?.let { rallyId ->
                rememberRally(matchId, job.id, mark, rallyId, list, answer = null)
                // The job on the phone is the one from before the lost answer.
                readJob(matchId)
                return Placed.At(rallyId)
            }
        }
        // The answer to a decision moves the list on and carries the new version in its job, so no read is needed between two marks.
        val version = maxOf(markingOf(matchId)?.takeIf { it.jobId == job.id }?.listVersion ?: 0, job.rallyListVersion)
        val sent = sendCorrection(job.id, version, found = { list -> found(list)?.let(::listOf) }) { api, jobId, at -> api.addRally(jobId, mark.startMs, mark.endMs, at) }
        // On an overlap too: the rally in the way can be this mark, sent by a try whose answer was lost.
        val rallyId = sent.list?.let(::found) ?: sent.affected.firstOrNull()
        if (rallyId != null) {
            rememberRally(matchId, job.id, mark, rallyId, sent.list, sent.job)
            if (sent.job == null) readJob(matchId)
            return Placed.At(rallyId)
        }
        sent.list?.let { takeList(matchId, job.id, it) }
        val error = sent.answer.exceptionOrNull() ?: return Placed.Not(MarkEnd.NO_ANSWER)
        return Placed.Not(
            when {
                sent.stale -> if (sent.list == null) MarkEnd.NO_ANSWER else MarkEnd.AGAIN
                sent.refusal == "JOB_NOT_REVIEWABLE" || sent.refusal == "VIDEO_FILE_MISSING" -> readJob(matchId) ?: MarkEnd.NOT_TAKEN
                else -> endOf(matchId, error) ?: MarkEnd.REFUSED.also {
                    mark(matchId) { marking -> marking.changeMark(mark.startMs) { it.copy(refused = sent.refusal) } }
                }
            }
        )
    }

    /** What the failure of any request of the queue says about the whole match. Null when the server refused this one mark. */
    private suspend fun endOf(matchId: String, error: Throwable): MarkEnd? {
        val refusal = (error as? ApiException)?.takeIf { it.refusesTheRequest } ?: return MarkEnd.NO_ANSWER
        return when {
            // The same word as an answer to the read of the job, so every screen of the match shows the same.
            refusal.code == "NOT_A_MEMBER" -> MarkEnd.NO_ACCESS.also { jobRefused(matchId, error) }
            // The video has another job, or the server no longer knows this one. The mark belongs to the video and goes to the newest.
            refusal.code == "JOB_NOT_CURRENT" || (refusal.status == 404 && refusal.code != "CARD_NOT_FOUND") -> readJob(matchId) ?: MarkEnd.AGAIN
            else -> null
        }
    }

    /** Answers the winner question of the rally the server made of [mark]. [waited]: an earlier try made the rally, so a person can have corrected it since. */
    private suspend fun nameWinner(matchId: String, jobId: String, rallyId: String, mark: RallyMark, winner: String, waited: Boolean): MarkEnd {
        fun through() = mark(matchId) { marking -> marking.changeMark(mark.startMs) { null } }
        val read = withContext(Dispatchers.IO) { runCatching { api().let { it.reviewCards(jobId, "SCORE", it.correctionTimeoutMs) } } }
        val deck = read.getOrElse { return endOf(matchId, it) ?: MarkEnd.NO_ANSWER }
        val card = deck.cards.firstOrNull { it.rallyId == rallyId && it.questionType == ReviewCard.RALLY_WINNER }
        // The winner was named for this end, and a rally whose end moved asks again (ADR-0114). The list is read after the cards:
        // a correction that comes in between makes the version of the card an old one, and the server refuses the answer.
        val sameEnd = card?.open != true || !waited ||
            readList(matchId, jobId).getOrElse { return endOf(matchId, it) ?: MarkEnd.NO_ANSWER }.rallies.any { it.id == rallyId && it.endMs == mark.endMs }
        if (card == null || !card.open || !sameEnd) {
            // The rally left the list or has another end, or its question has an answer: the one of a try whose own answer was
            // lost, or one that a person gave elsewhere. The mark says nothing against any of them.
            through()
            readJob(matchId)
            return MarkEnd.THROUGH
        }
        val key = markingOf(matchId)?.marks?.firstOrNull { it.startMs == mark.startMs && it.refused == null }?.decisionKey ?: UUID.randomUUID().toString()
        mark(matchId) { marking -> marking.changeMark(mark.startMs) { it.copy(decisionKey = key) } }
        val decided = sendDecision(card.id, winner, card.version, key)
        val job = decided.getOrElse { error ->
            val refusal = (error as? ApiException)?.code
            if (refusal == "REVIEW_STALE_VERSION" || refusal == "CARD_NOT_FOUND") {
                mark(matchId) { marking -> marking.changeMark(mark.startMs) { it.copy(decisionKey = null) } }
                return MarkEnd.AGAIN
            }
            // Without an answer the server may have stored the decision, so the key stays for the next try. After a refusal the
            // interval is on the list, and the review asks for its winner.
            return endOf(matchId, error) ?: MarkEnd.THROUGH.also { through() }
        }
        _analysis.update { if (it.matchId == matchId) it.withJob(job) else it }
        change { state ->
            state.withMarking(matchId) { marking -> marking.changeMark(mark.startMs) { null }.copy(listVersion = maxOf(marking.listVersion, job.rallyListVersion)) }.withSummary(matchId, job)
        }
        return MarkEnd.THROUGH
    }

    private fun AppUiState.withSummary(matchId: String, job: AnalysisJob) =
        copy(matches = matches.map { if (it.localId == matchId) it.withAnalysis(job.summary).copy(noAccess = false) else it })

    /** The rally and the list that shows it go to the disk together: a mark that is on the list is never sent again. */
    private fun rememberRally(matchId: String, jobId: String, mark: RallyMark, rallyId: String, list: RallyList?, answer: AnalysisJob?) {
        _analysis.update { current ->
            if (current.matchId != matchId || current.job?.id != jobId) return@update current
            // The job of the answer comes to the screen together with its list, as after every correction.
            (if (answer != null) current.withJob(answer) else current).let { if (list != null) it.copy(rallies = newer(list, it.rallies), ralliesLoad = RalliesLoad.READY) else it }
        }
        change { state ->
            val marked = state.withMarking(matchId) { marking ->
                // Without the list the interval is taken all the same. The next read brings the rest.
                val known = if (list != null) marking.withList(jobId, list) else marking.withSpan(jobId, mark.span)
                known.changeMark(mark.startMs) { it.copy(jobId = jobId, rallyId = rallyId) }
            }
            if (answer != null) marked.withSummary(matchId, answer) else marked
        }
    }

    /** Shows a list the queue has read, on whatever screen of the match is open. */
    private fun takeList(matchId: String, jobId: String, list: RallyList) {
        _analysis.update { if (it.matchId == matchId && it.job?.id == jobId) it.copy(rallies = newer(list, it.rallies), ralliesLoad = RalliesLoad.READY) else it }
        rememberList(matchId, jobId, list)
    }

    private suspend fun readList(matchId: String, jobId: String): Result<RallyList> =
        withContext(Dispatchers.IO) { runCatching { api().let { it.rallies(jobId, it.correctionTimeoutMs) } } }.onSuccess { takeList(matchId, jobId, it) }

    /** Reads the newest job of the video, when the one in memory is behind. Null once it is there, else why the marks can not go. */
    private suspend fun readJob(matchId: String): MarkEnd? {
        val videoId = videoIdOf(matchId) ?: return MarkEnd.NO_ANSWER
        val read = withContext(Dispatchers.IO) { runCatching { api().let { it.latestAnalysis(videoId, it.correctionTimeoutMs) } } }
        val job = read.getOrElse { error ->
            return when (jobRefused(matchId, error)) {
                JobLoad.VIDEO_MISSING -> MarkEnd.VIDEO_GONE
                JobLoad.NO_ACCESS -> MarkEnd.NO_ACCESS
                else -> MarkEnd.NO_ANSWER
            }
        }
        publish(matchId, job)
        return if (job == null) MarkEnd.NOT_TAKEN else null
    }

    /** The marks are through. Whatever screen of the match is open shows the list, the cards and the report of now, once. */
    private suspend fun readAfterMarks(matchId: String) {
        marksWentThrough = false
        val jobId = _analysis.value.job?.id ?: return
        if (_analysis.value.currentRallies == null) readList(matchId, jobId)
        if (_analysis.value.deck != null) readCards()
        if (reportJob?.isActive == true || _analysis.value.report != null) loadReport(matchId)
    }

    private var reportJob: Job? = null

    fun loadReport(matchId: String) {
        val serverMatchId = _state.value.matches.firstOrNull { it.localId == matchId }?.session?.serverMatchId
        if (_analysis.value.matchId != matchId) _analysis.value = AnalysisUi(matchId = matchId)
        if (serverMatchId == null) {
            _analysis.update { it.copy(reportLoad = ReportLoad.NONE, report = null) }
            return
        }
        // The newest read is the one that counts: an older one can hold the report from before the last correction.
        reportJob?.cancel()
        reportJob = viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { runCatching { api().report(serverMatchId) } }
            // No answer and a refusal are failures of the connection or of the request. An answer that came and
            // can not be read as a report is the answer of another server version: asking again will not change it.
            // Nor will asking again for a match the server does not show to this account.
            val failure = when {
                (outcome.exceptionOrNull() as? ApiException)?.code == "NOT_A_MEMBER" -> ReportLoad.NO_ACCESS
                outcome.exceptionOrNull() is IOException -> ReportLoad.UNREACHABLE
                else -> ReportLoad.OUTDATED
            }
            if (outcome.getOrNull() != null) markAccess(matchId, noAccess = false) else if (failure == ReportLoad.NO_ACCESS) markAccess(matchId, noAccess = true)
            _analysis.update { current ->
                if (current.matchId != matchId) return@update current
                outcome.fold(
                    onSuccess = { report -> current.copy(report = report, reportLoad = if (report == null) ReportLoad.NONE else ReportLoad.READY) },
                    // A report the server no longer shows to this account leaves the screen; the players table reads it too.
                    onFailure = { if (failure == ReportLoad.NO_ACCESS) current.copy(reportLoad = failure, report = null) else current.copy(reportLoad = failure) },
                )
            }
        }
    }

    // ----- Teams and rosters (kept on the phone only) -----

    fun addTeam(name: String): Team? {
        val clean = name.trim().take(80)
        if (clean.length < 2 || _state.value.teams.any { it.name.equals(clean, ignoreCase = true) }) return null
        val team = Team(UUID.randomUUID().toString(), clean)
        change { it.copy(teams = it.teams + team) }
        return team
    }

    fun deleteTeam(teamId: String) = change { state ->
        state.copy(
            teams = state.teams.filterNot { it.id == teamId },
            // A draft keeps the typed name but no longer points at the removed team.
            draft = state.draft.copy(
                homeTeamId = state.draft.homeTeamId.takeUnless { it == teamId },
                awayTeamId = state.draft.awayTeamId.takeUnless { it == teamId },
            ),
        )
    }

    /** Adds a player. The number is optional; a number already used in the team is refused. */
    fun addPlayer(teamId: String, name: String, jersey: Int?): Boolean {
        val team = _state.value.teams.firstOrNull { it.id == teamId } ?: return false
        if (name.isBlank() && jersey == null) return false
        if (jersey != null && (jersey !in 1..99 || team.players.any { it.jersey == jersey })) return false
        val player = Player(UUID.randomUUID().toString(), name.trim().take(60), jersey)
        change { state -> state.copy(teams = state.teams.map { if (it.id == teamId) it.copy(players = it.players + player) else it }) }
        return true
    }

    fun removePlayer(teamId: String, playerId: String) = change { state ->
        state.copy(teams = state.teams.map { team -> if (team.id == teamId) team.copy(players = team.players.filterNot { it.id == playerId }) else team })
    }

    fun testServer() {
        _state.update { it.copy(serverTest = ServerTest.TESTING) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    if (api().health().probeAvailable) ServerTest.OK else ServerTest.OK_NO_PROBE
                } catch (error: IOException) {
                    ServerTest.UNREACHABLE
                }
            }
            _state.update { it.copy(serverTest = result) }
        }
    }

    /** Deletes a camera recording the user explicitly chose to remove in Profil. */
    fun deleteRecording(path: String) {
        val file = File(path)
        // A file the draft or an unfinished upload still reads from stays: without it that upload could never finish.
        val state = _state.value
        if (file.parentFile == recordingsFolder && !state.recordingInUse(RecordingFile(file.name, path, 0)) && file.delete()) {
            change { it.copy(earlyEnds = it.earlyEnds - file.name) }
        }
        _state.update { it.copy(recordings = listRecordings(), recordingLengths = it.recordingLengths - path) }
    }

    private fun listRecordings(): List<RecordingFile> =
        recordingsFolder.listFiles().orEmpty().filter { it.isFile && it.length() > 0 }
            .sortedByDescending { it.lastModified() }
            .map { RecordingFile(it.name, it.absolutePath, it.length(), it.lastModified().takeIf { time -> time > 0 }) }

    /** Reads how long the recordings are, for Profil. A file the phone could not read is tried again when Profil opens again. */
    fun readRecordingLengths() {
        val account = space
        viewModelScope.launch {
            _state.value.recordings.filter { _state.value.recordingLengths[it.path] == null }.forEach { recording ->
                val length = withContext(Dispatchers.IO) { inspector.lengthOf(File(recording.path)) }
                if (space === account) _state.update { it.copy(recordingLengths = it.recordingLengths + (recording.path to length)) }
            }
        }
    }

    /**
     * Kopyasını Kaydet: copies the recording at [path] to [target], the file the person named in the system's save dialog. The copy
     * goes on when the person leaves the screen. It ends with the app, with the session, or when the person stops it, and then takes
     * its half file away.
     */
    fun saveCopy(path: String, target: Uri) {
        val file = File(path)
        val account = space
        if (account == null || file.parentFile != account.recordings || file.length() <= 0 || copyJob?.isActive == true) {
            // The dialog has made an empty file by now, and nothing will come into it. The session can have ended while the dialog was open.
            viewModelScope.launch(Dispatchers.IO) { DocumentTarget(resolver, target).discard() }
            // The storage can still hold a copy that ended with an earlier session, or the half file of an app that was closed. No screen
            // shows that one, so the button was there, and the person who tapped it hears that this copy did not come about.
            if (file.parentFile == account?.recordings && _state.value.recordingCopy?.running != true) {
                _state.update { it.copy(recordingCopy = RecordingCopy(file.name, file.length(), result = CopyResult(CopyEnd.FAILED))) }
            }
            return
        }
        stopCopy = false
        val copy = RecordingCopy(file.name, file.length())
        _state.update { it.copy(recordingCopy = copy) }
        val mark = CopyMark(account.copyMark)
        copyJob = viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                val document = DocumentTarget(
                    resolver, target,
                    beforeOpening = {
                        resolver.keepAccess(target)
                        mark.set(CopyMark.Running(target, file.name))
                    },
                    afterOpening = mark::setOpened,
                )
                var shown = 0L
                copyRecording(file, document, stopped = { stopCopy || !isActive }) { copied ->
                    // One change per percent is enough for the bar.
                    if (copied - shown >= copy.sizeBytes / 100 && isActive) {
                        shown = copied
                        // Another account may have come in since the question above. Its state knows no copy.
                        _state.update { if (it.recordingCopy?.running == true) it.copy(recordingCopy = copy.copy(copiedBytes = copied)) else it }
                    }
                }.also {
                    mark.clear()
                    resolver.dropAccess(target)
                }
            }
            _state.update { it.copy(recordingCopy = copy.copy(copiedBytes = if (result.end == CopyEnd.DONE) copy.sizeBytes else 0, result = result)) }
        }
    }

    /** Kopyayı Durdur. */
    fun stopCopy() {
        stopCopy = true
    }

    /**
     * The system ended the app in the middle of a copy. The half file has the name of a whole one, so the app takes it away and says so.
     * The last thing a copy does is to wait until the storage has every byte, so the file of an app that ended there can be whole.
     */
    private fun endInterruptedCopy() {
        val account = space ?: return
        val mark = CopyMark(account.copyMark)
        if (mark.read() == null) return
        val before = copyJob
        copyJob = viewModelScope.launch {
            // The same account can sign in again while the copy its last session ended still takes its file away. That copy
            // clears the mark itself, and then no app was closed and there is nothing to say.
            before?.join()
            val ended = withContext(Dispatchers.IO) {
                val running = mark.read() ?: return@withContext null
                val document = DocumentTarget(resolver, running.target, touched = running.opened)
                val size = File(account.recordings, running.name).length()
                val whole = running.opened && size > 0 && document.length() == size
                val result = if (whole) CopyResult(CopyEnd.DONE) else CopyResult(CopyEnd.INTERRUPTED, document.discard())
                mark.clear()
                resolver.dropAccess(running.target)
                RecordingCopy(running.name, size, if (whole) size else 0, result)
            }
            // "Saved" would be read as the answer to a tap that came meanwhile, and nothing lies at the place that tap named.
            if (ended != null) _state.update { if (ended.result?.end == CopyEnd.DONE && it.recordingCopy != null) it else it.copy(recordingCopy = ended) }
        }
    }

    // ----- The server's teams (slice B4) -----
    // Every team call notes the session it started with. Its answer counts only while that session is still the
    // signed-in one, and switchAccount cancels the calls of the session that leaves.

    /** The parent of every team call. switchAccount and another server cancel it at once and put a new one in its place. */
    @Volatile private var teamCalls = SupervisorJob(viewModelScope.coroutineContext[Job])
    /** The read of the list on its way. A new read replaces it. */
    @Volatile private var listJob: Job? = null
    /**
     * The Takım Kur whose answer this phone has not had yet: the id it chose and the draft it sent. A repeat after a lost
     * answer sends the same id, so the server answers 200 with the team the lost request created. A process
     * that ends loses it. The server's 201 or 200 spends it, and so does TEAM_ID_TAKEN. Once a read of the list
     * shows the team under this id, only the same draft repeats the id; another draft is another team and takes a new id.
     */
    @Volatile private var pendingCreation: PendingCreation? = null

    private data class PendingCreation(val id: String, val draft: TeamDraft, val shown: Boolean = false)

    /** Counts the team screen's reads, so that the answer of a read another one replaced reaches no screen. */
    private var teamReads = 0L
    /** A screen asked for the teams. Only from then on does another address read them again (as [signupWanted] does). */
    @Volatile private var teamsWanted = false
    /** Counts the reads of the list and of one team in the order they leave (on the main thread). */
    private var readsSent = 0L
    /**
     * For each team, the read of that one team whose answer the list shows: a read of the list that left before it carries
     * the team as it was before, and its answer keeps the newer team (a list read on the Teams tab and the team screen's
     * read race when the user opens a team at once).
     */
    private val newerTeamReads = HashMap<String, Long>()
    /** The logo reads on their way, as "team id@version": each version is read once. */
    private val logoReads = HashSet<String>()
    /** The read of Çıkarılanlar on its way. A new read replaces it. */
    @Volatile private var blockedJob: Job? = null
    /** Counts the logo picks and every clearDraftLogo, so a picture ready after its form was left is dropped. */
    private var logoPicks = 0L

    /** Encodes a logo's files. Tests put a recording encoder here; LogoDeviceTest runs the platform's on an emulator. */
    @Volatile internal var logoCompressor: LogoCodec.Compressor = LogoCodec.platform

    /** Runs the team calls' network part. A test puts a dispatcher here whose answer is ready before the call returns. */
    @Volatile internal var teamCallDispatcher: CoroutineDispatcher = Dispatchers.IO

    private fun cancelTeamCalls() {
        teamCalls.cancel()
        teamCalls = SupervisorJob(viewModelScope.coroutineContext[Job])
        listJob = null
        pendingCreation = null
        newerTeamReads.clear()
        logoReads.clear()
        blockedJob = null
    }

    private fun resetTeams() {
        cancelTeamCalls()
        _state.update { it.copy(serverTeams = TeamsUi()) }
    }

    /** Changes the team state, only while [token] is still the signed-in session's. */
    private fun teamState(token: String, transform: (TeamsUi) -> TeamsUi) =
        _state.update { if (session?.token != token) it else it.copy(serverTeams = transform(it.serverTeams)) }

    /**
     * Runs a team call of the session [token] off the main thread. The request carries that session's token, whichever
     * session is signed in when it leaves, and its outcome reaches [done] only while that session is still signed in.
     */
    private fun <T> teamCall(token: String, call: (ApiClient) -> T, done: (Result<T>) -> Unit): Job {
        val api = ApiClient(
            baseUrl(_state.value.settings.serverTarget), correctionTimeoutMs ?: ApiClient.CORRECTION_TIMEOUT_MS, token = token, onAuthRequired = ::onSessionEnded,
        )
        return viewModelScope.launch(teamCalls) {
            val outcome = withContext(teamCallDispatcher) { runCatching { call(api) } }
            if (session?.token == token) done(outcome)
        }
    }

    /** The list without the team [id], which the server no longer shows to this account. A screen's read of it keeps its outcome. */
    private fun TeamsUi.without(id: String) = copy(teams = teams?.filterNot { it.id == id }, opened = opened?.let { if (it.id == id) it.copy(team = null) else it })

    /**
     * The state after the server refused an action on the team [id] with [problem]. A team that is gone, or that the server
     * no longer shows to this account, leaves the list, and the team screen's read says why: without a reason the screen
     * would wait for a read that nobody sent.
     */
    private fun TeamsUi.refused(id: String?, problem: TeamProblem): TeamsUi {
        if (id == null || (problem != TeamProblem.NoAccess && problem != TeamProblem.Gone)) return this
        return without(id).let { left -> left.copy(opened = left.opened?.let { if (it.id == id) it.copy(problem = problem) else it }) }
    }

    /** The list with [team] as the server just sent it, in its place. A list that is unread stays unread. */
    private fun TeamsUi.listing(team: TeamInfo, add: Boolean = false) = copy(
        teams = teams?.let { list -> if (list.any { it.id == team.id }) list.map { if (it.id == team.id) team else it } else if (add) list + team else list },
    )

    /** The list and the team screen's read with [team] as a team action's answer sent it. */
    private fun TeamsUi.with(team: TeamInfo, add: Boolean = false) =
        listing(team, add).copy(opened = opened?.let { if (it.id == team.id) it.copy(team = team) else it })

    /** The list showed these teams: a lost Takım Kur whose id is among them made its team. */
    private fun noteShown(teams: List<TeamInfo>) {
        val pending = pendingCreation ?: return
        if (teams.any { it.id == pending.id }) pendingCreation = pending.copy(shown = true)
    }

    /**
     * Reads the teams of the signed-in account: on Home's opening, on the Teams tab's opening, on every resume, after every
     * team action. Without a session nothing goes out. A new read replaces the one on its way.
     */
    fun loadTeams() {
        teamsWanted = true
        val token = session?.token ?: return
        listJob?.cancel()
        val sent = ++readsSent
        teamState(token) { it.copy(loading = true) }
        listJob = teamCall(token, { it.teams() }) { outcome ->
            outcome.getOrNull()?.let(::noteShown)
            // The team screen's read keeps its own outcome: a list that answers clears only the list's problem.
            teamState(token) { ui ->
                outcome.fold(
                    onSuccess = { answer ->
                        // A team that a later read of its own already brought up to date keeps that read's answer.
                        val listed = answer.map { team ->
                            val newer = (newerTeamReads[team.id] ?: 0L) > sent
                            if (newer) ui.teams?.firstOrNull { it.id == team.id } ?: ui.opened?.team?.takeIf { it.id == team.id } ?: team else team
                        }
                        ui.copy(teams = listed, loading = false, loadProblem = null)
                    },
                    onFailure = { ui.copy(loading = false, loadProblem = TeamProblem.of(it)) },
                )
            }
            _state.value.serverTeams.teams?.let { readLogos(token, it) }
        }
    }

    /**
     * Reads the team [id] for the team screen [screen] (its back stack entry). The screen's read keeps its outcome until
     * the screen reads again, and only the answer of the screen's latest read reaches it. A team the server
     * no longer shows to this account, or no longer holds, leaves the list, whichever read learned it.
     *
     * The first answer of a screen sets its Son katılanlar count. A captain whose team has members who joined after the
     * captain's mark marks them seen up to the newest join of that same answer, so the app marks only the members the
     * screen counts. A later answer of the same screen, after a rotation or a return from As ve Yedek
     * Yerleri, marks nothing: a member who joined meanwhile stays new for the badge and the next visit. A member sends
     * nothing, because the route answers a member 403 CAPTAIN_ONLY.
     */
    fun openTeam(id: String, screen: String = id) {
        val token = session?.token ?: return
        val number = ++teamReads
        val sent = ++readsSent
        teamState(token) { ui ->
            val same = ui.opened?.takeIf { it.screen == screen && it.id == id }
            ui.copy(opened = same?.copy(number = number, problem = null) ?: TeamRead(screen, id, number, team = ui.teamOf(id)))
        }
        teamCall(token, { it.team(id) }) { outcome ->
            val team = outcome.getOrNull()
            if (team != null) newerTeamReads[id] = maxOf(newerTeamReads[id] ?: 0L, sent)
            var markUpTo: String? = null
            teamState(token) { ui ->
                markUpTo = null
                // The answer of the screen's latest read, or null when another read replaced this one.
                val read = ui.opened?.takeIf { it.number == number }
                if (team == null) {
                    val problem = TeamProblem.of(outcome.exceptionOrNull()!!)
                    val left = if (problem == TeamProblem.NoAccess || problem == TeamProblem.Gone) ui.without(id) else ui
                    if (read == null) left else left.copy(opened = left.opened?.copy(problem = problem))
                } else if (read == null) {
                    // An earlier screen's answer still brings its team's list entry up to date, unless a later read of
                    // the same team is on its way or answered.
                    if (ui.opened?.id == id) ui else ui.listing(team)
                } else {
                    val joins = if (team.captain) team.newJoins ?: 0 else 0
                    if (read.recentJoins == null && joins > 0) markUpTo = team.members.maxOfOrNull { it.joinedAt }
                    ui.listing(team).copy(opened = read.copy(team = team, problem = null, recentJoins = read.recentJoins ?: joins))
                }
            }
            if (team != null) readLogos(token, listOf(_state.value.serverTeams.teamOf(id) ?: team))
            val upTo = markUpTo
            if (upTo != null && session?.token == token) teamCall(token, { it.joinsSeen(id, upTo) }) { loadTeams() }
        }
    }

    /**
     * The server took the action of the screen [screen] on the team [teamId]. The callbacks of the actions put this into the
     * state instead of navigating themselves, because the activity they came from may be gone by then.
     */
    fun finishTeamScreen(screen: String, teamId: String) = _state.update { it.copy(serverTeams = it.serverTeams.copy(done = TeamDone(screen, teamId))) }

    /** The navigation moved on from the screen that was done. */
    fun clearTeamDone() = _state.update { it.copy(serverTeams = it.serverTeams.copy(done = null)) }

    /** Clears the refusal of the last team action: its screen was edited or left. */
    fun clearTeamProblem() = _state.update { it.copy(serverTeams = it.serverTeams.copy(problem = null)) }

    /**
     * Runs one team action of the signed-in session. One action at a time: a second tap while one is on its way does
     * nothing. [apply] puts the server's answer into the team state and [then] runs after it, both only while the session
     * that sent the action is signed in. A refusal becomes the action's problem, and a team the server no longer shows or
     * holds leaves the list. Every action ends with a read of the list, so the badge and Home follow it.
     */
    private fun <T> teamAction(
        teamId: String?, call: (ApiClient) -> T, onRefused: (TeamProblem) -> TeamProblem = { it }, apply: (TeamsUi, T) -> TeamsUi, then: (T) -> Unit,
    ): Boolean {
        val token = session?.token ?: return false
        var started = false
        _state.update {
            started = false
            if (session?.token != token || it.serverTeams.busy) return@update it
            started = true
            it.copy(serverTeams = it.serverTeams.copy(busy = true, problem = null))
        }
        if (!started) return false
        teamCall(token, call) { outcome ->
            outcome.fold(
                onSuccess = { answer ->
                    teamState(token) { apply(it, answer).copy(busy = false) }
                    then(answer)
                },
                onFailure = { error ->
                    val problem = onRefused(TeamProblem.of(error))
                    teamState(token) { it.refused(teamId, problem).copy(busy = false, problem = problem) }
                },
            )
            loadTeams()
        }
        return true
    }

    /**
     * Takım Kur: creates the team under an id this phone chose and keeps it until the server answered 201 or 200, so a
     * repeat after a lost answer creates no second team. While the list has not shown the team of a lost
     * answer, every Takım Kur repeats its id: the server then answers with the team the lost request made, if it made one.
     * Once the list has shown it, the same draft still repeats the id and gets that team, and another draft takes a new
     * id, because the user sets up another team. [onCreated] gets the team's id.
     */
    fun createTeam(draft: TeamDraft, onCreated: (String) -> Unit) {
        if (session == null) return
        // The logo picked on the form goes once the team exists: a logo belongs to a team.
        val logo = _state.value.serverTeams.draftLogo
        val sent = draft.copy(name = draft.name.trim())
        val pending = pendingCreation
        val creation = when {
            pending == null -> PendingCreation(UUID.randomUUID().toString(), sent)
            pending.shown && pending.draft == sent -> pending
            pending.shown -> PendingCreation(UUID.randomUUID().toString(), sent)
            else -> PendingCreation(pending.id, sent)
        }
        val id = creation.id
        // Kept before the call leaves: an answer that is ready at once is handled before teamAction returns, and it clears the
        // id it settled. Kept after the call, the settled id came back and the next Takım Kur repeated it.
        pendingCreation = creation
        val started = teamAction(
            null,
            { it.putTeam(id, sent.name, sent.substituteSeats, sent.captainSeat, sent.schedule, sent.jersey) },
            onRefused = { problem ->
                // Another account's team has this id: the next try takes a new one.
                if (problem == TeamProblem.IdTaken && pendingCreation?.id == id) pendingCreation = null
                problem
            },
            apply = { ui, (team, _) ->
                ui.with(team, add = true).copy(opened = TeamRead(screen = null, id = team.id, number = 0, team = team), draftLogo = ui.draftLogo.takeUnless { it === logo })
            },
        ) { (team, _) ->
            if (pendingCreation?.id == id) pendingCreation = null
            onCreated(team.id)
            if (logo != null) sendLogo(team.id, logo) {}
        }
        // A Takım Kur that did not start (another team action is on its way) leaves the pending one as it was.
        if (!started) pendingCreation = pending
    }

    /**
     * Sends the substitute count and the members whose seat type changes (captain). A refusal keeps the screen and its
     * input; a refusal of the substitute type after a starter moved down carries that fact for the hint.
     */
    fun saveSeats(teamId: String, substituteSeats: Int, moves: Map<String, Seat>, onDone: () -> Unit) {
        val held = _state.value.serverTeams.teamOf(teamId)?.members?.associate { it.userId to it.seat }.orEmpty()
        val movedStarterDown = moves.any { (userId, seat) -> seat == Seat.SUBSTITUTE && held[userId] == Seat.STARTER }
        teamAction(
            teamId, { it.teamSeats(teamId, substituteSeats, moves) },
            onRefused = { problem -> if (problem is TeamProblem.SeatsBelowHolders) problem.copy(movedStarterDown = movedStarterDown) else problem },
            apply = { ui, team -> ui.with(team) },
        ) { onDone() }
    }

    /** Sends the team's name and usual match day and time (captain). A null [schedule] clears it. */
    fun saveTeamSettings(teamId: String, name: String, schedule: Schedule?, onDone: () -> Unit) {
        teamAction(teamId, { it.teamSettings(teamId, name.trim(), schedule) }, apply = { ui, team -> ui.with(team) }) { onDone() }
    }

    // ----- Slice B4: the jersey, the members, Çıkarılanlar, the transfer, leaving, deletion and the logo -----

    /** [change] applied to the team [id] in the list and in the team screen's read. */
    private fun TeamsUi.change(id: String, change: (TeamInfo) -> TeamInfo) = copy(
        teams = teams?.map { if (it.id == id) change(it) else it },
        opened = opened?.let { read -> if (read.id == id && read.team != null) read.copy(team = change(read.team)) else read },
    )

    /** The team [id] with [logo] (or without one), in the list, the screen's read and the logo memory. */
    private fun TeamsUi.withLogo(id: String, logo: TeamLogo?) =
        change(id) { it.copy(logoVersion = logo?.version) }.copy(logos = if (logo == null) logos - id else logos + (id to logo))

    /** The list without the team [id] that this account left or deleted, with its logo and its Çıkarılanlar. */
    private fun TeamsUi.gone(id: String) = without(id).copy(logos = logos - id, blocked = blocked?.takeUnless { it.teamId == id })

    /**
     * Reads the logos of [teams] that the app does not hold in their version: the large file, which the Teams tab and the
     * team screen both show. A team without a logo, a logo the server no longer has and a failed read all leave the
     * initials, and no problem shows: the logo is no part of what the user asked for.
     */
    private fun readLogos(token: String, teams: List<TeamInfo>) {
        teams.forEach { team ->
            val version = team.logoVersion
            if (version == null) {
                if (_state.value.serverTeams.logos.containsKey(team.id)) teamState(token) { it.copy(logos = it.logos - team.id) }
                return@forEach
            }
            if (_state.value.serverTeams.logos[team.id]?.version == version) return@forEach
            val key = "${team.id}@$version"
            if (!logoReads.add(key)) return@forEach
            teamCall(token, { api -> api.logo(team.id, "large")?.let { LogoCodec.decode(it, LogoCodec.LARGE) } }) { outcome ->
                logoReads.remove(key)
                val image = outcome.getOrNull()
                teamState(token) { ui ->
                    // The answer counts only while the team still shows this version.
                    when {
                        ui.teamOf(team.id)?.logoVersion != version -> ui
                        image == null -> ui.copy(logos = ui.logos - team.id)
                        else -> ui.copy(logos = ui.logos + (team.id to TeamLogo(version, image)))
                    }
                }
            }
        }
    }

    /**
     * The picked picture's square for the screen and its two files. Throws LogoCodec.Unreadable when the app can not read
     * the picture or encode it, and LogoCodec.TooLarge when a file stays above the server's limit: nothing is sent then.
     */
    private fun prepareLogo(uri: Uri, compressor: LogoCodec.Compressor): DraftLogo {
        val source = LogoCodec.decodeSource(resolver, uri)
        return try {
            val (large, small) = LogoCodec.encode(source, compressor = compressor)
            DraftLogo(LogoCodec.square(source, LogoCodec.LARGE), large, small)
        } catch (error: LogoCodec.TooLarge) {
            throw error
        } catch (error: Exception) {
            throw LogoCodec.Unreadable(error)
        }
    }

    /**
     * Logo Seç on either form: reads the picked picture with bounds and makes its files off the main thread,
     * then hands them to [ready]. The form says that the app prepares the picture, because no server has the request yet, and
     * the user can leave it meanwhile: the picture then goes with the form (clearDraftLogo). A picture the app can not read,
     * or can not make small enough, says so on the form.
     */
    private fun pickLogo(uri: Uri, ready: (DraftLogo) -> Unit) {
        val token = session?.token ?: return
        val compressor = logoCompressor
        var started = false
        _state.update {
            started = false
            if (session?.token != token || it.serverTeams.busy || it.serverTeams.preparingLogo) return@update it
            started = true
            it.copy(serverTeams = it.serverTeams.copy(preparingLogo = true, problem = null))
        }
        if (!started) return
        val pick = ++logoPicks
        viewModelScope.launch(teamCalls) {
            val outcome = withContext(Dispatchers.IO) { runCatching { prepareLogo(uri, compressor) } }
            // The user left the form meanwhile: the picture belongs to no form any more.
            if (pick != logoPicks || session?.token != token) return@launch
            teamState(token) { it.copy(preparingLogo = false, draftLogo = null, problem = outcome.exceptionOrNull()?.let(TeamProblem::of)) }
            outcome.getOrNull()?.let(ready)
        }
    }

    /** Sends a logo's two files (captain); the team shows its picture with the server's new version at once. */
    private fun sendLogo(teamId: String, logo: DraftLogo, onDone: () -> Unit) {
        teamAction(teamId, { api -> TeamLogo(api.putLogo(teamId, logo.large, logo.small), logo.image) }, apply = { ui, sent -> ui.withLogo(teamId, sent) }) { onDone() }
    }

    /** Logo Seç on the team's settings (captain): the app prepares the picture's files and sends them at once. */
    fun setLogo(teamId: String, uri: Uri, onDone: () -> Unit = {}) = pickLogo(uri) { sendLogo(teamId, it, onDone) }

    /** Logoyu Kaldır (captain): the team shows its initials again. */
    fun removeLogo(teamId: String) {
        teamAction(teamId, { it.deleteLogo(teamId) }, apply = { ui, _ -> ui.withLogo(teamId, null) }) {}
    }

    /**
     * Logo Seç on Takım Kur: the app prepares the picture's files at once, so the form shows the square and says at once
     * when the picture can not be used. The files go to the server after the team is made.
     */
    fun pickDraftLogo(uri: Uri) = pickLogo(uri) { logo -> _state.update { it.copy(serverTeams = it.serverTeams.copy(draftLogo = logo)) } }

    /**
     * The picked logo goes: the user removed it from Takım Kur, or left Takım Kur or Takım Ayarları with the arrow or the
     * system back. A picture the app still prepares goes too.
     */
    fun clearDraftLogo() {
        logoPicks++
        _state.update { it.copy(serverTeams = it.serverTeams.copy(draftLogo = null, preparingLogo = false)) }
    }

    /** Forma Numaran: sets the account's own jersey in the team; null clears it. */
    fun setJersey(teamId: String, jersey: Int?, onDone: () -> Unit) {
        val userId = session?.userId ?: return
        teamAction(teamId, { it.setJersey(teamId, userId, jersey) }, apply = { ui, member ->
            ui.change(teamId) { team ->
                team.copy(
                    members = team.members.map { if (it.userId == member.userId) member else it },
                    myJersey = if (member.userId == userId) member.jersey else team.myJersey,
                )
            }
        }) { onDone() }
    }

    /**
     * Takımdan Çıkar (captain): the server ends the membership and blocks the account. The team screen's team and
     * Çıkarılanlar are read again, as is the list after every action.
     */
    fun removeMember(teamId: String, userId: String, onDone: () -> Unit) {
        teamAction(teamId, { it.removeMember(teamId, userId) }, apply = { ui, _ ->
            ui.change(teamId) { team -> team.copy(members = team.members.filterNot { it.userId == userId }) }
        }) {
            onDone()
            _state.value.serverTeams.opened?.takeIf { it.id == teamId }?.screen?.let { screen -> openTeam(teamId, screen) }
            loadBlocked(teamId)
        }
    }

    /** Takımdan Ayrıl (a member; the server refuses a captain with other members, CAPTAIN_MUST_TRANSFER). */
    fun leaveTeam(teamId: String, onDone: () -> Unit) {
        val userId = session?.userId ?: return
        teamAction(teamId, { it.removeMember(teamId, userId) }, apply = { ui, _ -> ui.gone(teamId) }) { onDone() }
    }

    /** Takımı Sil (captain): the team, its logo, its seats, its memberships and its blocks. */
    fun deleteServerTeam(teamId: String, onDone: () -> Unit) {
        teamAction(teamId, { it.deleteTeam(teamId) }, apply = { ui, _ -> ui.gone(teamId) }) { onDone() }
    }

    /**
     * Kaptanlığı Devret (captain). A refusal for the captain limit names the member by the display name the team shows
     * (transfer_captain_limit); the server's answer names the member only by id.
     */
    fun transferCaptain(teamId: String, userId: String, onDone: () -> Unit) {
        val name = _state.value.serverTeams.teamOf(teamId)?.members?.firstOrNull { it.userId == userId }?.displayName
        teamAction(
            teamId, { it.transferCaptain(teamId, userId) },
            onRefused = { problem ->
                if (problem is TeamProblem.Limit && problem.scope == com.voleybolveveleybol.volleystat.data.TeamLimitScope.CAPTAIN) {
                    problem.copy(userId = problem.userId ?: userId, memberName = name.takeIf { (problem.userId ?: userId) == userId })
                } else {
                    problem
                }
            },
            apply = { ui, team -> ui.with(team).copy(blocked = ui.blocked?.takeUnless { it.teamId == teamId }) },
        ) { onDone() }
    }

    /** Reads Çıkarılanlar of the team [teamId] (captain). A new read replaces the one on its way. */
    fun loadBlocked(teamId: String) {
        val token = session?.token ?: return
        blockedJob?.cancel()
        teamState(token) { ui ->
            ui.copy(blocked = ui.blocked?.takeIf { it.teamId == teamId }?.copy(loading = true, problem = null) ?: BlockedRead(teamId, loading = true))
        }
        blockedJob = teamCall(token, { it.blocks(teamId) }) { outcome ->
            teamState(token) { ui ->
                val problem = outcome.exceptionOrNull()?.let(TeamProblem::of)
                val left = if (problem == TeamProblem.NoAccess || problem == TeamProblem.Gone) ui.without(teamId) else ui
                // A read of another team's list replaced this one: its answer reaches nothing.
                if (left.blocked?.teamId != teamId) left else left.copy(blocked = BlockedRead(teamId, outcome.getOrNull(), loading = false, problem = problem))
            }
        }
    }

    /** Engeli Kaldır (captain): the row goes once the server took it, and the list is read again. */
    fun unblock(teamId: String, userId: String) {
        teamAction(teamId, { it.unblock(teamId, userId) }, apply = { ui, _ ->
            ui.copy(blocked = ui.blocked?.let { read -> if (read.teamId == teamId) read.copy(list = read.list?.filterNot { it.userId == userId }) else read })
        }) { loadBlocked(teamId) }
    }

    // ----- Accounts (docs/API_V1.md section 10) -----
    // The app says that someone is signed in, registered, renamed or logged out only after the
    // server confirmed it. A password never leaves the call it was typed for.

    @Volatile private var accountJob: Job? = null

    /**
     * Counts the starts and the ends of account calls, so it is odd while one runs. An account read
     * that left while a call was on its way, or before one started, may describe the account as it
     * was before that call: a name the user has just changed, a session whose deletion is in doubt.
     * Its answer is dropped. The next visit of the profile reads again.
     */
    private val accountCallMarks = java.util.concurrent.atomic.AtomicInteger()

    /**
     * The SHA-256 of each username whose registration went out and got no answer, or an answer that leaves
     * the outcome unknown (a 5xx, or a JSON success the app can not read), with the time of the mark: the server
     * may have opened that account all the same. A registration that never left
     * the phone gets no mark. registrations.bin keeps them sealed through a restart; a
     * phone that can not seal the file keeps them in memory until the app ends. A sign-in of that username,
     * LOGIN_FAILED for the login that looks for its account, or the end of its day ends a mark. Changed under [accountLock].
     */
    @Volatile private var unansweredRegistrations: Map<String, Long> = registrations.load(System.currentTimeMillis())

    /** The clock of the registration marks. Tests move it on with this instead of waiting a day. */
    internal var clock: () -> Long = System::currentTimeMillis

    fun login(username: String, password: String) {
        val name = normalizeUsername(username)
        accountCall { api -> signIn(api.login(name, password, deviceTokens.tokenFor(name)), api.baseUrl) }
    }

    /**
     * Opens an account. [operatorCode] is the operator's sign-up code (kayıt kodu); a blank one is
     * none. Under open sign-up (the default from server 0.10) the code is optional and gives the larger
     * quotas; a server started with VOLLEYSTAT_SIGNUP=link needs one, because this call sends no invite.
     */
    fun register(displayName: String, username: String, password: String, operatorCode: String?) {
        val name = normalizeUsername(username)
        val code = operatorCode?.trim()?.ifEmpty { null }
        accountCall { api ->
            val result = try {
                api.register(name, displayName.trim(), password, code)
            } catch (error: ApiException) {
                // A 5xx, or a JSON success the app can not read, may come after the server opened the account, as a lost
                // answer may: the mark makes the next try look for it. A 3xx, a 4xx, a 511 or a 2xx that
                // is not JSON marks nothing.
                if (error.leavesOutcomeUnknown) {
                    markRegistration(name)
                    throw error
                }
                // The server's gate needs a link or a code: the form takes the LINK layout and shows its code field.
                // A server of slice B1 sends no reason, and its only closed gate is this one (AuthProblem reads it so).
                if (AuthProblem.of(error) == AuthProblem.SignupClosed(SignupClosedReason.NO_LINK)) noteSignupMode(api.baseUrl, SignupMode.LINK)
                findLostRegistration(api, name, password, error)
            } catch (error: RequestNotSent) {
                // Nothing of the request left the phone, so no account can have opened: no mark sends a login later.
                throw error
            } catch (error: IOException) {
                // No answer came, and the server may have opened the account all the same.
                markRegistration(name)
                throw error
            }
            // The sign-in ends the mark of this username, if it had one.
            signIn(result, api.baseUrl)
        }
    }

    /**
     * A registration whose answer was lost may have opened the account. Its repeat then meets that
     * account: the spent code answers first ([refused] SIGNUP_CODE_INVALID), otherwise the taken
     * username. A login with the same password tells the two apart. It goes only for a username whose
     * registration got no answer: for any other username it would count a failed attempt against
     * someone else's account. Throws [refused] when the registration's answer stands.
     */
    private fun findLostRegistration(api: ApiClient, name: String, password: String, refused: ApiException): SignedIn {
        if (!registrationUnanswered(name) || (refused.code != "USERNAME_TAKEN" && refused.code != "SIGNUP_CODE_INVALID")) throw refused
        return try {
            api.login(name, password, deviceTokens.tokenFor(name))
        } catch (error: ApiException) {
            // Only LOGIN_FAILED answers the question: no account of this name has this password, so the
            // registration's answer stands and the mark goes. Any other answer (SERVER_BUSY, TOO_MANY_ATTEMPTS)
            // stands as itself, as a missing answer does, and the mark stays for the next try.
            if (error.code != "LOGIN_FAILED") throw error
            forgetRegistration(name)
            throw refused
        }
    }

    /**
     * Whether [username] carries a mark that still counts. A mark a day old sends no login: by then the username may
     * name someone else's account. It leaves memory and the file here.
     */
    private fun registrationUnanswered(username: String): Boolean {
        val at = unansweredRegistrations[sha256Hex(username)] ?: return false
        if (UnansweredRegistrationStore.current(at, clock())) return true
        forgetRegistration(username)
        return false
    }

    /** Marks [username]: its registration got no answer. A phone that can not seal registrations.bin keeps the mark in memory. */
    private fun markRegistration(username: String) {
        synchronized(accountLock) {
            val now = clock()
            unansweredRegistrations = unansweredRegistrations + (sha256Hex(username) to now)
            runCatching { registrations.add(username, now) }
        }
    }

    /** Ends the mark of [username]: a sign-in found the account, or LOGIN_FAILED showed that it is not there with this password. */
    private fun forgetRegistration(username: String) {
        synchronized(accountLock) {
            unansweredRegistrations = unansweredRegistrations - sha256Hex(username)
            runCatching { registrations.remove(username) }
        }
    }

    /**
     * Ends the session on the server, then on the phone. Without an answer the session stays,
     * because the server may still hold it, unless [evenWithoutAnswer]: then the phone lets it go
     * and the server ends it when it runs out. The device token stays.
     */
    fun logout(evenWithoutAnswer: Boolean = false) {
        val leaving = session ?: return
        accountCall(endsSession = false) { api ->
            val answered = try {
                api.logout()
                true
            } catch (error: IOException) {
                // A session the server already ended is as closed as one it ends now.
                val gone = error is ApiException && error.code == "AUTH_REQUIRED"
                if (!gone && !evenWithoutAnswer) throw error
                false
            }
            // The server's 204 shows that the account is still there. Without it a deletion in doubt stays in doubt.
            leave(leaving, ended = false, offer = !answered)
        }
    }

    fun changeDisplayName(displayName: String) {
        val current = session ?: return
        accountCall(change = AccountChange.DISPLAY_NAME) { api -> updateUser(current, api.changeDisplayName(displayName.trim()), AccountChange.DISPLAY_NAME) }
    }

    /** The server ends every other session of the account and forgets its device tokens, this phone's included. */
    fun changePassword(currentPassword: String, newPassword: String) {
        val current = session ?: return
        accountCall(change = AccountChange.PASSWORD) { api ->
            val user = api.changePassword(currentPassword, newPassword)
            runCatching { deviceTokens.forget(current.username) }
            updateUser(current, user, AccountChange.PASSWORD)
        }
    }

    /**
     * Deletes the account on the server and then everything the phone keeps for it: its records,
     * rosters, draft, camera recordings, thumbnails, session and device token. Nothing on the phone
     * goes before the server's 204.
     *
     * A deletion whose answer was lost may have deleted the account. The session
     * keeps a mark of it in session.bin, through a restart. When a repeat then meets an ended session,
     * a login with the password the user just typed asks the server whether the account is still
     * there. If it is, the deletion goes out again with the new session. If the login fails, the
     * session leaves the phone and the login screen offers to delete the account's data
     * ([UnconfirmedDeletion]). Any other end of a marked session leaves the same offer.
     */
    fun deleteAccount(password: String) {
        if (session == null) return
        // The 401 is read here and not by the client: an ended session may be the sign of a deletion that got through.
        accountCall(endsSession = false) { api -> deleteOnServer(api, password, mayLogin = true) }
    }

    private fun deleteOnServer(api: ApiClient, password: String, mayLogin: Boolean) {
        val current = session ?: return
        val earlier = current.deletionUnanswered
        // Marked before the request goes, so a process that ends before the answer remembers it too.
        val sent = markDeletion(current, unanswered = true)
        try {
            api.deleteAccount(password)
        } catch (error: RequestNotSent) {
            // Nothing of the request left the phone, so the server can not have deleted the account.
            // The mark is what it was before it.
            markDeletion(sent, unanswered = earlier)
            throw error
        } catch (error: ApiException) {
            when {
                error.code != "AUTH_REQUIRED" -> {
                    when {
                        // The server found the session and refused: the account is still there.
                        error.code in ANSWERS_OF_A_LIVE_SESSION -> markDeletion(sent, unanswered = false)
                        // A refusal that comes before the server acts on the account (a 422 for a password of more than
                        // 1024 characters, say) says nothing about this deletion. The mark is what it was before it. Only the
                        // API's own envelope makes a 4xx the server's refusal: a 4xx without it (HTTP_404 from a proxy's HTML
                        // page, say) is an answer the app can not read, and the mark stays.
                        error.status in 400..499 && !error.code.startsWith("HTTP_") -> markDeletion(sent, unanswered = earlier)
                        // A 5xx may come after the deletion: the mark stays, as for a missing answer.
                    }
                    throw error
                }
                // The server ended the session before this deletion, and no earlier deletion is in doubt.
                !earlier -> {
                    leave(sent, ended = true, offer = false)
                    throw error
                }
                mayLogin -> deleteAfterEndedSession(sent, password)
                else -> leave(sent, ended = true)
            }
            return
        }
        // The server's 204: the account is gone, and everything the phone keeps for it goes too.
        leave(sent, ended = false, offer = false)
        folders.delete(sent.userId)
        runCatching { deviceTokens.forget(sent.username) }
        synchronized(accountLock) {
            // Another call of this session may have met the ended session before the 204 came, and its 401 left a
            // doubt about this account. The 204 is the server's word that the account is gone: the doubt goes, in
            // memory and on the disk, and the next account in doubt, if any, takes its place on the login screen.
            dropDoubt(sent.userId)
            _state.update { it.copy(account = it.account.copy(confirmed = AccountChange.DELETED, unconfirmedDeletion = inDoubt.firstOrNull())) }
        }
    }

    /**
     * The server ended the session after a deletion whose answer was lost. A login with the same
     * password and this phone's device token asks whether the account is still there. Only
     * LOGIN_FAILED answers that it is not, and it can also mean a password changed on another phone:
     * the app then deletes nothing on its own and leaves the choice to the user.
     */
    private fun deleteAfterEndedSession(sent: Session, password: String) {
        val asked = ApiClient(baseUrl(_state.value.settings.serverTarget))
        val again = try {
            asked.login(sent.username, password, deviceTokens.tokenFor(sent.username))
        } catch (error: ApiException) {
            // Any other failure answers nothing. The session stays on the phone with its mark, and a repeat asks again.
            if (error.code != "LOGIN_FAILED") throw error
            null
        }
        if (again == null || again.user.id != sent.userId) {
            // The username now names another account: its new session is closed again, and none of it reaches the phone.
            again?.let { other -> runCatching { ApiClient(asked.baseUrl, token = other.token).logout() } }
            leave(sent, ended = true)
            return
        }
        try {
            signIn(again, asked.baseUrl)
        } catch (moved: AnswerFromAnotherServer) {
            // The address changed while the login was on its way. The session that the server ended goes too: the next
            // call would carry its token to the other address. The login showed that the account is still there, so no
            // doubt about its deletion stays behind.
            leave(sent, ended = true, offer = false)
            throw moved
        }
        // The account is still there, and the user asked for its deletion: the request goes out again with the new session.
        deleteOnServer(client(endsSession = false), password, mayLogin = false)
    }

    /**
     * Sets or clears [Session.deletionUnanswered] on [current], if it is still the signed-in
     * session, and writes it to session.bin. A phone that can not write it keeps it in memory.
     */
    private fun markDeletion(current: Session, unanswered: Boolean): Session = synchronized(accountLock) {
        val live = session?.takeIf { it.token == current.token } ?: return@synchronized current
        if (live.deletionUnanswered == unanswered) return@synchronized live
        val next = live.copy(deletionUnanswered = unanswered)
        session = next
        runCatching { sessions.save(next) }
        next
    }

    /**
     * Deletes what the phone keeps for the account of [AccountUi.unconfirmedDeletion]: its folder
     * (matches, rosters, draft, recordings and thumbnails) and its device token. The user asked for
     * it on the login screen. The server is not asked, and nothing says that it deleted the account.
     */
    fun deleteUnconfirmedAccountData() = synchronized(accountLock) {
        val doubt = _state.value.account.unconfirmedDeletion ?: return@synchronized
        // A login on its way may be one of this account, and the signed-in account's folder never goes this way.
        if (_state.value.account.busy || session?.userId == doubt.userId) return@synchronized
        runCatching { folders.delete(doubt.userId) }
        // A folder that is still there keeps the offer, so the user can try again.
        if (runCatching { folders.of(doubt.userId).root.exists() }.getOrDefault(true)) return@synchronized
        // Without its username the phone can not name the device token. Its own device.bin then went with the old key.
        doubt.username?.let { name -> runCatching { deviceTokens.forget(name) } }
        dropDoubt(doubt.userId)
        // The next account in doubt, if any, takes its place on the login screen.
        _state.update {
            it.copy(account = it.account.copy(unconfirmedDeletion = inDoubt.firstOrNull(), confirmed = AccountChange.PHONE_DATA_DELETED, deletedFromPhone = doubt))
        }
    }

    /**
     * Keeps [doubt] first among the accounts in doubt, in memory and in deletions.bin. A phone
     * that can not write the file keeps it in memory until the app ends. Runs under [accountLock].
     */
    private fun keepDoubt(doubt: UnconfirmedDeletion) {
        inDoubt = listOf(doubt) + inDoubt.filterNot { it.userId == doubt.userId }
        runCatching { doubtStore.add(doubt.userId, doubt.username) }
    }

    /** Takes the account [userId] off the accounts in doubt. Runs under [accountLock]. */
    private fun dropDoubt(userId: String) {
        if (inDoubt.none { it.userId == userId }) return
        inDoubt = inDoubt.filterNot { it.userId == userId }
        runCatching { doubtStore.remove(userId) }
    }

    /** Reads the account from the server: a name changed on another phone, or a session that ended there. */
    fun refreshAccount() {
        val current = session ?: return
        val mark = accountCallMarks.get()
        viewModelScope.launch {
            val user = withContext(Dispatchers.IO) { runCatching { client(endsSession = true).me() }.getOrNull() } ?: return@launch
            updateUser(current, user, null, readAt = mark)
        }
    }

    /**
     * The answer to the question about the data of app 0.7: [move] puts it into the signed-in
     * account, otherwise it stays where it is and no account reads it. The phone asks only once.
     */
    fun answerLegacy(move: Boolean) {
        val target = space ?: return
        synchronized(accountLock) {
            // One answer at a time: a second tap before the first one landed is no second answer.
            if (_state.value.account.legacy == null || _state.value.account.legacyMoving) return
            _state.update { it.copy(account = it.account.copy(legacyMoving = true)) }
        }
        viewModelScope.launch {
            val done = withContext(Dispatchers.IO) {
                !move || runCatching {
                    synchronized(storeLock) {
                        folders.moveLegacyInto(target)
                        if (space === target) {
                            val stored = target.store.load()
                            _state.update { it.copy(matches = stored.matches, teams = stored.teams, draft = stored.draft, earlyEnds = stored.knownEarlyEnds(), recordings = listRecordings()) }
                        }
                    }
                }.isSuccess
            }
            if (!done) {
                // The question stays, and the next answer tries again: a record that already moved is not added twice.
                // Every failed attempt gives the buttons back, the second one too, whatever the disk said before.
                _state.update { it.copy(saveFailed = true, account = it.account.copy(legacyMoving = false)) }
                return@launch
            }
            changeDevice { it.copy(legacyHandled = true) }
            _state.update { it.copy(account = it.account.copy(legacy = null, legacyMoving = false)) }
        }
    }

    /**
     * The reason a password screen gave when it went while its change was on its way.
     * The confirmation of that call names it; the end of the call and the next call drop it. Set under [accountLock].
     */
    @Volatile private var notHandedOverAtConfirmation: PasswordNotHandedOver? = null

    /**
     * The password screen could not hand the new password to the password manager, for [reason]. Only a
     * confirmed change counts: a confirmation that already came is named at once, and one still on its way
     * (the user left the screen) is named when it comes. A refusal or a missing answer names nothing.
     */
    fun newPasswordNotHandedOver(reason: PasswordNotHandedOver) = synchronized(accountLock) {
        val account = _state.value.account
        when {
            account.confirmed == AccountChange.PASSWORD -> _state.update { it.copy(account = it.account.copy(newPasswordNotHandedOver = reason)) }
            account.busy -> notHandedOverAtConfirmation = reason
        }
    }

    fun clearAccountProblem() =
        _state.update { it.copy(account = it.account.copy(problem = null, confirmed = null, sessionEnded = false, newPasswordNotHandedOver = null, afterLeave = null)) }

    /**
     * Stops an account call that waits to repeat after SERVER_BUSY, for a screen the user left. A
     * request already on its way goes on and is not repeated; its outcome stays.
     */
    fun cancelAccountCall() {
        accountJob?.cancel()
    }

    /**
     * Runs one account call off the main thread. SERVER_BUSY is asked again after the server's
     * Retry-After, a few times; the server answers it before it counts or writes anything, so a
     * repeat changes nothing twice. Every other failure becomes the account's problem.
     */
    private fun accountCall(endsSession: Boolean = true, change: AccountChange? = null, call: (ApiClient) -> Unit) {
        val caller = session
        synchronized(accountLock) {
            if (_state.value.account.busy) return
            _state.update { it.copy(account = it.account.copy(busy = true, problem = null, confirmed = null, newPasswordNotHandedOver = null, afterLeave = null)) }
            notHandedOverAtConfirmation = null
            accountCallMarks.incrementAndGet()
        }
        accountJob = viewModelScope.launch {
            // Set inside the call's own context. A screen the user left cancels this job, and the cancelled withContext
            // throws on its way back, after the request went out and its answer came: the failure must not go with it.
            var failure: Exception? = null
            try {
                withContext(Dispatchers.IO) { failure = callUntilNotBusy(endsSession, call) }
            } finally {
                // An ended session left the account before this line, and the login screen says so in its own words
                // (sessionEnded, or the offer of a deletion in doubt). The same reason as a problem would stand there twice.
                val ended = failure
                val problem = ended?.let(AuthProblem::of)?.takeUnless { it == AuthProblem.SessionEnded }
                // The user left the screen of this call while its request was on its way (StopAccountCallOnLeave).
                val left = !isActive
                // The form of a call that was left is gone, and its problem would stand on whatever form comes next. The
                // profile says how a change of its own ended, while the session that asked for it is still signed in.
                val afterLeave = if (left && ended != null && problem != null && change != null && caller != null && session?.token == caller.token) {
                    OutcomeAfterLeave(change, problem, outcomeUnknownAfter(ended))
                } else {
                    null
                }
                accountCallMarks.incrementAndGet()
                // A screen that went during this call speaks for this call only.
                notHandedOverAtConfirmation = null
                _state.update { it.copy(account = it.account.copy(busy = false, retryingAfterBusy = false, problem = problem.takeUnless { left }, afterLeave = afterLeave)) }
            }
        }
    }

    /** Runs [call] and repeats it after SERVER_BUSY, at most [BUSY_TRIES] times in all. Returns the failure that ended it, or null. */
    private suspend fun callUntilNotBusy(endsSession: Boolean, call: (ApiClient) -> Unit): Exception? {
        repeat(BUSY_TRIES) { attempt ->
            val error = try {
                call(client(endsSession))
                return null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                error
            }
            if (error !is ApiException || error.code != "SERVER_BUSY" || attempt == BUSY_TRIES - 1) return error
            // The form says that the server is busy and that the app sends again; the next try waits for an answer again.
            retryingAfterBusy(true)
            // The wait can be cancelled: a screen the user left stops it (cancelAccountCall), and accountCall clears the mark.
            waitAfterBusy(1_000L * (error.retryAfterSeconds ?: 1).coerceIn(0, LONGEST_BUSY_WAIT_SECONDS))
            retryingAfterBusy(false)
        }
        return null
    }

    /**
     * How the app waits out a SERVER_BUSY answer before the next try. Tests count the wait on a clock of
     * their own with this instead of waiting it out. The wait stays cancellable everywhere else.
     */
    internal var waitAfterBusy: suspend (millis: Long) -> Unit = { delay(it) }

    private fun retryingAfterBusy(waiting: Boolean) = _state.update { it.copy(account = it.account.copy(retryingAfterBusy = waiting)) }

    /**
     * Takes the server's confirmation of a login or a registration that went to [sentTo]. Runs on the
     * thread of the call. An answer from another address than the one the app talks to now opens no
     * session: its token would go to that other address with every later call.
     * The session goes back closed to the server that opened it, and nothing of it reaches the disk.
     */
    private fun signIn(result: SignedIn, sentTo: String) {
        if (sentTo != baseUrl(_state.value.settings.serverTarget)) {
            runCatching { ApiClient(sentTo, token = result.token).logout() }
            throw AnswerFromAnotherServer()
        }
        val next = Session(
            result.token, result.user.id, result.user.username, result.user.displayName, result.expiresAt,
            passwordTemporary = result.user.passwordTemporary,
        )
        // An id that can not name a folder throws here, before anything is written.
        val nextSpace = folders.of(next.userId)
        result.deviceToken?.let { token -> runCatching { deviceTokens.remember(next.username, token) } }
        // A phone that can not seal the session keeps it in memory: the user is signed in until the app ends.
        val kept = runCatching { sessions.save(next) }.isSuccess
        val content = if (_state.value.settings.legacyHandled) null else runCatching { folders.legacyContent() }.getOrNull()
        // The question belongs to the first account it is put to. Any other account gets no question and no
        // titles, and the old data stays unread until that account answers.
        val digest = sha256Hex(next.userId)
        val legacy = content?.takeIf { _state.value.settings.legacyAskedUser.let { asked -> asked == null || asked == digest } }
        synchronized(accountLock) {
            // A login of an account in doubt shows that it is still there: its folder is its own again.
            dropDoubt(result.user.id)
            // The account of a registration without an answer is found, whichever screen signed it in.
            forgetRegistration(result.user.username)
            switchAccount(next, nextSpace) {
                it.copy(
                    user = result.user, sessionEnded = false, legacy = legacy?.let(::question), legacyMoving = false,
                    unconfirmedDeletion = inDoubt.firstOrNull(),
                    // A session the keystore could not seal is not a full disk: Home says that the next start asks for the password.
                    sessionNotKept = !kept,
                )
            }
        }
        changeDevice {
            it.copy(accountSeen = true, legacyHandled = it.legacyHandled || content == null, legacyAskedUser = if (legacy != null) digest else it.legacyAskedUser)
        }
    }

    private fun question(old: LegacyContent) = LegacyQuestion(old.titles, old.teams, old.recordings, old.draft)

    /** The server ended the session that carried a call (401 AUTH_REQUIRED). An answer about an earlier session ends no later one. */
    private fun onSessionEnded(token: String) {
        session?.takeIf { it.token == token }?.let { leave(it, ended = true) }
    }

    /**
     * Leaves [leaving] on the phone, if it is still the signed-in session. The account's folder stays
     * for its next login. A session that carries a deletion without an answer leaves an
     * [UnconfirmedDeletion] behind, and its text then stands in place of `session_ended`, unless
     * [offer] is false: an answer showed that the account is still there, or its folder goes anyway.
     */
    private fun leave(leaving: Session, ended: Boolean, offer: Boolean = true) = synchronized(accountLock) {
        val current = session?.takeIf { it.token == leaving.token } ?: return@synchronized
        val doubt = if (offer && current.deletionUnanswered) UnconfirmedDeletion(current.userId, current.username) else null
        // The doubt is written before the session goes: a process that ends in between keeps one of the two.
        doubt?.let(::keepDoubt)
        runCatching { sessions.clear() }
        // The sign-up mode belongs to the server, which stays the same.
        switchAccount(null, null) {
            AccountUi(busy = it.busy, retryingAfterBusy = it.retryingAfterBusy, sessionEnded = ended && doubt == null, unconfirmedDeletion = inDoubt.firstOrNull(), signup = it.signup)
        }
    }

    /**
     * Puts [next] and its folder in place of the signed-in account, with that folder's data on
     * screen. A running upload and a followed analysis of the account that leaves stop; the server
     * keeps what it has, and the upload resumes from its offset after the next login.
     */
    private fun switchAccount(next: Session?, nextSpace: AccountSpace?, account: (AccountUi) -> AccountUi) {
        uploadJob?.cancel()
        readJob?.cancel()
        copyJob?.cancel()
        copyCheck?.second?.cancel()
        // The marks lie in the folder of the account that leaves, and go on after its next login.
        markJob?.cancel()
        refusedCopies.clear()
        watchJob?.cancel()
        refreshJob?.cancel()
        // The team calls of the account that leaves stop, and its pending Takım Kur id goes.
        cancelTeamCalls()
        synchronized(storeLock) {
            session = next
            space = nextSpace
            val stored = nextSpace?.let { runCatching { it.store.load() }.getOrNull() } ?: StoredState()
            _state.update {
                it.copy(
                    matches = stored.matches, teams = stored.teams, draft = stored.draft, detailQuestions = stored.detailQuestions, earlyEnds = stored.knownEarlyEnds(), upload = null, readingVideo = false, readingRecording = null,
                    recordingLengths = emptyMap(), recordingCopy = null,
                    captureEnded = false, videoRead = false, sourceProblem = null, removalProblem = null, saveFailed = false, recordings = listRecordings(), account = account(it.account),
                    serverTeams = TeamsUi(), phoneCopies = emptyMap(), checkingCopy = null, matchList = MatchList.UNREAD,
                )
            }
        }
        _analysis.value = AnalysisUi()
        pendingDecision = null
        claimRecording()
        endInterruptedCopy()
    }

    /**
     * Takes the account as the server now describes it, if [current] is still the signed-in session.
     * An account read names the [accountCallMarks] it left at in [readAt]: an account call that ran
     * meanwhile makes its answer an old one.
     */
    private fun updateUser(current: Session, user: AccountUser, change: AccountChange?, readAt: Int? = null) = synchronized(accountLock) {
        if (session?.token != current.token || user.id != current.userId) return@synchronized
        if (readAt != null && (readAt % 2 != 0 || readAt != accountCallMarks.get())) return@synchronized
        // The server answered for the session, so a deletion that got no answer did not happen.
        val next = current.copy(displayName = user.displayName, passwordTemporary = user.passwordTemporary, deletionUnanswered = false)
        session = next
        val kept = runCatching { sessions.save(next) }.isSuccess
        // The password screen went while this change was on its way: no screen is left to hand the password over.
        val notHandedOver = notHandedOverAtConfirmation.takeIf { change == AccountChange.PASSWORD }
        if (notHandedOver != null) notHandedOverAtConfirmation = null
        // A session that was never kept stays unkept until a save works: its own text says so, not the disk text.
        _state.update {
            it.copy(
                account = it.account.copy(
                    user = user, confirmed = change ?: it.account.confirmed, sessionNotKept = it.account.sessionNotKept && !kept,
                    newPasswordNotHandedOver = notHandedOver ?: it.account.newPasswordNotHandedOver,
                ),
                saveFailed = it.saveFailed || (!kept && !it.account.sessionNotKept),
            )
        }
    }
}
