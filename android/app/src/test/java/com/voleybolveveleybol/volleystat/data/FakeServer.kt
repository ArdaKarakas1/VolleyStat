package com.voleybolveveleybol.volleystat.data

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** In-process stand-in for the upload API, with switches to make it misbehave. */
class FakeServer(var maxVideoBytes: Long = 4L * 1024 * 1024 * 1024) : AutoCloseable {
    private val server = MockWebServer()
    val baseUrl get() = server.url("/v1").toString()

    /** The ids the phone created matches under, in the order they arrived. */
    val matchIds = mutableListOf<String>()
    /** The body of every request that created or repeated a match, in the order they arrived. */
    val matchBodies = mutableListOf<JSONObject>()
    val matchesCreated get() = matchIds.size
    /** Number of match requests the server stores and then answers by dropping the connection. */
    var loseMatchAnswers = 0
    var uploadsCreated = 0
    var chunksReceived = 0
    val stored = ByteArrayOutputStream()
    var declaredSha: String? = null
    var status = "NONE"

    /** Chunk number (1-based) that fails once with HTTP 500. */
    var failChunk: Int? = null
    /** Number of completes that report a checksum mismatch before behaving. */
    var checksumFailures = 0
    /** Answer every request with a web page, as another service on the same port would. */
    var answersWithAPage = false
    /** The refusal (status and error code with its details) that every request to open an upload gets, while set. */
    var refuseUpload: Triple<Int, String, JSONObject>? = null
    /**
     * Chunk numbers (1-based, counted over the whole test) that find the upload closed, as after the
     * server's sweep: the server marks the upload ABORTED, drops its bytes and answers 409 UPLOAD_CLOSED.
     */
    var closeAtChunks: Set<Int> = emptySet()
    /** Number of completes that find the upload closed by the sweep, as [closeAtChunks] does. */
    var closedCompletes = 0
    /** Chunk number (1-based) that would take the server's disk below its floor: 507 STORAGE_FULL, nothing written. */
    var storageFullAtChunk: Int? = null
    /** The server answers 403 NOT_A_MEMBER on every route of a match, as to an account that does not own it. */
    var notAMember = false

    /** The match went away on the server while this phone looked elsewhere: another phone of the account deleted it. */
    fun deleteElsewhere() = synchronized(this) { forgetMatch() }

    private fun forgetMatch() {
        matchIds.clear()
        status = "NONE"
        stored.reset()
    }

    /** Every request as "METHOD /path?query", in the order the server read them. A GET stands here twice when its connection breaks: the JVM repeats it once on its own. */
    val requests: MutableList<String> = CopyOnWriteArrayList()
    /** The connection breaks before the server acts on a request, while this says so. */
    var offline: (String) -> Boolean = { false }
    /** The server acts on a request and its answer never reaches the phone, while this says so. */
    var loseAnswer: (String) -> Boolean = { false }
    /** An answer that something other than the API gives, as a gateway or a server that broke does: a status and no envelope. */
    var plainAnswer: (String) -> Int? = { null }
    /** The whole answer of something that stands before the API, as a captive portal gives it. */
    var foreignAnswer: (String) -> MockResponse? = { null }
    /**
     * What the check of the whole file does when a complete asks for it. True: the server is still at the check, so the
     * upload stands at FINALIZING and the answer is 409 UPLOAD_FINALIZING. False: this request gets the result.
     */
    var stillChecking: () -> Boolean = { false }
    /** A request waits here before the server reads it, as on a slow line. It holds no other request up. */
    @Volatile var before: (String) -> Unit = {}

