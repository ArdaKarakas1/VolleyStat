package com.voleybolveveleybol.volleystat

import com.voleybolveveleybol.volleystat.model.SetScore
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A stand-in for the server's side of one match on which a person makes the rally list (docs/API_V1.md, sections 3, 4, 5 and 9).
 * It keeps the rules that the marks meet: the list version, no overlap, one decision for one idempotency key, and the first rally
 * of a failed analysis, which turns the job around. The real rules run in RallyMarkRealServerTest.
 */
class MarkServer(private val videoMs: Long = 600_000) : AutoCloseable {
    class Listed(val id: String, var start: Long, var end: Long, val byUser: Boolean = true, var winner: String? = null, var cardVersion: Int = 1)

    private val server = MockWebServer()
    val url get() = server.url("/v1").toString()

    /** "METHOD /path" of every request, in the order the server read them. */
    val requests = CopyOnWriteArrayList<String>()
    /** The expectedListVersion of every rally the app added. */
    val versions = CopyOnWriteArrayList<Int>()
    /** The idempotencyKey of every decision the app sent, also of one that got no answer. */
    val keys = CopyOnWriteArrayList<String>()
    /** Requests that did not name the version of the app. */
    val unnamed = CopyOnWriteArrayList<String>()

    @Volatile var jobId = "j1"
    @Volatile var state = "FAILED"
    @Volatile var failure: String? = "NO_RALLIES_FOUND"
    @Volatile var version = 0
    @Volatile var confirmed = false
    /** The file of the video is there. Without it the server starts no list on a failed analysis, and the job stays as it is. */
    @Volatile var fileThere = true
    val listed = CopyOnWriteArrayList<Listed>()
    private var nextId = 1
    private val decisions = mutableMapOf<String, JSONObject>()

