package com.voleybolveveleybol.volleystat.data

import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.EarlyEnd
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.model.MatchKind
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.Player
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.UploadSession
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.placed
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What one account keeps on this phone. The phone's own settings live in device.json (DeviceStore). */
data class StoredState(
    val matches: List<MatchRecord> = emptyList(),
    val teams: List<Team> = emptyList(),
    val draft: Draft = Draft(),
    /** Whether the review also asks for the type of a point and its player. Null until this account was asked. */
    val detailQuestions: Boolean? = null,
    /**
     * The recordings that ended before the person ended them, by file name. The video in a setup or in a match carries the same mark,
     * but a recording can leave the setup and go into another one later.
     */
    val earlyEnds: Map<String, EarlyEnd> = emptyMap(),
) {
    /** The marks, with those that a version without the list kept on the videos, and on the recording the setup still waits for. */
    fun knownEarlyEnds(): Map<String, EarlyEnd> {
        val videos = (matches.mapNotNull { it.video } + listOfNotNull(draft.video)).filter { it.source == VideoSource.CAMERA }.mapNotNull { video -> video.earlyEnd?.let { video.fileName to it } }
        val pending = draft.pendingCapturePath?.let { path -> draft.pendingEarlyEnd?.let { File(path).name to it } }
        return (videos + listOfNotNull(pending)).toMap() + earlyEnds
    }
}

/**
 * One account's record of matches, teams and the unfinished draft, kept as one JSON file in that
 * account's folder (accounts/<userId>/volleystat.json). It is the reason a rotation, a camera
 * round trip or a killed process loses neither the recording nor the upload position.
 *
 * Version 3. Version 2 was the single file of app 0.7, which also held the settings; this store
 * still reads it (for the move of the first login) and ignores its settings.
 *
 * A match without a video on this phone stands under a key of its own. App 0.10 reads a video for every match and sets the whole
 * file aside when one has none, so it finds the others where it looks for them and passes over a key it does not know.
 */
class LocalStore(private val file: File) {

    fun load(): StoredState {
        if (!file.exists()) return StoredState()
        return try {
            decode(JSONObject(file.readText()))
        } catch (error: Exception) {
            // Keep the unreadable file for inspection instead of deleting it.
            file.renameTo(File(file.parentFile, "${file.name}.unreadable-${System.currentTimeMillis()}"))
            StoredState()
        }
    }

    @Synchronized
    fun save(state: StoredState) {
        // An account's folder exists from its first save on.
        file.parentFile?.mkdirs()
        val temporary = File(file.parentFile, "${file.name}.tmp")
        temporary.writeText(encode(state).toString())
        if (!temporary.renameTo(file)) {
            file.delete()
            check(temporary.renameTo(file)) { "Could not replace ${file.name}" }
        }
    }

    private fun encode(state: StoredState) = JSONObject()
        .put("version", 3)
        .put("draft", with(state.draft) {
            JSONObject()
                .put("name", name).put("playedOn", playedOn).put("venue", venue).put("kind", kind.name)
                .put("homeTeam", homeTeam).put("awayTeam", awayTeam)
                .putOpt("homeTeamId", homeTeamId).putOpt("awayTeamId", awayTeamId)
                .putOpt("video", video?.let(::encodeVideo))
                .putOpt("pendingCapturePath", pendingCapturePath).putOpt("pendingEarlyEnd", pendingEarlyEnd?.name)
                .put("rules", encodeRules(rules))
        })
        .put("teams", JSONArray(state.teams.map { team ->
            JSONObject().put("id", team.id).put("name", team.name)
                .put("players", JSONArray(team.players.map { JSONObject().put("id", it.id).put("name", it.name).putOpt("jersey", it.jersey) }))
        }))
        .put("matches", encodeMatches(state.matches.filter { it.video != null }))
        .putOpt("serverMatches", state.matches.filter { it.video == null }.takeIf { it.isNotEmpty() }?.let(::encodeMatches))
        // No key until the account answered: a file without it, as every older one is, leaves the question to be asked.
        .putOpt("detailQuestions", state.detailQuestions)
        .putOpt("earlyEnds", state.earlyEnds.takeIf { it.isNotEmpty() }?.let { ends -> JSONObject().apply { ends.forEach { (name, end) -> put(name, end.name) } } })

