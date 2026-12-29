package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.BuildConfig
import com.voleybolveveleybol.volleystat.model.AnalysisJob
import com.voleybolveveleybol.volleystat.model.AttemptOutcome
import com.voleybolveveleybol.volleystat.model.AttemptState
import com.voleybolveveleybol.volleystat.model.Correction
import com.voleybolveveleybol.volleystat.model.Coverage
import com.voleybolveveleybol.volleystat.model.Decision
import com.voleybolveveleybol.volleystat.model.InviteInfo
import com.voleybolveveleybol.volleystat.model.JoinAttempt
import com.voleybolveveleybol.volleystat.model.JoinTarget
import com.voleybolveveleybol.volleystat.model.LinkRef
import com.voleybolveveleybol.volleystat.model.MatchKind
import com.voleybolveveleybol.volleystat.model.MatchPart
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.PlayerLine
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewDeck
import com.voleybolveveleybol.volleystat.model.BlockedMember
import com.voleybolveveleybol.volleystat.model.Schedule
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.SeatCount
import com.voleybolveveleybol.volleystat.model.SeatCounts
import com.voleybolveveleybol.volleystat.model.ServerMatch
import com.voleybolveveleybol.volleystat.model.TeamInfo
import com.voleybolveveleybol.volleystat.model.TeamMember
import com.voleybolveveleybol.volleystat.model.TeamRole
import com.voleybolveveleybol.volleystat.model.SetPoint
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.StatValue
import com.voleybolveveleybol.volleystat.model.TeamStats
import com.voleybolveveleybol.volleystat.model.VideoCheck
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * A reply the server sent with an error status. [code] is the server's error code. [retryAfterSeconds]
 * is the server's Retry-After header, when it sent one (429 and 503). [contentType] is the Content-Type
 * of a 2xx answer the app could not read (UNEXPECTED_ANSWER), as it came; the registration's rule reads it.
 */
class ApiException(
    val status: Int, val code: String, message: String, val details: JSONObject, val retryAfterSeconds: Int? = null, val contentType: String? = null,
) : IOException(message) {
    /**
     * The registration's own rule: the answer may come after the server opened the account, so the app
     * marks the username, and the next try looks for the account with a login. Only a 5xx other than
     * SERVER_BUSY and 511, and a 2xx with a JSON Content-Type that the app can not read (UNEXPECTED_ANSWER),
     * mark; no answer to a request that left the phone marks too (AppViewModel.register). A 4xx comes before
     * the server changes anything, and SERVER_BUSY before it counts or writes anything. A 4xx
     * without the API's envelope marks none, nor does a 3xx, nor a 4xx or a 3xx whose
     * envelope names UNEXPECTED_ANSWER. The API answers a registration with JSON or a 5xx,
     * never with a 3xx, RFC 6585's 511 Network Authentication Required or a 2xx of another Content-Type: such
     * an answer most likely comes from a gateway or a captive portal that never passed the request
     * on, and the mark would send a login with the typed password to the account that holds
     * the username. The changes of the user's own account read the wider [outcomeUnknownAfter], which leaves
     * the outcome open after all of these answers. HTTP has no status of 600 or above and the API never sends
     * one, so such a status marks nothing either.
     */
    val leavesOutcomeUnknown: Boolean
        get() = (status in 500..599 && status != 511 && code != "SERVER_BUSY") || (status in 200..299 && code == "UNEXPECTED_ANSWER" && namesJson(contentType))

    /** An error status whose body carried no envelope of this API. Every error the API itself answers with has one, a wrong route included. */
    val withoutEnvelope: Boolean get() = code == "HTTP_$status"

    /**
     * The server's own word on what the request asked for: the same request gets the same answer. A busy server, a broken one and
     * whatever else stands before it can answer otherwise in a moment. A 401 speaks of the session and not of the request.
     */
    val refusesTheRequest: Boolean get() = status in 400..499 && status != 401 && status != 408 && status != 429 && !withoutEnvelope

    /**
     * No route of this API answers so: something between the phone and the server spoke in its place, a gateway that can not reach
     * it or a network that wants a login first. The server never saw the request, or its answer never came. A 5xx outside this list
     * can be the server itself, broken at the request, and so can a success in JSON that the app can not read.
     */
    val answeredByAnother: Boolean
        get() = when (status) {
            in 200..299 -> code == "UNEXPECTED_ANSWER" && !namesJson(contentType)
            in 300..399 -> true
            in 400..499, 502, 503, 504, 511 -> withoutEnvelope
            else -> false
        }
}

/** Whether a Content-Type header names JSON, as the API's answers do: application/json, with any parameters. */
private fun namesJson(contentType: String?): Boolean = contentType?.substringBefore(';')?.trim().equals("application/json", ignoreCase = true)

/**
 * The request never left the phone: the app could not open a connection to the server's address (the
 * connection was refused, the name did not resolve, no route led there, or no connection came within the
 * wait). Nothing of the request reached the server, so the server can not have acted on it.
 */
class RequestNotSent(cause: IOException) : IOException("The request never left the phone", cause)

/** An account as the server describes it (docs/API_V1.md, section 10). */
data class AccountUser(val id: String, val username: String, val displayName: String, val passwordTemporary: Boolean = false)

/** The answer to a registration or a login: the account, its new session and the phone's device token. */
class SignedIn(val user: AccountUser, val token: String, val expiresAt: String, val deviceToken: String?) {
    /** Printed, the answer never shows its secrets. */
    override fun toString() = "SignedIn(user=$user, expiresAt=$expiresAt, token=<hidden>, deviceToken=${if (deviceToken == null) "none" else "<hidden>"})"
}

/** How the server opens accounts, from health's `accounts.signup` (docs/API_V1.md section 10, "Kayıt kapısı"). */
enum class SignupMode {
    /** A registration needs neither a link nor an operator code (the default from server 0.10). */
    OPEN,
    /** A registration needs an invite link or an operator code (`VOLLEYSTAT_SIGNUP=link`). The screens take only the code so far. */
    LINK,
}

/** [signup] is null when health named no mode this app knows: an older server, or a value of a later version. */
data class Health(val maxVideoBytes: Long, val probeAvailable: Boolean, val signup: SignupMode? = null)