    /** The connection breaks before the server reads the request, while this says so. */
    @Volatile var offline: (String) -> Boolean = { false }
    /** The server acts and its answer never reaches the phone, while this says so. */
    @Volatile var loseAnswer: (String) -> Boolean = { false }
    /** A refusal the server gives for this request: status, code and details. */
    @Volatile var refuse: (String) -> Triple<Int, String, JSONObject>? = { null }
    /** The status of a page that something between the phone and the server answers with, in place of the API's envelope. */
    @Volatile var page: (String) -> Int? = { null }
    /** A request waits here, as on a slow line. */
    @Volatile var before: (String) -> Unit = {}

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.requestUrl!!.encodedPath.removePrefix("/v1")}"
                before(key)
                return synchronized(this@MarkServer) {
                    requests += key
                    if (request.getHeader("X-VolleyStat-App") == null) unnamed += key
                    if (key.endsWith("/decisions")) keys += JSONObject(request.body.clone().readUtf8()).getString("idempotencyKey")
                    if (offline(key)) return@synchronized dropped()
                    page(key)?.let { return@synchronized MockResponse().setResponseCode(it).setHeader("Content-Type", "text/html").setBody("<html></html>") }
                    val answer = refuse(key)?.let { (status, code, details) -> error(status, code, details) } ?: route(key, request)
                    if (loseAnswer(key)) dropped() else answer
                }
            }
        }
        server.start()
    }

    override fun close() = server.shutdown()

    private fun dropped() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
    private fun ok(json: JSONObject, status: Int = 200) = MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(json.toString())
    private fun error(status: Int, code: String, details: JSONObject = JSONObject()) =
        ok(JSONObject().put("error", JSONObject().put("code", code).put("message", code).put("details", details)), status)

    private val open get() = listed.count { it.winner == null }

    fun job() = JSONObject().put("id", jobId).put("videoId", "video-1").put("state", state).put("stage", JSONObject.NULL).put("progress", JSONObject.NULL)
        .put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
        .put("failure", failure?.let { JSONObject().put("code", it).put("message", it) } ?: JSONObject.NULL)
        .put("counts", JSONObject().put("rallies", listed.size).put("proposed", if (failure == null) listed.count { !it.byUser } else JSONObject.NULL).put("reviewOpen", open).put("reviewTotal", listed.size))
        .put("rallyListVersion", version).put("listConfirmed", confirmed).put("canAddRallies", state in setOf("NEEDS_REVIEW", "COMPLETE") || (state == "FAILED" && fileThere))

    /** The running score, up to the first rally without a winner. The stand-in ends no set. */
    private fun scores(): Map<String, Pair<Int, Int>> {
        var home = 0
        var away = 0
        return listed.takeWhile { it.winner != null }.associate { rally ->
            if (rally.winner == "HOME") home++ else away++
            rally.id to (home to away)
        }
    }

    private fun rally(rally: Listed) = JSONObject().put("id", rally.id).put("sequence", listed.indexOf(rally) + 1).put("startMs", rally.start).put("endMs", rally.end)
        .put("origin", if (rally.byUser) "USER" else "ANALYZER").put("status", if (rally.winner == null) "PROPOSED" else "VERIFIED").put("proposedWinner", "UNKNOWN")
        .put("winner", rally.winner ?: JSONObject.NULL)
        .put("scoreAfter", scores()[rally.id]?.let { (home, away) -> JSONObject().put("match", 1).put("set", 1).put("home", home).put("away", away) } ?: JSONObject.NULL)

    private fun rules() = JSONObject().put("setsToWin", 3).put("setTarget", 25).put("decidingSetTarget", 15).put("winBy", 2).put("decidingSetNumber", 5)
    private fun parts() = JSONArray(listOfNotNull(scores().values.lastOrNull()?.let { (home, away) -> partJson(listOf(SetScore(1, home, away, false))) }))

    private fun list() = JSONObject().put("rallies", JSONArray(listed.map(::rally))).put("rallyListVersion", version).put("listConfirmed", confirmed)
        .put("videoDurationMs", videoMs).put("matches", parts()).put("rules", rules())

    private fun card(rally: Listed) = JSONObject().put("id", "card-${rally.id}").put("rallyId", rally.id).put("rallySequence", listed.indexOf(rally) + 1)
        .put("questionType", "RALLY_WINNER").put("scope", "SCORE").put("clipStartMs", maxOf(0, rally.end - 6_000)).put("clipEndMs", rally.end + 2_000)
        .put("options", JSONArray(listOf("HOME", "AWAY", "NOT_A_RALLY", "UNSURE"))).put("status", if (rally.winner == null) "OPEN" else "ANSWERED")
        .put("answer", rally.winner ?: JSONObject.NULL).put("version", rally.cardVersion)

    private fun report(): JSONObject {
        val home = listed.count { it.winner == "HOME" }
        val away = listed.count { it.winner == "AWAY" }
        val nothing = JSONObject().put("value", JSONObject.NULL).put("status", "UNKNOWN")
        fun team(points: Int) = JSONObject().put("points", JSONObject().put("value", points).put("status", if (confirmed) "MEASURED" else "PARTIAL"))
            .put("attackPoints", nothing).put("blockPoints", nothing).put("aces", nothing).put("opponentErrors", nothing)
        return JSONObject().put("jobId", jobId).put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
            .put("failure", failure?.let { JSONObject().put("code", it).put("message", it) } ?: JSONObject.NULL)
            .put("verificationStatus", if (open == 0) "VERIFIED" else "PARTIALLY_VERIFIED").put("ralliesMayBeMissing", !confirmed).put("rules", rules())
            .put("rallyList", JSONObject().put("confirmed", confirmed).put("confirmedAt", JSONObject.NULL).put("corrections", listed.size))
            .put("rallies", JSONObject().put("proposed", if (failure == null) listed.count { !it.byUser } else JSONObject.NULL).put("total", listed.size).put("userCreated", listed.count { it.byUser })
                .put("verified", home + away).put("rejected", 0).put("unresolved", 0).put("open", open))
            .put("score", JSONObject().put("status", if (confirmed) "MEASURED" else "PARTIAL").put("stoppedAtRally", JSONObject.NULL).put("unplacedRallies", 0).put("matches", parts()))
            .put("teams", JSONObject().put("home", team(home)).put("away", team(away))).put("players", JSONArray())
            .put("unattributed", JSONObject().put("home", home).put("away", away))
            .put("coverage", JSONArray(listOf(JSONObject().put("metricId", "RALLY_WINNER").put("eligibleN", listed.size).put("observedN", home + away).put("verifiedN", home + away).put("status", "PARTIAL"))))
    }

    /** What the server answers once the video of the match, and every job of it, is gone. */
    fun gone(key: String) = if (key.startsWith("GET /videos/")) Triple(404, "VIDEO_NOT_FOUND", JSONObject()) else Triple(404, "ANALYSIS_NOT_FOUND", JSONObject())

    /** What every change of the list does: a new version, no confirmation any more, and the state that follows from the open cards. */
    private fun moved() {
        version++
        confirmed = false
        state = if (open > 0) "NEEDS_REVIEW" else "COMPLETE"
    }

    /** A rally that somebody else puts on the list, or the analysis. */
    @Synchronized fun put(start: Long, end: Long, byUser: Boolean = false, winner: String? = null) {
        listed += Listed("r${nextId++}", start, end, byUser, winner)
        listed.sortBy { it.start }
        moved()
    }

    private fun changed(affected: List<Listed>) = JSONObject().put("correctionId", "k").put("affected", JSONArray(affected.map(::rally))).put("removed", JSONArray()).put("job", job()).put("reportRevision", version)

    private fun route(key: String, request: RecordedRequest): MockResponse {
        val body = if (request.method == "POST") request.body.readUtf8().ifEmpty { "{}" }.let(::JSONObject) else JSONObject()
        val stale = { if (body.getInt("expectedListVersion") != version) error(409, "RALLY_LIST_STALE", JSONObject().put("currentListVersion", version)) else null }
        val overlap = { start: Long, end: Long, but: Listed? ->
            listed.firstOrNull { it !== but && it.start < end && start < it.end }?.let { error(409, "RALLY_OVERLAP", JSONObject().put("rallyId", it.id)) }
        }
        return when {
            key == "GET /videos/video-1/analyses/latest" -> ok(job())
            key == "GET /analyses/$jobId/rallies" -> ok(list())
            key == "GET /analyses/$jobId/review-cards" ->
                ok(JSONObject().put("cards", JSONArray(listed.map(::card))).put("position", JSONObject().put("answered", listed.size - open).put("total", listed.size)))
            key == "GET /matches/server-1/report" -> if (state == "FAILED") error(404, "REPORT_NOT_AVAILABLE") else ok(report())
            key.matches(Regex("POST /analyses/[^/]+/rallies")) -> {
                versions += body.getInt("expectedListVersion")
                if (!key.contains("/$jobId/")) return error(409, "JOB_NOT_CURRENT", JSONObject().put("jobId", jobId).put("state", state))
                if (state !in setOf("NEEDS_REVIEW", "COMPLETE", "FAILED")) return error(409, "JOB_NOT_REVIEWABLE", JSONObject().put("state", state))
                stale()?.let { return it }
                val start = body.getLong("startMs")
                val end = body.getLong("endMs")
                if (start < 0 || start >= end || end > videoMs) return error(422, "INVALID_INTERVAL")
                overlap(start, end, null)?.let { return it }
                put(start, end, byUser = true)
                ok(changed(listed.filter { it.start == start }), 201)
            }
            key.matches(Regex("POST /rallies/[^/]+/move")) -> {
                stale()?.let { return it }
                val rally = listed.first { it.id == key.split('/')[2] }
                overlap(body.getLong("startMs"), body.getLong("endMs"), rally)?.let { return it }
                if (rally.end != body.getLong("endMs")) {
                    rally.winner = null
                    rally.cardVersion++
                }
                rally.start = body.getLong("startMs")
                rally.end = body.getLong("endMs")
                moved()
                ok(changed(listOf(rally)))
            }
            key.matches(Regex("POST /review-cards/[^/]+/decisions")) -> {
                decisions[body.getString("idempotencyKey")]?.let { return ok(it) }
                val rally = listed.firstOrNull { "card-${it.id}" == key.split('/')[2] } ?: return error(404, "CARD_NOT_FOUND")
                if (body.getInt("expectedVersion") != rally.cardVersion) return error(409, "REVIEW_STALE_VERSION")
                rally.winner = body.getString("selection").takeIf { it == "HOME" || it == "AWAY" }
                rally.cardVersion++
                moved()
                ok(JSONObject().put("job", job()).put("reportRevision", version).also { decisions[body.getString("idempotencyKey")] = it })
            }
            key == "POST /analyses/$jobId/rally-list/confirm" -> {
                stale()?.let { return it }
                confirmed = true
                ok(JSONObject().put("job", job()).put("reportRevision", version))
            }
            else -> error(404, "NOT_FOUND")
        }
    }
}