    private fun encodeMatches(matches: List<MatchRecord>) = JSONArray(
        matches.map { match ->
            JSONObject()
                .put("localId", match.localId).put("homeTeam", match.homeTeam).put("awayTeam", match.awayTeam)
                .put("createdAtMs", match.createdAtMs)
                .putOpt("name", match.name).putOpt("playedOn", match.playedOn).putOpt("venue", match.venue)
                .put("kind", match.kind.name)
                .putOpt("homeTeamId", match.homeTeamId).putOpt("awayTeamId", match.awayTeamId)
                .putOpt("video", match.video?.let(::encodeVideo))
                .put("session", JSONObject()
                    .putOpt("sha256", match.session.sha256)
                    .putOpt("serverMatchId", match.session.serverMatchId)
                    .putOpt("uploadId", match.session.uploadId)
                    .put("sentBytes", match.session.sentBytes)
                    .apply { if (match.session.matchConfirmed) put("matchConfirmed", true) })
                .putOpt("check", match.check?.let(::encodeCheck))
                .putOpt("checkedAtMs", match.checkedAtMs)
                .putOpt("analysis", match.analysis?.let {
                    JSONObject().put("jobId", it.jobId).put("state", it.state).put("mock", it.mock)
                        .put("reviewOpen", it.reviewOpen).put("reviewTotal", it.reviewTotal).putOpt("failureCode", it.failureCode)
                        .apply { if (it.listConfirmed) put("listConfirmed", true) }
                })
                .put("rules", encodeRules(match.rules))
                .apply { if (match.noAccess) put("noAccess", true) }
                .apply { if (match.gone) put("gone", true) }
                .putOpt("marking", match.marking?.let(::encodeMarking))
        }
    )

    /** An interval is [start, end], and [start, end, true] when it is no rally: a whole match has about two hundred of them. */
    private fun encodeMarking(marking: Marking) = JSONObject()
        .put("marks", JSONArray(marking.marks.map { mark ->
            JSONObject().put("startMs", mark.startMs).put("endMs", mark.endMs).putOpt("winner", mark.winner)
                .apply { if (mark.asked) put("asked", true) }
                .putOpt("jobId", mark.jobId).putOpt("rallyId", mark.rallyId).putOpt("decisionKey", mark.decisionKey).putOpt("refused", mark.refused)
        }))
        .putOpt("openServeMs", marking.openServeMs).put("atMs", marking.atMs)
        .put("fastPause", marking.fastPause).put("fastPlay", marking.fastPlay)
        .putOpt("jobId", marking.jobId).put("listVersion", marking.listVersion).put("durationMs", marking.durationMs)
        .apply { if (marking.finished) put("finished", true) }
        .put("listed", JSONArray(marking.listed.map { JSONArray(listOfNotNull(it.startMs, it.endMs, it.rejected.takeIf { rejected -> rejected })) }))

    private fun decodeMarking(json: JSONObject): Marking {
        val marks = json.optJSONArray("marks") ?: JSONArray()
        val listed = json.optJSONArray("listed") ?: JSONArray()
        return Marking(
            marks = List(marks.length()) { index ->
                val mark = marks.getJSONObject(index)
                RallyMark(
                    mark.getLong("startMs"), mark.getLong("endMs"), mark.string("winner"), asked = mark.optBoolean("asked", false),
                    jobId = mark.string("jobId"), rallyId = mark.string("rallyId"), decisionKey = mark.string("decisionKey"), refused = mark.string("refused"),
                )
            },
            openServeMs = json.long("openServeMs"), atMs = json.optLong("atMs", 0),
            fastPause = json.optBoolean("fastPause", true), fastPlay = json.optBoolean("fastPlay", false),
            jobId = json.string("jobId"), listVersion = json.optInt("listVersion", 0), durationMs = json.optLong("durationMs", 0),
            listed = List(listed.length()) { index -> listed.getJSONArray(index).let { Span(it.getLong(0), it.getLong(1), it.optBoolean(2, false)) } },
            finished = json.optBoolean("finished", false),
        )
    }