/** What the server is told about a match. Player names are never part of it. */
data class MatchInfo(
    val homeTeam: String,
    val awayTeam: String,
    val name: String? = null,
    val playedOn: String? = null,
    val venue: String? = null,
    val kind: String = "TRAINING",
    /** The rule the server counts the sets with. Only the request that creates the match sets it. */
    val rules: MatchRules = MatchRules.FIVB,
)
data class UploadTicket(val uploadId: String, val nextOffset: Long, val chunkSizeBytes: Int)
data class UploadStatus(val nextOffset: Long, val status: String, val videoId: String?)

/**
 * Blocking client for the local development API. Call it off the main thread.
 *
 * With a [token], every call carries it in `Authorization: Bearer`, and only there: no token ever
 * stands in an address. A call that carried it and got `401 AUTH_REQUIRED` reports the token to
 * [onAuthRequired] before it throws, so the app can end that one session.
 */
class ApiClient(
    /** The address every call of this client goes to. The view model compares it with the one it talks to when a login comes back. */
    val baseUrl: String,
    /**
     * How long the app waits for the answer to a correction, and for the list and the cards it
     * reads right after one. The screen that sent the correction keeps the user until all three
     * are there, so the wait is short: the server applies a correction in one small transaction.
     * The writes to a team wait as long, because their screens keep the user as well.
     */
    val correctionTimeoutMs: Int = CORRECTION_TIMEOUT_MS,
    private val token: String? = null,
    private val onAuthRequired: ((String) -> Unit)? = null,
    /** How long a body may stand still on its way out before the app calls the connection lost. */
    private val writeStallMs: Long = WRITE_STALL_MS,
) {
    companion object {
        const val CORRECTION_TIMEOUT_MS = 15_000
        /** The version of the app, on every request (docs/API_V1.md, section 3). */
        const val APP_HEADER = "X-VolleyStat-App"
        /** As long as the app waits for an answer. */
        const val WRITE_STALL_MS = 60_000L
        private const val WRITE_PART_BYTES = 64 * 1024
        /** Looks after the bodies on their way out. The thread sleeps while there is none. */
        private val writeWatch by lazy { Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "write-watch").apply { isDaemon = true } } }
        /** How much longer than the server's own wait the app waits for the answer to a poll. */
        const val POLL_MARGIN_MS = 3_000
        /** The most bytes the app reads of a logo: the server's limit for the large file is 36 KiB. */
        const val LOGO_READ_LIMIT = 64 * 1024
    }

    // ----- Accounts (docs/API_V1.md, section 10) -----
    // A password goes only into the body of these calls. Nothing here logs a body.

    /**
     * Opens an account. [operatorCode] is the operator's one-time sign-up code and [link] an invite; null sends none, and
     * the server refuses a registration that names both. An invite opens the account and nothing more: the person joins
     * the team with a [claim] of the new session.
     */
    fun register(username: String, displayName: String, password: String, operatorCode: String?, link: LinkRef? = null): SignedIn {
        val body = JSONObject().put("username", username).put("displayName", displayName).put("password", password)
            .putOpt("operatorCode", operatorCode).putOpt("link", link?.let(::linkJson))
        // The registration's rule reads the status and the Content-Type of a success the app can not read (ApiException.leavesOutcomeUnknown).
        val received = Received()
        return readable(received) { parseSignedIn(request("POST", "/auth/register", body.toString().toByteArray(), received = received)) }
    }

    /** Opens a session. [deviceToken] is the token this phone got at an earlier login of [username], if any. */
    fun login(username: String, password: String, deviceToken: String?): SignedIn {
        val body = JSONObject().put("username", username).put("password", password).putOpt("deviceToken", deviceToken)
        return readable { parseSignedIn(request("POST", "/auth/login", body.toString().toByteArray())) }
    }

    /** Ends this client's session on the server. Only the route's own 204 counts. */
    fun logout() {
        request("POST", "/auth/logout", "{}".toByteArray(), expectedStatus = 204)
    }

    fun me(): AccountUser = readable { parseUser(request("GET", "/me").getJSONObject("user")) }

    fun changeDisplayName(displayName: String): AccountUser =
        readable { parseUser(request("PUT", "/me/display-name", JSONObject().put("displayName", displayName).toString().toByteArray()).getJSONObject("user")) }

    /** Sets a new password. The server ends every other session of the account and forgets every device token of it. */
    fun changePassword(currentPassword: String, newPassword: String): AccountUser {
        val body = JSONObject().put("currentPassword", currentPassword).put("newPassword", newPassword)
        return readable { parseUser(request("PUT", "/me/password", body.toString().toByteArray()).getJSONObject("user")) }
    }

    /** Deletes the account on the server. Only the route's own 204 counts as deleted. */
    fun deleteAccount(password: String) {
        request("POST", "/me/delete", JSONObject().put("password", password).toString().toByteArray(), expectedStatus = 204)
    }

    private fun parseUser(json: JSONObject) = AccountUser(
        json.getString("id"), json.getString("username"), json.getString("displayName"), json.optBoolean("passwordTemporary", false),
    )

    private fun parseSignedIn(json: JSONObject): SignedIn {
        val session = json.getJSONObject("session")
        return SignedIn(parseUser(json.getJSONObject("user")), session.getString("token"), session.getString("expiresAt"), json.optStringOrNull("deviceToken"))
    }

    /**
     * An answer that came but lacks what this call reads is a failed call, not a crash. A call that passes
     * [received] gives the failure the status and the Content-Type of the answer it got.
     */
    private fun <T> readable(received: Received? = null, read: () -> T): T = try {
        read()
    } catch (error: org.json.JSONException) {
        throw ApiException(received?.status ?: 200, "UNEXPECTED_ANSWER", "The answer is not the one this call expects", JSONObject(), contentType = received?.contentType)
    }

    /** The status and the Content-Type of the 2xx answer a request got, filled by [request]. */
    private class Received {
        var status = 200
        var contentType: String? = null
    }

    // ----- Teams (docs/API_V1.md, section 10, Takımlar; slice B4) -----
    // A team id is chosen by the phone, so a creation whose answer was lost is repeated with the same id.
    // Every write but joins-seen keeps the user on its screen, so it waits only [correctionTimeoutMs] for the answer.

    /** The teams of the signed-in account, in the order it joined them. */
    fun teams(): List<TeamInfo> = readable { request("GET", "/teams").getJSONArray("teams").objects().map(::parseTeamInfo) }

    /**
     * Creates the team under [teamId], or reads the caller's team that already has it. The second value is true for the
     * server's 201 (a new team) and false for its 200 (the repeat of a creation that already happened). A null
     * [schedule] or [jersey] is left out of the body.
     */
    fun putTeam(teamId: String, name: String, substituteSeats: Int, captainSeat: Seat, schedule: Schedule?, jersey: Int?): Pair<TeamInfo, Boolean> {
        val body = JSONObject().put("name", name).put("substituteSeats", substituteSeats).put("captainSeat", captainSeat.name)
            .putOpt("schedule", schedule?.let(::scheduleJson)).putOpt("jersey", jersey)
        val received = Received()
        val team = readable(received) { parseTeamInfo(request("PUT", "/teams/$teamId", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs, received = received)) }
        return team to (received.status == 201)
    }

    fun team(teamId: String): TeamInfo = readable { parseTeamInfo(request("GET", "/teams/$teamId")) }

    /** Sets the name and the usual match day and time (captain). Both are named: a null [schedule] clears it. */
    fun teamSettings(teamId: String, name: String, schedule: Schedule?): TeamInfo {
        val body = JSONObject().put("name", name).put("schedule", schedule?.let(::scheduleJson) ?: JSONObject.NULL)
        return readable { parseTeamInfo(request("PUT", "/teams/$teamId/settings", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs)) }
    }

    /**
     * The final state the captain wants: the substitute count and the members whose seat type changes. The server checks
     * the final state, so the same request twice changes nothing; the 6 starter seats are never named.
     */
    fun teamSeats(teamId: String, substituteSeats: Int, moves: Map<String, Seat>): TeamInfo {
        val body = JSONObject().put("substituteSeats", substituteSeats)
            .put("moves", JSONArray(moves.map { (userId, seat) -> JSONObject().put("userId", userId).put("seat", seat.name) }))
        return readable { parseTeamInfo(request("PUT", "/teams/$teamId/seats", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs)) }
    }

    /** Moves the captain's mark for the new-member badge to [upTo], the newest join the team screen showed. */
    fun joinsSeen(teamId: String, upTo: String) {
        request("POST", "/teams/$teamId/joins-seen", JSONObject().put("upTo", upTo).toString().toByteArray(), expectedStatus = 204)
    }

    /** Deletes the team with its seats, memberships and blocks (captain). Only the route's own 204 counts. */
    fun deleteTeam(teamId: String) {
        request("DELETE", "/teams/$teamId", timeoutMs = correctionTimeoutMs, expectedStatus = 204)
    }

    /** Sets a member's jersey; null clears it. A member sets their own, the captain anyone's. The answer is the member's row. */
    fun setJersey(teamId: String, userId: String, jersey: Int?): TeamMember {
        val body = JSONObject().put("jersey", jersey ?: JSONObject.NULL)
        return readable { parseMember(request("PUT", "/teams/$teamId/members/$userId/jersey", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs)) }
    }

    /**
     * Ends a membership: the account's own id leaves the team, another member's id removes that member (captain), and the
     * server blocks the removed account in the team's seat pool. Only the route's own 204 counts.
     */
    fun removeMember(teamId: String, userId: String) {
        request("DELETE", "/teams/$teamId/members/$userId", timeoutMs = correctionTimeoutMs, expectedStatus = 204)
    }

    /** The accounts the captain removed, in the order of their removal (captain). */
    fun blocks(teamId: String): List<BlockedMember> = readable {
        request("GET", "/teams/$teamId/blocks").getJSONArray("blocked").objects().map {
            BlockedMember(it.getString("userId"), it.getString("displayName"), it.getString("blockedAt"))
        }
    }

    /** Lifts the block of [userId] (captain). The server answers 204 also when no block was there. */
    fun unblock(teamId: String, userId: String) {
        request("DELETE", "/teams/$teamId/blocks/$userId", timeoutMs = correctionTimeoutMs, expectedStatus = 204)
    }

    /** Hands the captaincy to the member [userId]. The answer shows the team as the old captain now sees it, as a member. */
    fun transferCaptain(teamId: String, userId: String): TeamInfo =
        readable { parseTeamInfo(request("POST", "/teams/$teamId/captain", JSONObject().put("userId", userId).toString().toByteArray(), timeoutMs = correctionTimeoutMs)) }

    /** Sends the logo's two lossy WebP files (captain) and reads the logo's new version. */
    fun putLogo(teamId: String, large: ByteArray, small: ByteArray): Int {
        val encoder = Base64.getEncoder()
        val body = JSONObject().put("large", encoder.encodeToString(large)).put("small", encoder.encodeToString(small))
        return readable { request("PUT", "/teams/$teamId/logo", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs).getJSONObject("logo").getInt("version") }
    }

    /** Removes the logo (captain). Only the route's own 204 counts. */
    fun deleteLogo(teamId: String) {
        request("DELETE", "/teams/$teamId/logo", timeoutMs = correctionTimeoutMs, expectedStatus = 204)
    }

    /**
     * The bytes of the team's logo in [size] (`large` or `small`), or null when the team has none (404 LOGO_NOT_FOUND).
     * The server sends at most 36 KiB; an answer above [LOGO_READ_LIMIT] is no logo of this API, and the app reads no
     * more of it.
     */
    fun logo(teamId: String, size: String): ByteArray? = try {
        exchange("GET", "/teams/$teamId/logo?size=$size") { connection, status ->
            connection.inputStream.use { stream ->
                val bytes = stream.readNBytesCompat(LOGO_READ_LIMIT + 1)
                if (bytes.size > LOGO_READ_LIMIT) throw ApiException(status, "UNEXPECTED_ANSWER", "The logo is larger than any logo of this API", JSONObject())
                bytes
            }
        }
    } catch (error: ApiException) {
        if (error.code != "LOGO_NOT_FOUND") throw error
        null
    }

    private fun parseMember(json: JSONObject) = TeamMember(
        json.getString("userId"), json.getString("displayName"), json.intOrNull("jersey"), json.enumOf("role"), json.enumOf("seat"), json.getString("joinedAt"),
    )

    private fun scheduleJson(schedule: Schedule) = JSONObject().put("weekday", schedule.weekday).put("time", schedule.time)

    /** A value of an enum this app knows. Any other value is an answer the app can not read, as a missing field is. */
    private inline fun <reified T : Enum<T>> JSONObject.enumOf(name: String): T =
        enumValues<T>().firstOrNull { it.name == getString(name) } ?: throw org.json.JSONException("$name: ${getString(name)}")

    /** A text that has to be there. getString() would read a JSON null as the four letters "null". */
    private fun JSONObject.text(name: String): String = get(name) as? String ?: throw org.json.JSONException("$name: ${get(name)}")

    private fun parseSchedule(team: JSONObject) = team.optJSONObject("schedule")?.let { Schedule(it.getInt("weekday"), it.text("time")) }

    private fun parseSeatCount(json: JSONObject) = SeatCount(json.getInt("seats"), json.getInt("taken"), json.getInt("left"), json.getInt("deciding"))

    /** The Team shape (docs/API_V1.md section 10, Takımlar). */
    private fun parseTeamInfo(json: JSONObject): TeamInfo {
        val seats = json.getJSONObject("seats")
        return TeamInfo(
            id = json.getString("id"), poolId = json.getString("poolId"), name = json.getString("name"), tag = json.getString("tag"),
            schedule = parseSchedule(json),
            logoVersion = json.optJSONObject("logo")?.getInt("version"),
            myRole = json.enumOf("myRole"), mySeat = json.enumOf("mySeat"), myJersey = json.intOrNull("myJersey"), newJoins = json.intOrNull("newJoins"),
            members = json.getJSONArray("members").objects().map(::parseMember),
            seats = SeatCounts(parseSeatCount(seats.getJSONObject("starter")), parseSeatCount(seats.getJSONObject("substitute"))),
            waiting = seats.intOrNull("waiting"),
            invite = json.optJSONObject("invite")?.let(::parseInvite),
        )
    }

    /** An invite in a Team answer. Only the answer that made it carries the token and the code. */
    private fun parseInvite(json: JSONObject) = InviteInfo(
        json.enumOf("state"), json.optStringOrNull("closedReason"), json.getString("expiresAt"), json.optStringOrNull("token"), json.optStringOrNull("code"),
    )

    // ----- Joining a team (docs/API_V1.md, section 10, Katılma) -----
    // A person has at most one open attempt at a team, and a repeated decision finds the state that the first one reached,
    // so the app can send each of these calls again after a lost answer. A token and a code go only into a body.

    /**
     * Asks for a seat in the team that [link] leads to: the answer keeps a free seat for the person or names the place
     * in the queue. A person with an open attempt there gets that one back, also from another phone.
     */
    fun claim(link: LinkRef): JoinAttempt = postAttempt("", JSONObject().put("link", linkJson(link)))

    /**
     * Reads the attempt. With the [view] of the last answer the server answers once something changed, or after
     * [waitSeconds] (15 at most); without one it answers at once. The poll also tells the server that a waiting person
     * is still there, so the app gives a poll up soon after the server should have answered: a lost answer then costs
     * no place in the queue.
     */
    fun attempt(id: String, view: String?, waitSeconds: Int): JoinAttempt {
        val seen = if (view == null) "" else "view=${URLEncoder.encode(view, "UTF-8")}&"
        return readable { parseAttempt(request("GET", "/join-attempts/$id?${seen}wait=$waitSeconds", timeoutMs = waitSeconds * 1_000 + POLL_MARGIN_MS)) }
    }

    /** Tells the server that the phone shows the offered seat. The person's time to decide starts with it. */
    fun acknowledge(id: String): JoinAttempt = postAttempt("/$id/ack", JSONObject())

    /** Sends what the person decided about the kept seat, or that the countdown of the phone ended. */
    fun decide(id: String, decision: Decision): JoinAttempt = postAttempt("/$id/decision", JSONObject().put("decision", decision.name))

    /** Leaves the queue or gives the seat back. Only the route's own 204 counts; a closed attempt gets it too. */
    fun leaveAttempt(id: String) {
        request("DELETE", "/join-attempts/$id", timeoutMs = correctionTimeoutMs, expectedStatus = 204)
    }

    private fun postAttempt(path: String, body: JSONObject): JoinAttempt =
        readable { parseAttempt(request("POST", "/join-attempts$path", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs)) }

    private fun linkJson(link: LinkRef) = when (link) {
        is LinkRef.Token -> JSONObject().put("token", link.token)
        is LinkRef.Code -> JSONObject().put("code", link.code)
    }

    /** Reads the seat and the number that the state of the attempt promises, and no number that belongs to another state. */
    private fun parseAttempt(json: JSONObject): JoinAttempt {
        val state = json.enumOf<AttemptState>("state")
        val seats = json.getJSONObject("seats")
        return JoinAttempt(
            id = json.text("id"), state = state, reason = json.optStringOrNull("reason"),
            seat = if (json.isNull("seat") && !state.hasSeat) null else json.enumOf<Seat>("seat"), target = parseTarget(json.getJSONObject("target")),
            seats = SeatCounts(parseSeatCount(seats.getJSONObject("starter")), parseSeatCount(seats.getJSONObject("substitute"))),
            ahead = if (state == AttemptState.WAITING) json.getJSONObject("queue").getInt("ahead") else null,
            offerRemainingMs = if (state == AttemptState.OFFERED) json.getJSONObject("offer").getLong("remainingMs") else null,
            decisionRemainingMs = if (state == AttemptState.HOLDING) json.getJSONObject("decision").getLong("remainingMs") else null,
            outcome = if (state.open) null else parseOutcome(json.getJSONObject("outcome")),
            linkLive = json.getJSONObject("link").getBoolean("live"), view = json.text("view"),
            waitedMs = json.getLong("waitedMs"), serverTime = json.getLong("serverTime"), pollLimited = json.optBoolean("pollLimited", false),
        )
    }

    /** The invites this app knows lead to a team, so an attempt at anything else has no team to read. */
    private fun parseTarget(json: JSONObject): JoinTarget {
        val team = json.getJSONObject("team")
        return JoinTarget(json.text("poolId"), team.text("id"), team.text("name"), team.text("tag"), team.intOrNull("logoVersion"), parseSchedule(team))
    }

    private fun parseOutcome(json: JSONObject) = AttemptOutcome(
        // Null says that nobody decided. An answer without the field says nothing.
        if (json.get("decidedHere") == JSONObject.NULL) null else json.getBoolean("decidedHere"), json.getBoolean("lateAccept"), json.getBoolean("acceptArrivedInTime"),
        json.intOrNull("offerWindowS"),
    )

    /**
     * Every version of the server names the size of the videos it takes. An answer without it comes from something else at this
     * address, a network that says yes to everything among them.
     */
    fun health(): Health {
        val received = Received()
        return readable(received) {
            val json = request("GET", "/health", timeoutMs = 5_000, received = received)
            Health(
                maxVideoBytes = json.getLong("maxVideoBytes"),
                probeAvailable = json.optString("mediaProbe") == "available",
                // Server 0.10 names the mode in accounts.signup. Anything else (no accounts, no signup, another value) is unread.
                signup = json.optJSONObject("accounts")?.opt("signup")?.let { value -> SignupMode.entries.firstOrNull { it.name == value } },
            )
        }
    }

    /**
     * Creates the match under [matchId], an id this phone chose, or finds it already there.
     * The call can be repeated: the server never creates a second match and never changes the first. The call reads
     * nothing from the answer but its Content-Type: an empty page of a captive portal is no match the server has.
     */
    fun putMatch(matchId: String, match: MatchInfo) {
        val body = JSONObject().put("homeTeamName", match.homeTeam).put("awayTeamName", match.awayTeam)
            .putOpt("name", match.name).putOpt("playedOn", match.playedOn).putOpt("venue", match.venue)
            .put("kind", match.kind).put("rules", rulesJson(match.rules))
        val received = Received()
        request("PUT", "/matches/$matchId", body.toString().toByteArray(), received = received)
        if (!namesJson(received.contentType)) {
            throw ApiException(received.status, "UNEXPECTED_ANSWER", "The answer is not JSON", JSONObject(), contentType = received.contentType)
        }
    }

    /**
     * Sets the rule the server counts the sets of the match with. The request names the whole rule,
     * so repeating it after a lost answer changes nothing more. It also names the rule of the list
     * the app last read ([seen]): while the match has another rule, a request the app gave up on
     * that arrives late is refused as stale and does not undo a later change to another rule. The
     * server moves the rally list of the match on, and a confirmation given under the old rule
     * lapses. The answer is not read.
     */
    fun putMatchRules(matchId: String, rules: MatchRules, seen: MatchRules) {
        val body = rulesJson(rules).put("expectedRules", rulesJson(seen))
        request("PUT", "/matches/$matchId/rules", body.toString().toByteArray(), timeoutMs = correctionTimeoutMs)
    }

    private fun rulesJson(rules: MatchRules) = JSONObject()
        .put("setsToWin", rules.setsToWin).put("setTarget", rules.setTarget).put("decidingSetTarget", rules.decidingSetTarget)

    private fun parseRules(json: JSONObject) = MatchRules(json.getInt("setsToWin"), json.getInt("setTarget"), json.getInt("decidingSetTarget"))

    fun createUpload(matchId: String, fileName: String, sizeBytes: Long, mimeType: String, sha256: String): UploadTicket {
        val body = JSONObject().put("fileName", fileName).put("sizeBytes", sizeBytes).put("mimeType", mimeType)
            .put("rightsAttested", true).put("allowTraining", false).put("clientSha256", sha256)
        val received = Received()
        return readable(received) {
            val json = request("POST", "/matches/$matchId/uploads", body.toString().toByteArray(), received = received)
            UploadTicket(json.getString("uploadId"), json.getLong("nextOffset"), json.getInt("chunkSizeBytes"))
        }
    }

    fun uploadStatus(uploadId: String): UploadStatus {
        val received = Received()
        return readable(received) {
            val json = request("GET", "/uploads/$uploadId", received = received)
            UploadStatus(json.getLong("nextOffset"), json.getString("status"), json.optStringOrNull("videoId"))
        }
    }

    /** Returns the offset the server expects next. */
    fun putChunk(uploadId: String, offset: Long, buffer: ByteArray, length: Int): Long {
        val received = Received()
        return readable(received) { request("PUT", "/uploads/$uploadId/chunks?offset=$offset", buffer, length, "application/octet-stream", received = received).getLong("nextOffset") }
    }

    /** The server hashes and probes the whole file here, so this call can take minutes. */
    fun complete(uploadId: String): VideoCheck {
        val received = Received()
        return readable(received) { parseVideo(request("POST", "/uploads/$uploadId/complete", ByteArray(0), timeoutMs = 300_000, received = received)) }
    }

    fun video(videoId: String): VideoCheck {
        val received = Received()
        return readable(received) { parseVideo(request("GET", "/videos/$videoId", received = received)) }
    }

    /**
     * The matches of the signed-in account, the newest first (docs/API_V1.md, section 1). A server before 0.14 has no such route
     * and refuses the request.
     */
    fun matches(timeoutMs: Int = 60_000): List<ServerMatch> {
        val received = Received()
        return readable(received) { request("GET", "/matches", timeoutMs = timeoutMs, received = received).getJSONArray("matches").objects().map(::parseMatch) }
    }

    /** Asks for one match. The server that does not have it answers MATCH_NOT_FOUND, and NOT_A_MEMBER when it has it for another account. */
    fun findMatch(matchId: String, timeoutMs: Int = 60_000) {
        val received = Received()
        readable(received) { request("GET", "/matches/$matchId", timeoutMs = timeoutMs, received = received).getString("id") }
    }

    private fun parseMatch(json: JSONObject): ServerMatch {
        val upload = json.optJSONObject("upload")
        return ServerMatch(
            id = json.getString("id"), homeTeam = json.getString("homeTeamName"), awayTeam = json.getString("awayTeamName"),
            createdAtMs = json.getString("createdAt").let { text ->
                try {
                    Instant.parse(text).toEpochMilli()
                } catch (error: DateTimeParseException) {
                    throw org.json.JSONException("createdAt: $text")
                }
            },
            name = json.optStringOrNull("name"), playedOn = json.optStringOrNull("playedOn"), venue = json.optStringOrNull("venue"),
            // Only a label, so one that this app does not know costs no match.
            kind = MatchKind.entries.firstOrNull { it.name == json.optString("kind") } ?: MatchKind.TRAINING,
            rules = parseRules(json.getJSONObject("rules")),
            uploadId = upload?.getString("uploadId"), sentBytes = upload?.getLong("nextOffset") ?: 0,
            check = json.optJSONObject("video")?.let(::parseVideo), analysis = json.optJSONObject("analysis")?.let(::parseJob)?.summary,
        )
    }

    /**
     * Removes the match and everything the server holds for it: uploads, videos, analyses and decisions.
     * Only the route's own 204 counts as deleted; any other answer throws.
     */
    fun deleteMatch(matchId: String) {
        request("DELETE", "/matches/$matchId", expectedStatus = 204)
    }

    // ----- Analysis, review and report (docs/API_V1.md) -----

    /** Address the player streams a video from. The server answers Range requests. */
    fun videoContentUrl(videoId: String): String = baseUrl.trimEnd('/') + "/videos/$videoId/content"

    /** Asks for an analysis. Throws ApiException with code MODEL_NOT_CONFIGURED when the server has no analyzer. */
    fun startAnalysis(videoId: String, idempotencyKey: String, timeoutMs: Int = 60_000): AnalysisJob =
        parseJob(request("POST", "/videos/$videoId/analyses", ByteArray(0), timeoutMs = timeoutMs, headers = mapOf("Idempotency-Key" to idempotencyKey)))

    /** The latest job of a video, or null when it never had one. A video the server does not know is an error, not "no job". */
    fun latestAnalysis(videoId: String, timeoutMs: Int = 60_000): AnalysisJob? = try {
        parseJob(request("GET", "/videos/$videoId/analyses/latest", timeoutMs = timeoutMs))
    } catch (error: ApiException) {
        if (error.code != "ANALYSIS_NOT_FOUND") throw error
        null
    }

    fun reviewCards(jobId: String, scope: String, timeoutMs: Int = 60_000): ReviewDeck {
        val json = request("GET", "/analyses/$jobId/review-cards?scope=$scope", timeoutMs = timeoutMs)
        val position = json.getJSONObject("position")
        return ReviewDeck(json.getJSONArray("cards").objects().map(::parseCard), position.getInt("answered"), position.getInt("total"))
    }

    /** Records one decision. A stale [expectedVersion] throws ApiException with code REVIEW_STALE_VERSION. */
    fun decide(cardId: String, selection: String, expectedVersion: Int, idempotencyKey: String): AnalysisJob {
        val body = JSONObject().put("selection", selection).put("expectedVersion", expectedVersion).put("idempotencyKey", idempotencyKey)
        return parseJob(request("POST", "/review-cards/$cardId/decisions", body.toString().toByteArray()).getJSONObject("job"))
    }

    // ----- Corrections of the rally list (docs/API_V1.md, section 9) -----
    // Every correction names the version of the list the user was looking at. The server refuses a
    // correction of a list that has moved on with code RALLY_LIST_STALE, so none applies twice.

    fun rallies(jobId: String, timeoutMs: Int = 60_000): RallyList {
        val json = request("GET", "/analyses/$jobId/rallies", timeoutMs = timeoutMs)
        // A list without its rule comes from a server before 0.6, which counts every match with the FIVB rule.
        return RallyList(
            json.getJSONArray("rallies").objects().map(::parseRally), json.getInt("rallyListVersion"),
            json.getBoolean("listConfirmed"), json.getLong("videoDurationMs"), json.getJSONArray("matches").objects().map(::parsePart),
            parseRules(json.getJSONObject("rules")),
        )
    }

    fun addRally(jobId: String, startMs: Long, endMs: Long, listVersion: Int): Correction =
        correction("/analyses/$jobId/rallies", JSONObject().put("startMs", startMs).put("endMs", endMs), listVersion)

    fun moveRally(rallyId: String, startMs: Long, endMs: Long, listVersion: Int): Correction =
        correction("/rallies/$rallyId/move", JSONObject().put("startMs", startMs).put("endMs", endMs), listVersion)

    fun splitRally(rallyId: String, atMs: Long, listVersion: Int): Correction =
        correction("/rallies/$rallyId/split", JSONObject().put("atMs", atMs), listVersion)

    fun mergeWithPrevious(rallyId: String, listVersion: Int): Correction =
        correction("/rallies/$rallyId/merge-previous", JSONObject(), listVersion)

    /** Records the user's statement that the list holds every rally of the video. */
    fun confirmRallyList(jobId: String, listVersion: Int): AnalysisJob =
        parseJob(
            request("POST", "/analyses/$jobId/rally-list/confirm", JSONObject().put("expectedListVersion", listVersion).toString().toByteArray(), timeoutMs = correctionTimeoutMs)
                .getJSONObject("job")
        )

    private fun correction(path: String, body: JSONObject, listVersion: Int): Correction {
        val json = request("POST", path, body.put("expectedListVersion", listVersion).toString().toByteArray(), timeoutMs = correctionTimeoutMs)
        val removed = json.getJSONArray("removed")
        return Correction(json.getJSONArray("affected").objects().map(::parseRally), List(removed.length()) { removed.getString(it) }, parseJob(json.getJSONObject("job")))
    }

    private fun parseSet(json: JSONObject) = SetScore(json.getInt("number"), json.getInt("home"), json.getInt("away"), json.getBoolean("complete"))

    // A null stays null: an unknown number never becomes 0 on the way to the screen.
    private fun parseValue(team: JSONObject, name: String) = team.getJSONObject(name).let { StatValue(if (it.isNull("value")) null else it.getInt("value"), it.getString("status")) }

    private fun parseTeam(team: JSONObject) =
        TeamStats(parseValue(team, "points"), parseValue(team, "attackPoints"), parseValue(team, "blockPoints"), parseValue(team, "aces"), parseValue(team, "opponentErrors"))

    private fun parsePlayers(players: JSONArray) = players.objects().map {
        PlayerLine(it.getString("side") == "HOME", it.getInt("jersey"), it.getInt("points"), it.getInt("attackPoints"), it.getInt("blockPoints"), it.getInt("aces"))
    }

    private fun JSONObject.intOrNull(name: String) = if (isNull(name)) null else getInt(name)

    /** One part of a video. The rally list sends no statistics, so those stay null there. */
    private fun parsePart(json: JSONObject): MatchPart {
        val setsWon = json.getJSONObject("setsWon")
        val teams = json.optJSONObject("teams")
        val unattributed = json.optJSONObject("unattributed")
        return MatchPart(
            number = json.getInt("number"), kind = json.getString("kind"), winner = json.optStringOrNull("winner"),
            setsWonHome = setsWon.getInt("home"), setsWonAway = setsWon.getInt("away"),
            sets = json.getJSONArray("sets").objects().map(::parseSet),
            firstRally = json.getInt("firstRally"), lastRally = json.getInt("lastRally"),
            home = teams?.let { parseTeam(it.getJSONObject("home")) }, away = teams?.let { parseTeam(it.getJSONObject("away")) },
            players = json.optJSONArray("players")?.let(::parsePlayers).orEmpty(),
            unattributedHome = unattributed?.intOrNull("home"), unattributedAway = unattributed?.intOrNull("away"),
        )
    }

    private fun parseRally(json: JSONObject) = Rally(
        id = json.getString("id"), sequence = json.getInt("sequence"), startMs = json.getLong("startMs"), endMs = json.getLong("endMs"),
        fromAnalyzer = json.getString("origin") == "ANALYZER", status = json.getString("status"), winner = json.optStringOrNull("winner"),
        scoreAfter = json.optJSONObject("scoreAfter")?.let { SetPoint(it.getInt("set"), it.getInt("home"), it.getInt("away"), it.getInt("match")) },
    )

    /** The report of a match, or null when the match has no analysis job. */
    fun report(matchId: String): MatchReport? = try {
        parseReport(request("GET", "/matches/$matchId/report"))
    } catch (error: ApiException) {
        if (error.status != 404) throw error
        null
    }

    private fun parseJob(json: JSONObject): AnalysisJob {
        val progress = json.optJSONObject("progress")
        val analyzer = json.getJSONObject("analyzer")
        val counts = json.getJSONObject("counts")
        return AnalysisJob(
            id = json.getString("id"), videoId = json.getString("videoId"), state = json.getString("state"),
            stage = json.optStringOrNull("stage"),
            progressDone = progress?.getLong("done"), progressTotal = progress?.getLong("total"),
            analyzerId = analyzer.getString("id"), analyzerKind = analyzer.getString("kind"),
            mock = json.getBoolean("mock"),
            failureCode = json.optJSONObject("failure")?.getString("code"),
            rallies = counts.getInt("rallies"), reviewOpen = counts.getInt("reviewOpen"), reviewTotal = counts.getInt("reviewTotal"),
            // Not there: a server that does not tell the two numbers apart. There and null: the analysis failed, and nobody knows the number.
            proposed = if (counts.has("proposed")) counts.intOrNull("proposed") else counts.getInt("rallies"),
            rallyListVersion = json.optInt("rallyListVersion", 0), listConfirmed = json.optBoolean("listConfirmed", false),
        ).let { job -> if (json.has("canAddRallies")) job.copy(canAddRallies = json.getBoolean("canAddRallies")) else job }
    }

    private fun parseCard(json: JSONObject) = ReviewCard(
        id = json.getString("id"), rallyId = json.getString("rallyId"), rallySequence = json.getInt("rallySequence"),
        questionType = json.getString("questionType"), scope = json.getString("scope"),
        clipStartMs = json.getLong("clipStartMs"), clipEndMs = json.getLong("clipEndMs"),
        suggestedValue = json.optStringOrNull("suggestedValue"),
        options = json.getJSONArray("options").let { options -> List(options.length()) { options.getString(it) } },
        status = json.getString("status"), answer = json.optStringOrNull("answer"), version = json.getInt("version"),
    )

    private fun parseReport(json: JSONObject): MatchReport {
        val analyzer = json.getJSONObject("analyzer")
        val rallies = json.getJSONObject("rallies")
        val score = json.getJSONObject("score")
        val teams = json.getJSONObject("teams")
        val unattributed = json.getJSONObject("unattributed")
        return MatchReport(
            jobId = json.getString("jobId"), analyzerId = analyzer.getString("id"), analyzerKind = analyzer.getString("kind"),
            mock = json.getBoolean("mock"), verificationStatus = json.getString("verificationStatus"),
            ralliesProposed = rallies.intOrNull("proposed"), ralliesTotal = if (rallies.has("total")) rallies.getInt("total") else rallies.getInt("proposed"),
            ralliesVerified = rallies.getInt("verified"), ralliesRejected = rallies.getInt("rejected"),
            ralliesUnresolved = rallies.getInt("unresolved"), ralliesOpen = rallies.getInt("open"),
            scoreStatus = score.getString("status"),
            matches = score.getJSONArray("matches").objects().map(::parsePart),
            scoreStoppedAtRally = score.intOrNull("stoppedAtRally"),
            unplacedRallies = score.getInt("unplacedRallies"),
            ralliesMayBeMissing = json.optBoolean("ralliesMayBeMissing", false),
            listConfirmed = json.optJSONObject("rallyList")?.optBoolean("confirmed", false) ?: false,
            corrections = json.optJSONObject("rallyList")?.optInt("corrections", 0) ?: 0,
            ralliesUserCreated = rallies.optInt("userCreated", 0),
            home = parseTeam(teams.getJSONObject("home")), away = parseTeam(teams.getJSONObject("away")),
            players = parsePlayers(json.getJSONArray("players")),
            unattributedHome = unattributed.intOrNull("home"), unattributedAway = unattributed.intOrNull("away"),
            coverage = json.getJSONArray("coverage").objects().map { Coverage(it.getString("metricId"), it.getInt("eligibleN"), it.getInt("verifiedN")) },
            rules = json.optJSONObject("rules")?.let { rules -> runCatching { parseRules(rules) }.getOrNull() },
            failureCode = json.optJSONObject("failure")?.getString("code"),
        )
    }

    private fun parseVideo(json: JSONObject): VideoCheck {
        val quality = json.getJSONObject("quality")
        val media = quality.optJSONObject("media")
        val warnings = quality.optJSONArray("warnings")
        return VideoCheck(
            videoId = json.getString("id"),
            status = json.getString("status"),
            rejectCode = quality.optStringOrNull("rejectCode"),
            width = media?.takeUnless { it.isNull("width") }?.getInt("width"),
            height = media?.takeUnless { it.isNull("height") }?.getInt("height"),
            fps = media?.takeUnless { it.isNull("fpsAverage") }?.getDouble("fpsAverage"),
            durationMs = media?.takeUnless { it.isNull("durationMs") }?.getLong("durationMs"),
            codec = media?.optStringOrNull("codec"),
            warnings = if (warnings == null) emptyList() else List(warnings.length()) { warnings.getString(it) },
            sizeBytes = if (json.isNull("sizeBytes")) null else json.getLong("sizeBytes"),
        )
    }

    private fun request(
        method: String,
        path: String,
        body: ByteArray? = null,
        length: Int = body?.size ?: 0,
        contentType: String = "application/json",
        timeoutMs: Int = 60_000,
        headers: Map<String, String> = emptyMap(),
        expectedStatus: Int? = null,
        received: Received? = null,
    ): JSONObject = exchange(method, path, body, length, contentType, timeoutMs, headers, expectedStatus, received) { connection, status ->
        val text = connection.inputStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        // An answer that is not JSON comes from something that is not this API. It is a failed
        // call like any other, not a crash.
        if (text.isBlank()) JSONObject() else try {
            JSONObject(text)
        } catch (error: org.json.JSONException) {
            throw ApiException(status, "UNEXPECTED_ANSWER", "The answer is not JSON", JSONObject(), contentType = connection.contentType)
        }
    }

    /**
     * Sends one request and hands a 2xx answer to [read], which reads the body as the call needs it: JSON for every call
     * but the logo's bytes. Any other answer becomes an [ApiException], and a 401 AUTH_REQUIRED to a request that carried
     * the session ends that session first.
     */
    private fun <T> exchange(
        method: String,
        path: String,
        body: ByteArray? = null,
        length: Int = body?.size ?: 0,
        contentType: String = "application/json",
        timeoutMs: Int = 60_000,
        headers: Map<String, String> = emptyMap(),
        expectedStatus: Int? = null,
        received: Received? = null,
        read: (HttpURLConnection, Int) -> T,
    ): T {
        // An address the phone can not even read (a build without a server address) sends nothing either.
        val connection = try {
            URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        } catch (error: IOException) {
            throw RequestNotSent(error)
        }
        try {
            connection.requestMethod = method
            connection.connectTimeout = 5_000
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = false
            if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
            // An app that does not name itself is an old one to the server, and gets a list that a person made as a failed analysis.
            connection.setRequestProperty(APP_HEADER, BuildConfig.VERSION_NAME)
            headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", contentType)
                // A streamed body can not be sent a second time, so the HTTP stack never repeats a request
                // on its own after a lost answer. A register or a login that went out twice would be wrong.
                connection.setFixedLengthStreamingMode(length)
            }
            // The connection is opened on its own, before any of the body goes: a failure here (refused, no such
            // name, no route, no connection within the wait) means that the request never left the phone.
            try {
                connection.connect()
            } catch (error: IOException) {
                throw RequestNotSent(error)
            }
            if (body != null) connection.outputStream.use { it.writeWatched(body, length, connection) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val text = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val error = runCatching { JSONObject(text).getJSONObject("error") }.getOrNull()
                val failure = ApiException(
                    status = status,
                    code = error?.optString("code").orEmpty().ifEmpty { unreadable401(status, path, token != null, connection) ?: "HTTP_$status" },
                    message = error?.optString("message").orEmpty().ifEmpty { "HTTP $status" },
                    details = error?.optJSONObject("details") ?: JSONObject(),
                    retryAfterSeconds = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull()?.takeIf { it >= 0 },
                )
                // The session this call carried has ended. A call without one, or a wrong password at login, ends nothing.
                if (status == 401 && failure.code == "AUTH_REQUIRED" && token != null) onAuthRequired?.invoke(token)
                throw failure
            }
            if (expectedStatus != null && status != expectedStatus) {
                throw ApiException(status, "UNEXPECTED_ANSWER", "HTTP $status where $expectedStatus was expected", JSONObject())
            }
            received?.status = status
            received?.contentType = connection.contentType
            return read(connection, status)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Writes [body] in small parts and closes [connection] when no part moves for [writeStallMs]. HttpURLConnection has
     * no timeout for a write. Behind a router that lost its own line, a chunk would stand still for many minutes until
     * TCP gives up: the upload would show no reason, and a pause would wait as long. A small body needs no watch,
     * because the socket takes it whole and the wait for the answer has a timeout.
     */
    private fun OutputStream.writeWatched(body: ByteArray, length: Int, connection: HttpURLConnection) {
        if (length <= WRITE_PART_BYTES) return write(body, 0, length)
        val movedAt = AtomicLong(System.nanoTime())
        val every = (writeStallMs / 4).coerceAtLeast(1)
        val watch = writeWatch.scheduleWithFixedDelay({
            if (System.nanoTime() - movedAt.get() > writeStallMs * 1_000_000) connection.disconnect()
        }, every, every, TimeUnit.MILLISECONDS)
        try {
            var written = 0
            while (written < length) {
                val part = minOf(WRITE_PART_BYTES, length - written)
                write(body, written, part)
                written += part
                movedAt.set(System.nanoTime())
            }
        } finally {
            watch.cancel(false)
        }
    }
}