    /** What the check of the whole file says about it. */
    var videoStatus = "READY"
    /** The server has an analyzer. Without one it answers a start with 503 MODEL_NOT_CONFIGURED. */
    var analyzer = true
    /** The jobs of the video: the key each was asked for with. A key that comes again gets its first job back. */
    val jobKeys = mutableListOf<String>()
    /** The state of the latest job. */
    var jobState = "QUEUED"

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val key = "${request.method} ${request.requestUrl!!.run { encodedPath + (encodedQuery?.let { "?$it" } ?: "") }.removePrefix("/v1")}"
                before(key)
                return synchronized(this@FakeServer) {
                    requests += key
                    if (offline(key)) return@synchronized dropped()
                    plainAnswer(key)?.let { return@synchronized MockResponse().setResponseCode(it).setHeader("Content-Type", "text/plain").setBody("no envelope") }
                    foreignAnswer(key)?.let { return@synchronized it }
                    val answer = try {
                        route(request)
                    } catch (error: Exception) {
                        reply(500, error("INTERNAL", error.toString()))
                    }
                    if (loseAnswer(key)) dropped() else answer
                }
            }
        }
        server.start()
    }

    override fun close() = server.shutdown()

    private fun dropped() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)

    private fun route(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        val path = url.encodedPath.removePrefix("/v1")
        val method = request.method
        if (answersWithAPage) return MockResponse().setResponseCode(200).setHeader("Content-Type", "text/html").setBody("<html>another service</html>")
        return when {
            method == "GET" && path == "/health" ->
                reply(200, JSONObject().put("status", "ok").put("mediaProbe", "available").put("maxVideoBytes", maxVideoBytes))
            method == "POST" && path == "/auth/logout" -> MockResponse().setResponseCode(204)
            notAMember -> reply(403, error("NOT_A_MEMBER", "This account can not see this match"))
            method == "DELETE" && path.startsWith("/matches/") -> {
                forgetMatch()
                MockResponse().setResponseCode(204)
            }
            method == "GET" && path == "/matches" -> reply(200, JSONObject().put("matches", org.json.JSONArray(matchIds.map(::listed))))
            method == "GET" && path.startsWith("/matches/") && path.count { it == '/' } == 2 -> path.removePrefix("/matches/").let { id ->
                if (id in matchIds) reply(200, JSONObject().put("id", id)) else reply(404, error("MATCH_NOT_FOUND", "no such match"))
            }
            method == "GET" && path == "/videos/video-1/analyses/latest" ->
                if (jobKeys.isEmpty()) reply(404, error("ANALYSIS_NOT_FOUND", "no job")) else reply(200, job(jobKeys.size))
            method == "POST" && path == "/videos/video-1/analyses" -> {
                val key = request.getHeader("Idempotency-Key")!!
                if (!analyzer) reply(503, error("MODEL_NOT_CONFIGURED", "no analyzer")) else {
                    if (key !in jobKeys) jobKeys += key
                    reply(202, job(jobKeys.indexOf(key) + 1))
                }
            }
            method == "PUT" && path.startsWith("/matches/") && path.count { it == '/' } == 2 -> {
                val id = path.removePrefix("/matches/")
                matchBodies += JSONObject(request.body.readUtf8())
                val known = id in matchIds
                if (!known) matchIds += id
                when {
                    // The match is stored; only the answer never reaches the phone.
                    loseMatchAnswers > 0 -> { loseMatchAnswers--; MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
                    else -> reply(if (known) 200 else 201, JSONObject().put("id", id))
                }
            }
            method == "POST" && path.endsWith("/uploads") && path.removePrefix("/matches/").removeSuffix("/uploads") !in matchIds ->
                reply(404, error("MATCH_NOT_FOUND", "no such match"))
            method == "POST" && path.endsWith("/uploads") && refuseUpload != null ->
                refuseUpload!!.let { (status, code, details) -> reply(status, error(code, "refused", details)) }
            method == "POST" && path.endsWith("/uploads") -> {
                uploadsCreated++
                declaredSha = JSONObject(request.body.readUtf8()).getString("clientSha256")
                stored.reset()
                status = "UPLOADING"
                reply(201, JSONObject().put("uploadId", "upload-$uploadsCreated").put("nextOffset", 0).put("chunkSizeBytes", 4 * 1024 * 1024))
            }
            method == "GET" && path == "/uploads/upload-$uploadsCreated" && status != "NONE" ->
                reply(200, JSONObject().put("uploadId", "upload-$uploadsCreated").put("nextOffset", stored.size())
                    .put("status", status).put("videoId", if (status == "COMPLETED") "video-1" else JSONObject.NULL))
            path.startsWith("/uploads/") && status == "NONE" -> reply(404, error("UPLOAD_NOT_FOUND", "no such upload"))
            method == "PUT" && path.endsWith("/chunks") -> {
                chunksReceived++
                val offset = url.queryParameter("offset")!!.toLong()
                when {
                    failChunk == chunksReceived -> reply(500, error("BROKEN", "injected failure"))
                    chunksReceived in closeAtChunks -> sweptAway()
                    status != "UPLOADING" -> reply(409, error("UPLOAD_CLOSED", "Upload is not active"))
                    storageFullAtChunk == chunksReceived ->
                        reply(507, error("STORAGE_FULL", "below the floor", JSONObject().put("floorBytes", 10L * 1024 * 1024 * 1024)))
                    offset != stored.size().toLong() ->
                        reply(409, error("OFFSET_MISMATCH", "expected other offset", JSONObject().put("expectedOffset", stored.size())))
                    else -> {
                        stored.write(request.body.readByteArray())
                        reply(200, JSONObject().put("nextOffset", stored.size()))
                    }
                }
            }
            method == "POST" && path.endsWith("/complete") -> when {
                closedCompletes > 0 -> { closedCompletes--; sweptAway() }
                status == "COMPLETED" -> reply(200, video())
                status != "UPLOADING" && status != "FINALIZING" -> reply(409, error("UPLOAD_CLOSED", "Upload is not active"))
                stillChecking() -> { status = "FINALIZING"; reply(409, error("UPLOAD_FINALIZING", "Upload is being verified")) }
                checksumFailures > 0 || sha256(stored.toByteArray()) != declaredSha -> {
                    if (checksumFailures > 0) checksumFailures--
                    stored.reset()
                    reply(422, error("UPLOAD_CHECKSUM_MISMATCH", "send again", JSONObject().put("expectedOffset", 0)))
                }
                else -> {
                    status = "COMPLETED"
                    reply(200, video())
                }
            }
            method == "GET" && path == "/videos/video-1" -> reply(200, video())
            else -> reply(404, error("NOT_FOUND", "no route for $method $path"))
        }
    }

    /** The sweep closed the upload: its bytes are gone and the request that finds it so is refused. */
    private fun sweptAway(): MockResponse {
        status = "ABORTED"
        stored.reset()
        return reply(409, error("UPLOAD_CLOSED", "Upload is not active"))
    }

    /** The match as the list of the account shows it (server 0.14). */
    private fun listed(id: String) = JSONObject().put("id", id).put("status", "PERSONAL").put("createdAt", "2026-12-29T10:00:00Z")
        .apply { matchBodies.last().let { body -> listOf("homeTeamName", "awayTeamName", "name", "playedOn", "venue", "kind", "rules").forEach { put(it, body.opt(it) ?: JSONObject.NULL) } } }
        .put(
            "upload",
            if (status !in listOf("UPLOADING", "FINALIZING")) JSONObject.NULL
            else JSONObject().put("uploadId", "upload-$uploadsCreated").put("nextOffset", stored.size()).put("sizeBytes", stored.size()).put("status", status).put("videoId", JSONObject.NULL),
        )
        .put("video", if (status == "COMPLETED") video() else JSONObject.NULL)
        .put("analysis", if (status == "COMPLETED" && jobKeys.isNotEmpty()) job(jobKeys.size) else JSONObject.NULL)

    private fun job(number: Int) = JSONObject().put("id", "job-$number").put("videoId", "video-1").put("state", jobState).put("mock", true)
        .put("analyzer", JSONObject().put("id", "demo").put("kind", "MOCK"))
        .put("counts", JSONObject().put("rallies", 0).put("reviewOpen", 0).put("reviewTotal", 0))

    private fun video() = JSONObject().put("id", "video-1").put("videoId", "video-1").put("status", videoStatus)
        .put("quality", JSONObject().put("rejectCode", JSONObject.NULL).put("warnings", org.json.JSONArray(listOf("LOW_RESOLUTION")))
            .put("media", JSONObject().put("width", 640).put("height", 360).put("fpsAverage", 30.0)
                .put("durationMs", 2000).put("codec", "h264")))

    private fun error(code: String, message: String, details: JSONObject = JSONObject()) =
        JSONObject().put("error", JSONObject().put("code", code).put("message", message).put("details", details))

    private fun reply(status: Int, json: JSONObject) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(json.toString())
}

fun sha256(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
