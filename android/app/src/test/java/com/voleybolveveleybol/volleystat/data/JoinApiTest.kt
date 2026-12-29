package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.model.AttemptOutcome
import com.voleybolveveleybol.volleystat.model.AttemptState
import com.voleybolveveleybol.volleystat.model.Decision
import com.voleybolveveleybol.volleystat.model.InviteInfo
import com.voleybolveveleybol.volleystat.model.InviteState
import com.voleybolveveleybol.volleystat.model.JoinAttempt
import com.voleybolveveleybol.volleystat.model.JoinTarget
import com.voleybolveveleybol.volleystat.model.LinkRef
import com.voleybolveveleybol.volleystat.model.Schedule
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.SeatCount
import com.voleybolveveleybol.volleystat.model.SeatCounts
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

/**
 * The calls of joining a team through an invite (docs/API_V1.md section 10, Katılma). The answers below are the ones
 * server 0.11 sends, with made-up ids and names.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class JoinApiTest {
    private val server = MockWebServer()
    private val ended = mutableListOf<String>()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private val client get() = ApiClient(server.url("/v1").toString(), token = "session-1", onAuthRequired = { ended += it })

    private fun json(status: Int, body: JSONObject, headers: Map<String, String> = emptyMap()) = MockResponse().setResponseCode(status)
        .setHeader("Content-Type", "application/json").setBody(body.toString()).apply { headers.forEach { (k, v) -> setHeader(k, v) } }

    private fun error(status: Int, code: String, details: JSONObject = JSONObject(), headers: Map<String, String> = emptyMap()) =
        json(status, JSONObject().put("error", JSONObject().put("code", code).put("message", code).put("details", details)), headers)

    private fun body(request: RecordedRequest) = JSONObject(request.body.readUtf8())
    private fun line(request: RecordedRequest) = "${request.method} ${request.path}"

    private fun failureOf(call: () -> Unit): Throwable = runCatching(call).exceptionOrNull() ?: throw AssertionError("the call returned")

    /** An attempt at a place in the team Kuzey Spor. Only the fields that the test names differ from a waiting one. */
    private fun attempt(state: String = "WAITING", vararg fields: Pair<String, Any?>) = JSONObject(
        """
        {"id": "a-1", "state": "$state", "reason": null, "seat": null,
         "target": {"kind": "TEAM", "poolId": "pool-1",
                    "team": {"id": "t-1", "name": "Kuzey Spor", "tag": "K7Q2", "logoVersion": 3, "schedule": {"weekday": 2, "time": "20:00"}}},
         "seats": {"starter": {"seats": 6, "taken": 6, "left": 0, "deciding": 0},
                   "substitute": {"seats": 2, "taken": 1, "left": 1, "deciding": 1}},
         "queue": ${if (state == "WAITING") """{"ahead": 1}""" else "null"}, "offer": null, "decision": null, "outcome": null,
         "link": {"live": true}, "view": "W.1.0-1.L", "waitedMs": 3, "serverTime": 1798090475800}
        """,
    ).apply { fields.forEach { (name, value) -> put(name, value ?: JSONObject.NULL) } }

    private fun holding(seat: String = "STARTER") = attempt("HOLDING", "seat" to seat, "decision" to JSONObject().put("remainingMs", 9_993), "view" to "H.1798090485793.S")

    private fun outcome(decidedHere: Boolean? = null, late: Boolean = false, inTime: Boolean = false) = JSONObject()
        .put("decidedHere", decidedHere ?: JSONObject.NULL).put("lateAccept", late).put("acceptArrivedInTime", inTime)

    private fun read(answer: JSONObject): JoinAttempt {
        server.enqueue(json(200, answer))
        return try { client.attempt("a-1", null, 0) } finally { server.takeRequest() }
    }

    // ----- what an attempt says -----

    @Test fun aClaimNamesTheLinkByItsTokenOrItsCodeAndReadsTheAttempt() {
        server.enqueue(json(201, holding()))
        val held = client.claim(LinkRef.Token("iop92ab_v50SolWhjh4gyQ"))
        val request = server.takeRequest()
        assertEquals("POST /v1/join-attempts", line(request))
        assertEquals("Bearer session-1", request.getHeader("Authorization"))
        assertEquals("""{"link":{"token":"iop92ab_v50SolWhjh4gyQ"}}""", body(request).toString())
        assertEquals(
            JoinAttempt(
                id = "a-1", state = AttemptState.HOLDING, reason = null, seat = Seat.STARTER,
                target = JoinTarget("pool-1", "t-1", "Kuzey Spor", "K7Q2", 3, Schedule(2, "20:00")),
                seats = SeatCounts(SeatCount(6, 6, 0, 0), SeatCount(2, 1, 1, 1)),
                ahead = null, offerRemainingMs = null, decisionRemainingMs = 9_993, outcome = null, linkLive = true,
                view = "H.1798090485793.S", waitedMs = 3, serverTime = 1_798_090_475_800, pollLimited = false,
            ),
            held,
        )

        // A second claim finds the open attempt: the server answers it with 200, and by code as by token.
        server.enqueue(json(200, attempt()))
        assertEquals(AttemptState.WAITING, client.claim(LinkRef.Code("26KKGTC6")).state)
        assertEquals("""{"link":{"code":"26KKGTC6"}}""", body(server.takeRequest()).toString())
    }

    @Test fun eachOpenStateIsReadWithTheNumberItCarries() {
        val waiting = read(attempt())
        assertEquals(AttemptState.WAITING, waiting.state)
        assertEquals(1, waiting.ahead)
        assertNull("nobody reserved a seat for a person who waits", waiting.seat)
        assertNull(waiting.offerRemainingMs)
        assertNull(waiting.decisionRemainingMs)
        assertNull(waiting.outcome)

        val offered = read(attempt("OFFERED", "seat" to "SUBSTITUTE", "offer" to JSONObject().put("remainingMs", 7_900), "view" to "O.1798090476627.B"))
        assertEquals(AttemptState.OFFERED, offered.state)
        assertEquals(Seat.SUBSTITUTE, offered.seat)
        assertEquals(7_900L, offered.offerRemainingMs)
        assertNull(offered.ahead)
        assertNull(offered.decisionRemainingMs)

        // A hold stays open for a moment after its time: the server sends zero, never less.
        val held = read(attempt("HOLDING", "seat" to "STARTER", "decision" to JSONObject().put("remainingMs", 0)))
        assertEquals(AttemptState.HOLDING, held.state)
        assertEquals(0L, held.decisionRemainingMs)
        assertNull(held.offerRemainingMs)
        assertTrue(listOf(waiting, offered, held).all { it.state.open })

        // A team without a logo and without a usual match day, and an attempt whose invite the captain renewed.
        val bare = attempt("WAITING", "link" to JSONObject().put("live", false))
        bare.getJSONObject("target").getJSONObject("team").put("logoVersion", JSONObject.NULL).put("schedule", JSONObject.NULL)
        val read = read(bare)
        assertEquals(JoinTarget("pool-1", "t-1", "Kuzey Spor", "K7Q2", null, null), read.target)
        assertFalse(read.linkLive)
    }

    @Test fun eachClosedStateIsReadWithItsReasonAndItsOutcome() {
        fun closed(state: String, reason: String?, seat: String?, outcome: JSONObject): JoinAttempt =
            read(attempt(state, "reason" to reason, "seat" to seat, "outcome" to outcome, "view" to "C.$state.${reason ?: "-"}"))

        val joined = closed("JOINED", null, "STARTER", outcome(decidedHere = true))
        assertEquals(AttemptState.JOINED, joined.state)
        assertEquals(Seat.STARTER, joined.seat)
        assertEquals(AttemptOutcome(decidedHere = true, lateAccept = false, acceptArrivedInTime = false, offerWindowS = null), joined.outcome)
        assertNull(joined.ahead)

        val elsewhere = closed("REJECTED", null, "STARTER", outcome(decidedHere = false))
        assertEquals(AttemptState.REJECTED, elsewhere.state)
        assertEquals("another phone of this person decided", false, elsewhere.outcome!!.decidedHere)

        val late = closed("EXPIRED", "NO_DECISION", "SUBSTITUTE", outcome(late = true))
        assertEquals(AttemptState.EXPIRED, late.state)
        assertEquals("NO_DECISION", late.reason)
        assertNull("nobody decided", late.outcome!!.decidedHere)
        assertTrue(late.outcome!!.lateAccept)
        assertTrue(closed("EXPIRED", "TIME_UP", "SUBSTITUTE", outcome(inTime = true)).outcome!!.acceptArrivedInTime)

        val skipped = closed("SKIPPED", null, "STARTER", outcome().put("offerWindowS", 8))
        assertEquals(AttemptState.SKIPPED, skipped.state)
        assertEquals(8, skipped.outcome!!.offerWindowS)

        assertEquals(AttemptState.DROPPED, closed("DROPPED", null, null, outcome()).state)
        assertEquals(AttemptState.LEFT, closed("LEFT", null, null, outcome(decidedHere = true)).state)
        val full = closed("CLOSED", "FULL", null, outcome())
        assertEquals(AttemptState.CLOSED, full.state)
        assertEquals("FULL", full.reason)
        assertNull(full.seat)
        assertEquals("the states an attempt never leaves", setOf("WAITING", "OFFERED", "HOLDING"), AttemptState.entries.filter { it.open }.map { it.name }.toSet())
    }

    /** An answer that this app can not read is a failed call, never a crash and never an attempt with a made-up part. */
    @Test fun anAttemptWithoutWhatItsStatePromisesIsUnreadable() {
        fun without(answer: JSONObject, name: String) = answer.apply { remove(name) }
        /** A waiting attempt whose target, or the team in it, names nothing under [name]. */
        fun nameless(name: String, part: (JSONObject) -> JSONObject = { it.getJSONObject("team") }) =
            attempt().also { part(it.getJSONObject("target")).put(name, JSONObject.NULL) }
        val offer = "offer" to JSONObject().put("remainingMs", 7_900)
        val time = "decision" to JSONObject().put("remainingMs", 9_993)
        val accepted = listOf(
            "a state this app does not know" to attempt("PAUSED"),
            "a seat type this app does not know" to holding("LIBERO"),
            "a place in something other than a team" to attempt("WAITING", "target" to JSONObject().put("kind", "OPEN_MATCH").put("poolId", "pool-1").put("openMatch", JSONObject().put("id", "m-1"))),
            "nobody in front of a person who waits" to attempt("WAITING", "queue" to null),
            "an offer without its time" to attempt("OFFERED", "seat" to "STARTER"),
            "a hold without its time" to attempt("HOLDING", "seat" to "STARTER"),
            "an offer without its seat" to attempt("OFFERED", offer),
            "a hold without its seat" to attempt("HOLDING", time),
            "a hold that names no seat at all" to without(attempt("HOLDING", time), "seat"),
            "a person who joined without a seat" to attempt("JOINED", "outcome" to outcome(decidedHere = true)),
            "a person who gave no seat back" to attempt("REJECTED", "outcome" to outcome(decidedHere = true)),
            "a time that ended for no seat" to attempt("EXPIRED", "reason" to "NO_DECISION", "outcome" to outcome()),
            "an offer of no seat that nobody took" to attempt("SKIPPED", "outcome" to outcome().put("offerWindowS", 8)),
            "an end without its outcome" to attempt("LEFT"),
            "an end that does not say who decided" to attempt("JOINED", "seat" to "STARTER", "outcome" to without(outcome(), "decidedHere")),
            "an attempt without an id" to attempt("WAITING", "id" to null),
            "a view that is null" to attempt("WAITING", "view" to null),
            "a team without a pool" to nameless("poolId") { it },
            "a team without an id" to nameless("id"),
            "a team without a name" to nameless("name"),
            "a team without a tag" to nameless("tag"),
            "a match day without its time" to nameless("time") { it.getJSONObject("team").getJSONObject("schedule") },
            "no view to poll with" to without(attempt(), "view"),
            "no state" to without(attempt(), "state"),
            "no seats" to without(attempt(), "seats"),
            "no link" to without(attempt(), "link"),
        ).mapNotNull { (what, answer) ->
            val failure = runCatching { read(answer) }.exceptionOrNull()
            "$what: ${failure ?: "read"}".takeIf { (failure as? ApiException)?.code != "UNEXPECTED_ANSWER" }
        }
        assertEquals(emptyList<String>(), accepted)
    }

    // ----- the calls -----

    @Test fun aPollSendsTheLastViewAndItsWait() {
        server.enqueue(json(200, attempt()))
        client.attempt("a-1", "W.1.0-1.L", 15)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/join-attempts/a-1", request.requestUrl!!.encodedPath)
        assertEquals("W.1.0-1.L", request.requestUrl!!.queryParameter("view"))
        assertEquals("15", request.requestUrl!!.queryParameter("wait"))
        assertEquals("Bearer session-1", request.getHeader("Authorization"))

        // The view is the server's own text, so the app sends it back whole whatever stands in it.
        server.enqueue(json(200, attempt()))
        client.attempt("a-1", "x y&wait=0#ş+%", 2)
        val opaque = server.takeRequest().requestUrl!!
        assertEquals("x y&wait=0#ş+%", opaque.queryParameter("view"))
        assertEquals(listOf("2"), opaque.queryParameterValues("wait"))

        // Without a view the server answers at once.
        server.enqueue(json(200, attempt()))
        client.attempt("a-1", null, 0)
        assertEquals("/v1/join-attempts/a-1?wait=0", server.takeRequest().path)
    }

    /** One lost answer must not cost a waiting person the thirty seconds after which the server gives the place away. */
    @Test fun aPollWaitsThreeSecondsLongerThanTheServer() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = System.nanoTime()
        val lost = failureOf { client.attempt("a-1", "W.1.0-1.L", 0) }
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertTrue("$lost", lost is SocketTimeoutException)
        assertTrue("gave up after $waited ms", waited in 2_900..20_000)

        // An answer that the server held back for as long as it may arrives.
        server.enqueue(json(200, attempt()).setHeadersDelay(3_500, TimeUnit.MILLISECONDS))
        assertEquals(AttemptState.WAITING, client.attempt("a-1", "W.1.0-1.L", 3).state)
    }

    @Test fun aPollThatTheServerCouldNotKeepSaysSo() {
        server.enqueue(json(200, attempt().put("pollLimited", true), mapOf("Retry-After" to "1")))
        assertTrue(client.attempt("a-1", "W.1.0-1.L", 15).pollLimited)
        assertFalse(read(attempt()).pollLimited)
    }

    @Test fun theAcknowledgementTheDecisionAndTheLeaveSendWhatTheServerReads() {
        server.enqueue(json(200, holding()))
        assertEquals(AttemptState.HOLDING, client.acknowledge("a-1").state)
        server.takeRequest().let { request ->
            assertEquals("POST /v1/join-attempts/a-1/ack", line(request))
            assertEquals("{}", body(request).toString())
        }

        mapOf(Decision.ACCEPT to "JOINED", Decision.REJECT to "REJECTED").forEach { (decision, state) ->
            server.enqueue(json(200, attempt(state, "seat" to "STARTER", "outcome" to outcome(decidedHere = true))))
            assertEquals(state, client.decide("a-1", decision).state.name)
            server.takeRequest().let { request ->
                assertEquals("POST /v1/join-attempts/a-1/decision", line(request))
                assertEquals("""{"decision":"$decision"}""", body(request).toString())
            }
        }
        // The end of the phone's countdown ends nothing by itself, so the attempt can still be open.
        server.enqueue(json(200, holding()))
        assertEquals(AttemptState.HOLDING, client.decide("a-1", Decision.TIMEOUT).state)
        assertEquals("""{"decision":"TIMEOUT"}""", body(server.takeRequest()).toString())

        server.enqueue(MockResponse().setResponseCode(204))
        client.leaveAttempt("a-1")
        assertEquals("DELETE /v1/join-attempts/a-1", line(server.takeRequest()))
        // Only the route's own 204 says that the person left.
        server.enqueue(json(200, JSONObject()))
        assertEquals("UNEXPECTED_ANSWER", (failureOf { client.leaveAttempt("a-1") } as ApiException).code)
    }

    /** The seat of a person who decides lives for seconds, so no lost answer may cost the minute that an upload waits. */
    @Test fun everyCallThatWritesGivesALostAnswerUpAfterTheShortWait() {
        val hurried = ApiClient(server.url("/v1").toString(), correctionTimeoutMs = 300, token = "session-1")
        mapOf<String, () -> Unit>(
            "POST /v1/join-attempts" to { hurried.claim(LinkRef.Code("26KKGTC6")) },
            "POST /v1/join-attempts/a-1/ack" to { hurried.acknowledge("a-1") },
            "POST /v1/join-attempts/a-1/decision" to { hurried.decide("a-1", Decision.ACCEPT) },
            "DELETE /v1/join-attempts/a-1" to { hurried.leaveAttempt("a-1") },
        ).forEach { (call, send) ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val started = System.nanoTime()
            val lost = failureOf(send)
            val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
            assertTrue("$call: $lost", lost is SocketTimeoutException)
            assertTrue("$call gave up after $waited ms", waited in 200..10_000)
            assertEquals(call, line(server.takeRequest()))
        }
    }

    @Test fun aRefusalKeepsItsCodeAndItsDetails() {
        server.enqueue(error(409, "ATTEMPT_CLOSED", JSONObject().put("state", "EXPIRED").put("reason", "NO_DECISION").put("lateAccept", true).put("acceptArrivedInTime", false)))
        val closed = failureOf { client.decide("a-1", Decision.ACCEPT) } as ApiException
        assertEquals(409, closed.status)
        assertEquals("ATTEMPT_CLOSED", closed.code)
        assertEquals("NO_DECISION", closed.details.getString("reason"))
        assertTrue(closed.details.getBoolean("lateAccept"))

        server.enqueue(error(410, "LINK_CLOSED", JSONObject().put("reason", "RENEWED").put("kind", "TEAM_INVITE").put("teamName", "Kuzey Spor")))
        val renewed = failureOf { client.claim(LinkRef.Code("26KKGTC6")) } as ApiException
        assertEquals("LINK_CLOSED", renewed.code)
        assertEquals("RENEWED", renewed.details.getString("reason"))

        server.enqueue(error(429, "TOO_MANY_ATTEMPTS", JSONObject().put("scope", "RATE").put("retryAfterSeconds", 1), mapOf("Retry-After" to "1")))
        assertEquals(1, (failureOf { client.acknowledge("a-1") } as ApiException).retryAfterSeconds)

        // A connection that the server closed during the wait is no answer. The person may still have the place.
        repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)) }
        val lost = failureOf { client.attempt("a-1", "W.1.0-1.L", 15) }
        assertTrue("$lost", lost is java.io.IOException && lost !is ApiException)
        assertTrue(ended.isEmpty())
    }

    @Test fun aPollOfAnEndedSessionEndsItOnThePhone() {
        server.enqueue(error(401, "AUTH_REQUIRED", headers = mapOf("WWW-Authenticate" to "Bearer")))
        assertEquals("AUTH_REQUIRED", (failureOf { client.attempt("a-1", "W.1.0-1.L", 15) } as ApiException).code)
        assertEquals(listOf("session-1"), ended)
    }

    // ----- the invite -----

    @Test fun aRegistrationCanNameAnInvite() {
        val opened = JSONObject().put("user", JSONObject().put("id", "u-1").put("username", "ece").put("displayName", "Ece"))
            .put("session", JSONObject().put("token", "session-2").put("expiresAt", "2026-12-31T05:34:35Z")).put("deviceToken", JSONObject.NULL)
        val newcomer = ApiClient(server.url("/v1").toString())
        server.enqueue(json(201, opened))
        assertEquals("session-2", newcomer.register("ece", "Ece", "uzun bir şifre 42", null, LinkRef.Token("iop92ab_v50SolWhjh4gyQ")).token)
        val sent = body(server.takeRequest())
        assertEquals(setOf("username", "displayName", "password", "link"), sent.keys().asSequence().toSet())
        assertEquals("""{"token":"iop92ab_v50SolWhjh4gyQ"}""", sent.getJSONObject("link").toString())

        server.enqueue(json(201, opened))
        newcomer.register("ece", "Ece", "uzun bir şifre 42", null, LinkRef.Code("26KKGTC6"))
        assertEquals("""{"code":"26KKGTC6"}""", body(server.takeRequest()).getJSONObject("link").toString())

        server.enqueue(json(201, opened))
        newcomer.register("ece", "Ece", "uzun bir şifre 42", null)
        assertFalse("a registration without an invite names none", body(server.takeRequest()).has("link"))
    }

    private fun team(invite: Any?) = JSONObject()
        .put("id", "t-1").put("poolId", "pool-1").put("name", "Kuzey Spor").put("tag", "K7Q2").put("schedule", JSONObject.NULL).put("logo", JSONObject.NULL)
        .put("myRole", "CAPTAIN").put("mySeat", "STARTER").put("myJersey", JSONObject.NULL).put("newJoins", 0)
        .put("members", JSONArray(listOf(JSONObject().put("userId", "u-1").put("displayName", "Deniz").put("jersey", JSONObject.NULL).put("role", "CAPTAIN").put("seat", "STARTER").put("joinedAt", "2026-12-24T05:34:35Z"))))
        .put("seats", JSONObject("""{"starter": {"seats": 6, "taken": 1, "left": 5, "deciding": 2}, "substitute": {"seats": 2, "taken": 0, "left": 2, "deciding": 0}, "waiting": 3}"""))
        .put("invite", invite ?: JSONObject.NULL)

    private val newInvite = JSONObject(
        """
        {"kind": "TEAM_INVITE", "state": "LIVE", "closedReason": null, "expiresAt": "2026-12-31T05:34:35Z",
         "seats": {"starter": {"seats": 6, "taken": 1, "left": 5, "deciding": 0}, "substitute": {"seats": 2, "taken": 0, "left": 2, "deciding": 0}},
         "signupLimitReached": null, "token": "iop92ab_v50SolWhjh4gyQ", "code": "26KKGTC6", "url": null}
        """,
    )

    @Test fun aTeamIsReadWithItsInvite() {
        // Only the answer that makes the invite has its token and its code.
        server.enqueue(json(201, team(newInvite)))
        val made = client.putTeam("t-1", "Kuzey Spor", 2, Seat.STARTER, null, null).first
        assertEquals(InviteInfo(InviteState.LIVE, null, "2026-12-31T05:34:35Z", "iop92ab_v50SolWhjh4gyQ", "26KKGTC6"), made.invite)
        assertEquals("the people who decide and wait are counted now", listOf(2, 3), listOf(made.seats.starter.deciding, made.waiting))

        fun readInvite(answer: JSONObject): InviteInfo? {
            server.enqueue(json(200, answer))
            return client.team("t-1").invite
        }
        assertEquals(
            InviteInfo(InviteState.LIVE, null, "2026-12-31T05:34:35Z", null, null),
            readInvite(team(JSONObject("""{"state": "LIVE", "closedReason": null, "expiresAt": "2026-12-31T05:34:35Z"}"""))),
        )
        assertEquals(
            InviteInfo(InviteState.CLOSED, "FULL", "2026-12-31T05:34:35Z", null, null),
            readInvite(team(JSONObject("""{"state": "CLOSED", "closedReason": "FULL", "expiresAt": "2026-12-31T05:34:35Z"}"""))),
        )
        assertNull("a member, and the captain of a team that never had an invite", readInvite(team(null)))
        assertNull("an answer that names no invite at all", readInvite(team(null).apply { remove("invite") }))
        val unknown = failureOf { readInvite(team(JSONObject("""{"state": "PAUSED", "closedReason": null, "expiresAt": "2026-12-31T05:34:35Z"}"""))) }
        assertEquals("UNEXPECTED_ANSWER", (unknown as ApiException).code)
    }

    /** Whoever has the token or the code can join, so no printed object and no log line may hold one. */
    @Test fun nothingPrintsTheTokenOrTheCodeOfAnInvite() {
        server.enqueue(json(201, team(newInvite)))
        val made = client.putTeam("t-1", "Kuzey Spor", 2, Seat.STARTER, null, null)
        val printed = listOf(LinkRef.Token("iop92ab_v50SolWhjh4gyQ"), LinkRef.Code("26KKGTC6"), made.first.invite, made)
        printed.map { it.toString() }.forEach { text ->
            assertFalse(text, text.contains("iop92ab") || text.contains("26KKGTC6"))
        }
        assertTrue("the rest still helps to find a fault", made.toString().contains("2026-12-31T05:34:35Z"))
    }
}