/**
 * The code of a 401 whose body did not arrive. The JVM's HttpURLConnection drops the body of a 401
 * to a streamed request, because it can not send that request again; Android's keeps it. Such an
 * answer is read by the contract of docs/API_V1.md section 10 only when it names the Bearer scheme,
 * as this API's 401 always does, and only on two kinds of request: the login route answers 401 only
 * with LOGIN_FAILED, and a request that [carriedSession] gets 401 only with AUTH_REQUIRED, which ends
 * that session. A request without a session to any other route has no session to end, and the API
 * never answers a registration with a 401: a Bearer 401 there comes from something on the way and stays
 * unread, as anything else does.
 */
private fun unreadable401(status: Int, path: String, carriedSession: Boolean, connection: HttpURLConnection): String? {
    if (status != 401) return null
    val scheme = connection.getHeaderField("WWW-Authenticate")?.trim()?.substringBefore(' ')
    if (!scheme.equals("Bearer", ignoreCase = true)) return null
    return when {
        path == "/auth/login" -> "LOGIN_FAILED"
        carriedSession -> "AUTH_REQUIRED"
        else -> null
    }
}

private fun JSONObject.optStringOrNull(name: String): String? = if (isNull(name)) null else getString(name)

private fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

/** Reads at most [limit] bytes (InputStream.readNBytes needs API 33). */
private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (out.size() < limit) {
        val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
        if (count < 0) break
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