    private fun encodeRules(rules: MatchRules) = JSONObject()
        .put("setsToWin", rules.setsToWin).put("setTarget", rules.setTarget).put("decidingSetTarget", rules.decidingSetTarget)

    /**
     * A file written before the rule existed has none, and that match was counted with the FIVB rule.
     * A rule the server would refuse also becomes FIVB: it could never be sent, so the upload would be stuck.
     */
    private fun decodeRules(json: JSONObject?): MatchRules = json
        ?.let { MatchRules(it.optInt("setsToWin", -1), it.optInt("setTarget", -1), it.optInt("decidingSetTarget", -1)) }
        ?.takeIf { it.isOffered } ?: MatchRules.FIVB

    private fun encodeVideo(video: LocalVideo) = JSONObject()
        .put("location", video.location).put("source", video.source.name)
        .put("fileName", video.fileName).put("sizeBytes", video.sizeBytes)
        .putOpt("mimeType", video.mimeType).putOpt("durationMs", video.durationMs)
        .putOpt("width", video.width).putOpt("height", video.height)
        .putOpt("thumbnailPath", video.thumbnailPath).putOpt("earlyEnd", video.earlyEnd?.name)

    private fun encodeCheck(check: VideoCheck) = JSONObject()
        .put("videoId", check.videoId).put("status", check.status)
        .putOpt("rejectCode", check.rejectCode)
        .putOpt("width", check.width).putOpt("height", check.height)
        .putOpt("fps", check.fps).putOpt("durationMs", check.durationMs)
        .putOpt("codec", check.codec)
        .put("warnings", JSONArray(check.warnings))
        .putOpt("sizeBytes", check.sizeBytes)

    private fun decode(json: JSONObject): StoredState {
        val draft = json.optJSONObject("draft") ?: JSONObject()
        val teams = json.optJSONArray("teams") ?: JSONArray()
        return StoredState(
            draft = Draft(
                name = draft.optString("name"), playedOn = draft.optString("playedOn"), venue = draft.optString("venue"),
                kind = enumOr(draft.optString("kind"), MatchKind.TRAINING),
                homeTeam = draft.optString("homeTeam"), awayTeam = draft.optString("awayTeam"),
                homeTeamId = draft.string("homeTeamId"), awayTeamId = draft.string("awayTeamId"),
                video = draft.optJSONObject("video")?.let(::decodeVideo),
                pendingCapturePath = draft.string("pendingCapturePath"),
                pendingEarlyEnd = decodeEarlyEnd(draft.string("pendingEarlyEnd")),
                rules = decodeRules(draft.optJSONObject("rules")),
            ),
            teams = List(teams.length()) { index ->
                val team = teams.getJSONObject(index)
                val players = team.optJSONArray("players") ?: JSONArray()
                Team(
                    id = team.getString("id"), name = team.getString("name"),
                    players = List(players.length()) { i ->
                        val player = players.getJSONObject(i)
                        Player(player.getString("id"), player.optString("name"), player.int("jersey"))
                    },
                )
            },
            matches = decodeMatches(json.optJSONArray("serverMatches"), video = false).fold(decodeMatches(json.optJSONArray("matches"), video = true)) { all, copy -> all.placed(copy) },
            // Anything but a plain yes or no is no answer, and costs no match of the file.
            detailQuestions = json.opt("detailQuestions") as? Boolean,
            earlyEnds = json.optJSONObject("earlyEnds")?.let { ends -> ends.keys().asSequence().associateWith { decodeEarlyEnd(ends.optString(it))!! } }.orEmpty(),
        )
    }

