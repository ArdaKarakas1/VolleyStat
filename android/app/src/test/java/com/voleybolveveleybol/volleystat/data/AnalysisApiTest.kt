package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.BuildConfig
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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

/** What the app reads of an analysis that found nothing, and of the list a person makes after it (docs/API_V1.md, section 3). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AnalysisApiTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private val client get() = ApiClient(server.url("/v1").toString(), token = "session-1")

    private fun answer(body: JSONObject) = server.enqueue(MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body.toString()))

    /** A job as server 0.12 sends it. */
    private fun job(state: String, failure: String? = null, rallies: Int = 0, proposed: Any? = JSONObject.NULL, canAdd: Boolean? = true) = JSONObject()
        .put("id", "j1").put("videoId", "v1").put("state", state).put("stage", JSONObject.NULL).put("progress", JSONObject.NULL)
        .put("analyzer", JSONObject().put("id", "motion-baseline").put("kind", "BASELINE")).put("mock", false)
        .put("failure", if (failure == null) JSONObject.NULL else JSONObject().put("code", failure).put("message", "…"))
        .put("counts", JSONObject().put("rallies", rallies).put("reviewOpen", rallies).put("reviewTotal", rallies).apply { if (proposed != null) put("proposed", proposed) })
        .put("rallyListVersion", rallies).put("listConfirmed", false).apply { if (canAdd != null) put("canAddRallies", canAdd) }

    private fun read(body: JSONObject) = answer(body).let { client.latestAnalysis("v1")!! }

    @Test fun everyRequestNamesTheVersionOfTheApp() {
        // Without it the server takes the app for one from before 0.10.3 and shows it a list made by hand as a failed analysis.
        answer(job("FAILED", "NO_RALLIES_FOUND"))
        client.latestAnalysis("v1")!!
        assertEquals(BuildConfig.VERSION_NAME, server.takeRequest().getHeader("X-VolleyStat-App"))
        answer(JSONObject().put("status", "ok").put("version", "0.12.0"))
        runCatching { ApiClient(server.url("/v1").toString()).health() }
        assertEquals("a request without a session names it too", BuildConfig.VERSION_NAME, server.takeRequest().getHeader("X-VolleyStat-App"))
    }

    @Test fun aFailedAnalysisThatTakesRalliesSaysSo() {
        val failed = read(job("FAILED", "NO_RALLIES_FOUND"))
        assertTrue(failed.canAddRallies && failed.offersMarking)
        assertFalse("nobody has made a list yet", failed.byHand)
        assertNull("nobody knows what the analyzer would have found", failed.proposed)
        assertFalse(read(job("FAILED", "VIDEO_UNREADABLE", canAdd = false)).offersMarking)
    }

    @Test fun aListBesideAFailureIsOneAPersonMade() {
        listOf(AnalysisSummary.NEEDS_REVIEW, AnalysisSummary.COMPLETE).forEach { state ->
            val made = read(job(state, "NO_RALLIES_FOUND", rallies = 3))
            assertTrue(state, made.byHand && made.summary.byHand && made.offersMarking)
            assertEquals(3, made.rallies)
            assertNull("the three rallies are no proposal", made.proposed)
        }
        val found = read(job("NEEDS_REVIEW", null, rallies = 3, proposed = 5))
        assertFalse(found.byHand)
        assertEquals(5, found.proposed)
    }

    @Test fun anOlderServerTakesARallyOnlyOnAListThatIsThere() {
        assertFalse(read(job("FAILED", "NO_RALLIES_FOUND", canAdd = null)).canAddRallies)
        assertFalse(read(job("PROCESSING", canAdd = null)).canAddRallies)
        val list = read(job("NEEDS_REVIEW", rallies = 3, proposed = null, canAdd = null))
        assertTrue(list.canAddRallies)
        assertEquals("a server that does not tell the two numbers apart", 3, list.proposed)
    }

    @Test fun nobodyAddsRealRalliesToInventedOnes() {
        assertFalse(read(job("NEEDS_REVIEW", rallies = 3, proposed = 3).put("mock", true)).offersMarking)
        assertTrue("a demo that failed has no list, and the one a person makes is real", read(job("FAILED", "ANALYZER_ERROR").put("mock", true)).offersMarking)
    }

    /** What a person marked is given up only on the server's own word about it. On a phone the body of every 401 arrives, so its code can be any. */
    @Test fun onlyTheServersWordOnTheRequestItselfRefusesIt() {
        fun refuses(status: Int, code: String) = ApiException(status, code, code, JSONObject()).refusesTheRequest
        listOf(403 to "NOT_A_MEMBER", 404 to "JOB_NOT_FOUND", 409 to "RALLY_OVERLAP", 422 to "INVALID_INTERVAL").forEach { (status, code) -> assertTrue(code, refuses(status, code)) }
        listOf(
            401 to "AUTH_REQUIRED", 401 to "LOGIN_FAILED", 408 to "REQUEST_TIMEOUT", 429 to "RATE_LIMITED", 403 to "HTTP_403", 404 to "HTTP_404",
            500 to "INTERNAL", 503 to "SERVER_BUSY", 200 to "UNEXPECTED_ANSWER", 302 to "HTTP_302",
        ).forEach { (status, code) -> assertFalse("$status $code", refuses(status, code)) }
    }

    private fun report(proposed: Any, failure: String?): JSONObject {
        val stat = { JSONObject().put("value", JSONObject.NULL).put("status", "UNKNOWN") }
        val team = { JSONObject().apply { listOf("points", "attackPoints", "blockPoints", "aces", "opponentErrors").forEach { put(it, stat()) } } }
        return JSONObject().put("matchId", "m1").put("jobId", "j1").put("revision", 1).put("mock", false)
            .put("analyzer", JSONObject().put("id", "motion-baseline").put("version", "0.1").put("kind", "BASELINE"))
            .put("failure", if (failure == null) JSONObject.NULL else JSONObject().put("code", failure).put("message", "…"))
            .put("rallyList", JSONObject().put("confirmed", false).put("confirmedAt", JSONObject.NULL).put("corrections", 2)).put("verificationStatus", "DRAFT")
            .put("rallies", JSONObject().put("proposed", proposed).put("total", 2).put("userCreated", 2).put("verified", 0).put("rejected", 0).put("unresolved", 0).put("open", 2))
            .put("ralliesMayBeMissing", true)
            .put("score", JSONObject().put("status", "UNKNOWN").put("matches", JSONArray()).put("stoppedAtRally", 1).put("unplacedRallies", 2))
            .put("teams", JSONObject().put("home", team()).put("away", team())).put("players", JSONArray())
            .put("unattributed", JSONObject().put("home", JSONObject.NULL).put("away", JSONObject.NULL)).put("coverage", JSONArray())
    }

    @Test fun aReportOfAListMadeByHandNamesNoNumberTheAnalyzerProposed() {
        answer(report(JSONObject.NULL, "NO_RALLIES_FOUND"))
        val made = client.report("m1")!!
        assertTrue(made.byHand)
        assertNull(made.ralliesProposed)
        assertEquals(2, made.ralliesTotal)

        answer(report(2, null))
        assertFalse(client.report("m1")!!.byHand)
    }
}