    private fun decodeMatches(json: JSONArray?, video: Boolean): List<MatchRecord> = (json ?: JSONArray()).let { matches ->
        List(matches.length()) { index ->
            val match = matches.getJSONObject(index)
            val session = match.optJSONObject("session") ?: JSONObject()
            MatchRecord(
                localId = match.getString("localId"),
                homeTeam = match.getString("homeTeam"),
                awayTeam = match.getString("awayTeam"),
                createdAtMs = match.getLong("createdAtMs"),
                video = if (video) decodeVideo(match.getJSONObject("video")) else null,
                name = match.string("name"), playedOn = match.string("playedOn"), venue = match.string("venue"),
                kind = enumOr(match.optString("kind"), MatchKind.TRAINING),
                homeTeamId = match.string("homeTeamId"), awayTeamId = match.string("awayTeamId"),
                session = UploadSession(
                    sha256 = session.string("sha256"),
                    serverMatchId = session.string("serverMatchId"),
                    uploadId = session.string("uploadId"),
                    sentBytes = session.optLong("sentBytes", 0),
                    matchConfirmed = session.optBoolean("matchConfirmed", false),
                ),
                check = match.optJSONObject("check")?.let(::decodeCheck),
                checkedAtMs = match.long("checkedAtMs"),
                analysis = match.optJSONObject("analysis")?.let {
                    AnalysisSummary(
                        jobId = it.getString("jobId"), state = it.getString("state"), mock = it.optBoolean("mock", false),
                        reviewOpen = it.optInt("reviewOpen", 0), reviewTotal = it.optInt("reviewTotal", 0), failureCode = it.string("failureCode"),
                        listConfirmed = it.optBoolean("listConfirmed", false),
                    )
                },
                rules = decodeRules(match.optJSONObject("rules")),
                noAccess = match.optBoolean("noAccess", false),
                gone = match.optBoolean("gone", false),
                // Marks this version can not read cost no match of the file.
                marking = match.optJSONObject("marking")?.let { runCatching { decodeMarking(it) }.getOrNull() },
            )
        }
    }

    private fun decodeVideo(json: JSONObject) = LocalVideo(
        location = json.getString("location"),
        source = VideoSource.valueOf(json.getString("source")),
        fileName = json.getString("fileName"),
        sizeBytes = json.getLong("sizeBytes"),
        mimeType = json.string("mimeType"),
        durationMs = json.long("durationMs"),
        width = json.int("width"),
        height = json.int("height"),
        thumbnailPath = json.string("thumbnailPath"),
        earlyEnd = decodeEarlyEnd(json.string("earlyEnd")),
    )

    /** A file from before the mark says nothing about the end. A reason this version does not know is still an early end. */
    private fun decodeEarlyEnd(name: String?): EarlyEnd? = name?.let { enumOr(it, EarlyEnd.UNKNOWN) }

    private fun decodeCheck(json: JSONObject): VideoCheck {
        val warnings = json.optJSONArray("warnings") ?: JSONArray()
        return VideoCheck(
            videoId = json.getString("videoId"),
            status = json.getString("status"),
            rejectCode = json.string("rejectCode"),
            width = json.int("width"),
            height = json.int("height"),
            fps = if (json.isNull("fps")) null else json.getDouble("fps"),
            durationMs = json.long("durationMs"),
            codec = json.string("codec"),
            warnings = List(warnings.length()) { warnings.getString(it) },
            sizeBytes = json.long("sizeBytes"),
        )
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String, fallback: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(fallback)

    // A missing key stays null. It never turns into "", 0 or false.
    private fun JSONObject.string(name: String): String? = if (isNull(name)) null else getString(name)
    private fun JSONObject.long(name: String): Long? = if (isNull(name)) null else getLong(name)
    private fun JSONObject.int(name: String): Int? = if (isNull(name)) null else getInt(name)
}
