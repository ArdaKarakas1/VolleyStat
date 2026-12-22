package com.voleybolveveleybol.volleystat.ui

import android.app.Application
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onLast
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.AccountStandIn
import com.voleybolveveleybol.volleystat.AppViewModel
import com.voleybolveveleybol.volleystat.MainActivity
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.TestAccounts
import com.voleybolveveleybol.volleystat.model.Seat
import com.voleybolveveleybol.volleystat.model.Settings
import com.voleybolveveleybol.volleystat.ui.screens.seatToggleTag
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.CountDownLatch

private const val PASSWORD = "uzun bir şifre 42"

/**
 * The team screen's route through the real activity, navigation and view model, against the account stand-in (slice B4,
 * plan P6): its own read of the team, which a read of the list, an earlier team screen and a resume leave alone, and the
 * Son katılanlar line, which counts what the app marks seen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xxhdpi")
class TeamFlowTest {
    // See JourneyTest: the static factory would hand the view model another test's Application.
    @get:Rule(order = 0) val freshViewModelFactory = object : ExternalResource() {
        override fun before() {
            val factory = ViewModelProvider.AndroidViewModelFactory::class.java
            factory.declaredFields.single { it.type == factory }.apply { isAccessible = true }.set(null, null)
        }
    }
    @get:Rule(order = 1) val compose = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val standIn = AccountStandIn()
    private var scenario: ActivityScenario<MainActivity>? = null

    @After fun stop() {
        scenario?.close()
        standIn.close()
    }

    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private fun shown(value: String) = compose.onAllNodesWithText(value, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(value: String) = compose.waitUntil(10_000) { shown(value) }
    private fun tapText(value: String) = compose.onAllNodesWithText(value).onFirst().performClick()
    private fun count(route: String) = standIn.requests.count { it.first == route }

    /** Waits for a condition on the view model's state, which only moves while the main thread runs what was posted to it. */
    private fun until(condition: () -> Boolean) = compose.waitUntil(10_000) { compose.waitForIdle(); condition() }

    private fun member(id: String, name: String, role: String, joined: String) = JSONObject().put("userId", id).put("displayName", name)
        .put("jersey", JSONObject.NULL).put("role", role).put("seat", "STARTER").put("joinedAt", joined)

    private val captain = member("u-1", "Ali Yılmaz", "CAPTAIN", "2026-11-20T10:00:00Z")

    private fun team(id: String, name: String, newJoins: Int, vararg members: JSONObject): JSONObject {
        fun seats(seats: Int, taken: Int) = JSONObject().put("seats", seats).put("taken", taken).put("left", seats - taken).put("deciding", 0)
        return JSONObject().put("id", id).put("poolId", "pool-$id").put("name", name).put("tag", "K7Q2").put("schedule", JSONObject.NULL)
            .put("logo", JSONObject.NULL).put("myRole", "CAPTAIN").put("mySeat", "STARTER").put("myJersey", JSONObject.NULL).put("newJoins", newJoins)
            .put("members", JSONArray(members.toList()))
            .put("seats", JSONObject().put("starter", seats(6, members.size)).put("substitute", seats(2, 0)).put("waiting", 0)).put("invite", JSONObject.NULL)
    }

    private fun ok(json: JSONObject) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(json.toString())

    /** Logs in as the captain on a phone that has seen the welcome and the old-data question, and opens the Teams tab. */
    private fun teamsTab(vararg names: String): AppViewModel {
        TestAccounts.device(context, Settings(welcomeSeen = true, accountSeen = true, legacyHandled = true))
        standIn.add("ali", "Ali Yılmaz", PASSWORD)
        val launched = ActivityScenario.launch(MainActivity::class.java)
        scenario = launched
        lateinit var viewModel: AppViewModel
        launched.onActivity { viewModel = ViewModelProvider(it)[AppViewModel::class.java] }
        viewModel.baseUrlOverride = standIn.baseUrl
        compose.waitForIdle()
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_username))).performTextReplacement("ali")
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_password))).performTextReplacement(PASSWORD)
        compose.onNode(hasClickAction() and hasText(text(R.string.action_login))).performClick()
        waitFor(text(R.string.home_greeting_name, "Ali Yılmaz"))
        tapText(text(R.string.nav_teams))
        names.forEach(::waitFor)
        return viewModel
    }

    /** Waits until a read of the list that reached the stand-in after its first [after] requests has answered. */
    private fun awaitListRead(viewModel: AppViewModel, after: Int) {
        until { standIn.requests.drop(after).any { it.first == "GET /teams" } && !viewModel.state.value.serverTeams.loading }
    }

    @Test fun aRefusedTeamKeepsItsRefusalWhenAResumeReadsTheList() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        standIn.answers["GET /teams/t1"] = { standIn.refuse(403, "NOT_A_MEMBER") }
        tapText("Kuzey Spor")
        waitFor(text(R.string.team_no_access))
        // The list the server sends now no longer holds the team either. The app goes to the background and comes back.
        standIn.teams = JSONArray()
        val before = standIn.requests.size
        scenario!!.moveToState(Lifecycle.State.CREATED)
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        awaitListRead(viewModel, before)
        assertTrue("the screen still says why it shows no team", shown(text(R.string.team_no_access)))
        assertFalse("the screen waits for no read", shown(text(R.string.team_loading)))
        assertEquals("the screen asked once", 1, count("GET /teams/t1"))
    }

    @Test fun aLateRefusalOfATeamScreenLeftBehindStaysOffTheNextOne() {
        standIn.teams = JSONArray().put(team("a", "Alfa Spor", 0, captain)).put(team("b", "Beta Spor", 0, captain))
        val viewModel = teamsTab("Alfa Spor", "Beta Spor")
        val held = CountDownLatch(1)
        standIn.hold["GET /teams/a"] = held
        standIn.answers["GET /teams/a"] = { standIn.refuse(404, "TEAM_NOT_FOUND") }
        // Beta's own read names a member the list did not: the screen shows her once that read answered.
        standIn.answers["GET /teams/b"] = { ok(team("b", "Beta Spor", 0, captain, member("u-2", "Ece Beta", "MEMBER", "2026-11-21T10:00:00Z"))) }
        tapText("Alfa Spor")
        compose.waitUntil(10_000) { count("GET /teams/a") == 1 }
        // The answer is slow; the user goes back and opens the other team, whose answer comes at once.
        compose.onAllNodesWithContentDescription(text(R.string.action_back)).onFirst().performClick()
        waitFor("Beta Spor")
        tapText("Beta Spor")
        waitFor("Ece Beta")
        held.countDown()
        // The refusal of the earlier screen takes its team off the list.
        until { viewModel.state.value.serverTeams.teams?.none { it.id == "a" } == true }
        assertFalse("Beta's screen shows no refusal of Alfa", shown(text(R.string.team_gone)))
        assertTrue("Beta's screen keeps its team", shown("Ece Beta"))
    }

    @Test fun aJoinBetweenTheListAndTheTeamReadIsShownBeforeItIsMarkedSeen() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        // Ece joins while the captain looks at the list: the team's own read names her as new.
        val ece = member("u-2", "Ece Yeni", "MEMBER", "2026-11-25T10:00:00Z")
        standIn.answers["GET /teams/t1"] = { ok(team("t1", "Kuzey Spor", 1, captain, ece)) }
        standIn.answers["POST /teams/t1/joins-seen"] = {
            standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain, ece))
            MockResponse().setResponseCode(204)
        }
        tapText("Kuzey Spor")
        waitFor("Ece Yeni")
        compose.waitUntil(10_000) { count("POST /teams/t1/joins-seen") == 1 }
        // The mark ends with a read of the list, which names no new member any more.
        awaitListRead(viewModel, standIn.requests.indexOfFirst { it.first == "POST /teams/t1/joins-seen" })
        assertEquals(0, viewModel.state.value.serverTeams.badge)
        assertTrue("the captain sees the member the app marked seen", shown(text(R.string.team_recent_joins, 1)))
        assertTrue(shown("Ece Yeni"))
    }

    /** A picture file the photo picker could hand the app. */
    private fun picture(name: String): android.net.Uri {
        val file = java.io.File(context.cacheDir, name)
        val bitmap = android.graphics.Bitmap.createBitmap(600, 400, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.rgb(20, 120, 200)) }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        return android.net.Uri.fromFile(file)
    }

    /** The system back gesture or key, as Android sends it to the activity. */
    private fun systemBack() = scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    /**
     * P7-C2: the user picks a logo on Takım Kur, changes their mind and leaves with the system back, the usual Android way
     * out. The logo goes with the form, as it does with the top bar's arrow, so the next Takım Kur starts without it.
     */
    @Test fun theSystemBackLeavesTakimKurWithoutItsLogo() {
        val viewModel = teamsTab(text(R.string.teams_empty_title))
        tapText(text(R.string.action_create_team))
        waitFor(text(R.string.action_pick_logo))
        scenario!!.onActivity { viewModel.pickDraftLogo(picture("takim-kur.png")) }
        waitFor(text(R.string.action_remove_logo))
        until { viewModel.state.value.serverTeams.draftLogo != null && !viewModel.state.value.serverTeams.busy }
        systemBack()
        waitFor(text(R.string.teams_empty_title))
        until { viewModel.state.value.serverTeams.draftLogo == null }
        tapText(text(R.string.action_create_team))
        waitFor(text(R.string.action_pick_logo))
        assertFalse("the new form shows no logo of the one the user left", shown(text(R.string.action_remove_logo)))
        assertEquals("nothing went to the server", 0, standIn.requests.count { it.first.startsWith("PUT /teams") })
    }

    /**
     * P7-C2: the server refuses the logo on Takım Ayarları and the user leaves with the system back. The refusal goes with
     * the screen, as it does with the arrow, and the team screen does not show it.
     */
    @Test fun theSystemBackLeavesTakimAyarlariWithoutItsRefusal() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        standIn.answers["GET /teams/t1"] = { ok(team("t1", "Kuzey Spor", 0, captain)) }
        standIn.answers["PUT /teams/t1/logo"] = { standIn.refuse(422, "LOGO_INVALID", JSONObject().put("image", "large")) }
        tapText("Kuzey Spor")
        waitFor(text(R.string.action_team_settings))
        tapText(text(R.string.action_team_settings))
        waitFor(text(R.string.action_pick_logo))
        scenario!!.onActivity { viewModel.setLogo("t1", picture("ayarlar.png")) }
        waitFor(text(R.string.logo_invalid))
        systemBack()
        waitFor(text(R.string.blocked_title))
        until { !viewModel.state.value.serverTeams.busy }
        assertFalse("the team screen shows no refusal of Takım Ayarları", shown(text(R.string.logo_invalid)))
        assertEquals(null, viewModel.state.value.serverTeams.problem)
    }

    /**
     * APP-1 of the B4 review: the top bar's arrow is off while As ve Yedek Yerleri waits for the server, and so is the system
     * back. The screen stays, and the refusal that arrives shows there with its hint (S8) and the user's input, not on the
     * team screen. Once the answer is in, the system back leaves as the arrow does and takes the refusal along.
     */
    @Test fun theSystemBackWaitsForTheSeatsAnswerAndItsRefusalStaysOnAsVeYedekYerleri() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        val me = standIn.userId("ali")
        val mine = team("t1", "Kuzey Spor", 0, member(me, "Ali Yılmaz", "CAPTAIN", "2026-11-20T10:00:00Z"), member("u-2", "Ece Kaya", "MEMBER", "2026-11-21T10:00:00Z"))
        standIn.teams = JSONArray().put(mine)
        standIn.answers["GET /teams/t1"] = { ok(mine) }
        val held = CountDownLatch(1)
        standIn.hold["PUT /teams/t1/seats"] = held
        standIn.answers["PUT /teams/t1/seats"] = {
            standIn.refuse(409, "SEATS_BELOW_HOLDERS", JSONObject().put("seat", "SUBSTITUTE").put("holders", 1).put("seats", 0))
        }
        tapText("Kuzey Spor")
        waitFor("Ece Kaya")
        compose.onNode(hasClickAction() and hasText(text(R.string.seats_title))).performScrollTo().performClick()
        waitFor(text(R.string.team_seats_body))
        compose.onNode(hasClickAction() and hasText("0")).performClick()
        compose.onNodeWithTag(seatToggleTag("u-2", Seat.SUBSTITUTE)).performScrollTo().performClick()
        compose.onNode(hasClickAction() and hasText(text(R.string.action_save))).performClick()
        until { viewModel.state.value.serverTeams.busy }
        compose.onAllNodesWithContentDescription(text(R.string.action_back)).onFirst().assertIsNotEnabled()
        systemBack()
        compose.waitForIdle()
        assertTrue("the seats screen stays while the server has not answered", shown(text(R.string.team_seats_body)))
        assertFalse("the team screen does not open", shown(text(R.string.blocked_title)))
        held.countDown()
        until { !viewModel.state.value.serverTeams.busy }
        waitFor(text(R.string.seats_below_substitute, 1, 0))
        assertTrue("the hint of S8 follows the refusal", shown(text(R.string.seats_raise_or_swap_hint)))
        compose.onNodeWithTag(seatToggleTag("u-2", Seat.SUBSTITUTE)).assertIsSelected()
        assertTrue(shown(text(R.string.team_seats_body)))
        // With the answer in, the system back leaves, and the refusal goes with the screen.
        systemBack()
        waitFor(text(R.string.blocked_title))
        assertFalse("the team screen shows no refusal of As ve Yedek Yerleri", shown(text(R.string.seats_below_substitute, 1, 0)))
        assertEquals(1, count("PUT /teams/t1/seats"))
    }

    /**
     * APP-1 of the B4 review: the system back while Takım Kur waits for the server keeps the form, so the refusal that
     * arrives shows on Takım Kur with the name the user typed, and no other screen shows it afterwards.
     */
    @Test fun theSystemBackWaitsForTakimKursAnswerAndItsRefusalStaysOnTheForm() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        standIn.answers["GET /teams/t1"] = { ok(team("t1", "Kuzey Spor", 0, captain)) }
        val created = Regex("PUT /teams/[0-9a-f-]{36}")
        val held = CountDownLatch(1)
        standIn.holdLike[created] = held
        standIn.answersLike[created] = { standIn.refuse(409, "TEAM_LIMIT_REACHED", JSONObject().put("scope", "CAPTAIN").put("limit", 3)) }
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_team))).performClick()
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_team_name))).performTextReplacement("Güney Spor")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_create_team))).performClick()
        until { viewModel.state.value.serverTeams.busy }
        systemBack()
        compose.waitForIdle()
        assertTrue("Takım Kur stays while the server has not answered", shown(text(R.string.field_team_name)))
        held.countDown()
        until { !viewModel.state.value.serverTeams.busy }
        waitFor(text(R.string.team_limit_captain, 3))
        assertTrue("the form keeps the name", shown("Güney Spor"))
        // With the answer in, the system back leaves; neither the Teams tab nor a team screen shows the refusal.
        systemBack()
        waitFor("Kuzey Spor")
        assertFalse(shown(text(R.string.team_limit_captain, 3)))
        tapText("Kuzey Spor")
        waitFor(text(R.string.blocked_title))
        assertFalse("the team screen shows no refusal of Takım Kur", shown(text(R.string.team_limit_captain, 3)))
        assertEquals(1, standIn.requests.count { created.matches(it.first) })
    }

    /** The button [id] on the screen itself, or the one in the open dialog. */
    private fun button(id: Int, inDialog: Boolean = false) =
        compose.onNode(hasClickAction() and hasText(text(id)) and if (inDialog) hasAnyAncestor(isDialog()) else !hasAnyAncestor(isDialog()))

    /** The signed-in account's own team: the captain's, or with [role] MEMBER one that Ece captains. */
    private fun mine(role: String = "CAPTAIN", name: String = "Kuzey Spor", jersey: Int? = null): JSONObject {
        val me = member(standIn.userId("ali"), "Ali Yılmaz", role, "2026-11-20T10:00:00Z").put("jersey", jersey ?: JSONObject.NULL)
        val others = if (role == "CAPTAIN") emptyArray() else arrayOf(member("u-9", "Ece Kaya", "CAPTAIN", "2026-11-19T10:00:00Z"))
        val team = team("t1", name, 0, *others, me).put("myRole", role).put("myJersey", jersey ?: JSONObject.NULL)
        return if (role == "CAPTAIN") team else team.put("newJoins", JSONObject.NULL).apply { getJSONObject("seats").put("waiting", JSONObject.NULL) }
    }

    /** Opens the account's own team from the Teams tab. The team's own read answers with the team the stand-in holds. */
    private fun ownTeam(role: String = "CAPTAIN"): AppViewModel {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        standIn.teams = JSONArray().put(mine(role))
        standIn.answers["GET /teams/t1"] = { standIn.teams.optJSONObject(0)?.let(::ok) ?: standIn.refuse(404, "TEAM_NOT_FOUND") }
        tapText("Kuzey Spor")
        waitFor(text(R.string.jersey_title))
        // The screen counts the new members with its own read's first answer, so that answer is in.
        until { viewModel.state.value.serverTeams.opened?.recentJoins != null && !viewModel.state.value.serverTeams.loading }
        return viewModel
    }

    /**
     * [tap] sends the call [route], and the phone changes to its dark theme, another text size or another language while the
     * server works on it: Android builds the activity anew, and the view model with its call lives on. The server then
     * answers with [answer].
     */
    private fun rebuildDuring(viewModel: AppViewModel, route: String, answer: () -> MockResponse, tap: () -> Unit) {
        val held = CountDownLatch(1)
        standIn.hold[route] = held
        standIn.answers[route] = answer
        tap()
        until { viewModel.state.value.serverTeams.busy && count(route) == 1 }
        scenario!!.recreate()
        compose.waitForIdle()
        held.countDown()
        until { !viewModel.state.value.serverTeams.busy && !viewModel.state.value.serverTeams.loading }
        compose.waitForIdle()
    }

    /**
     * AP-2 of the last B4 check: the phone turns dark while Takım Kur waits. The answer reaches the activity that is on the
     * screen now, which opens the new team; the app sends no second creation.
     */
    @Test fun aRebuildDuringTakimKurStillEndsOnTheNewTeam() {
        val viewModel = teamsTab(text(R.string.teams_empty_title))
        val created = Regex("PUT /teams/[0-9a-f-]{36}")
        val held = CountDownLatch(1)
        standIn.holdLike[created] = held
        standIn.answersLike[created] = {
            val id = standIn.requests.last { created.matches(it.first) }.first.substringAfterLast('/')
            standIn.teams = JSONArray().put(mine(name = "Güney Spor").put("id", id))
            ok(standIn.teams.getJSONObject(0)).setResponseCode(201)
        }
        standIn.answersLike[Regex("GET /teams/[0-9a-f-]{36}")] = { ok(standIn.teams.getJSONObject(0)) }
        button(R.string.action_create_team).performClick()
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_team_name))).performTextReplacement("Güney Spor")
        button(R.string.action_create_team).performClick()
        until { viewModel.state.value.serverTeams.busy }
        scenario!!.recreate()
        compose.waitForIdle()
        held.countDown()
        until { !viewModel.state.value.serverTeams.busy && !viewModel.state.value.serverTeams.loading }
        // The team screen of the new team, and not the form that asked for it.
        waitFor(text(R.string.blocked_title))
        assertTrue(shown("Güney Spor"))
        assertFalse("the form is gone", shown(text(R.string.field_team_name)))
        assertEquals(1, standIn.requests.count { created.matches(it.first) })
        // Back leads to the Teams tab, as without the rebuild (plan U36).
        systemBack()
        waitFor(text(R.string.action_create_team))
        assertFalse(shown(text(R.string.field_team_name)))
    }

    @Test fun aRebuildDuringTakimiSilStillEndsOnTheTeamsTab() {
        val viewModel = ownTeam()
        button(R.string.action_delete_team).performScrollTo().performClick()
        waitFor(text(R.string.team_delete_body))
        rebuildDuring(viewModel, "DELETE /teams/t1", { standIn.teams = JSONArray(); MockResponse().setResponseCode(204) }) {
            button(R.string.action_delete_team, inDialog = true).performClick()
        }
        waitFor(text(R.string.teams_empty_title))
        assertFalse("no screen waits for the deleted team", shown(text(R.string.team_loading)))
    }

    @Test fun aRebuildDuringTakimdanAyrilStillEndsOnTheTeamsTab() {
        val viewModel = ownTeam("MEMBER")
        button(R.string.action_leave_team).performScrollTo().performClick()
        waitFor(text(R.string.team_leave_body))
        rebuildDuring(viewModel, "DELETE /teams/t1/members/${standIn.userId("ali")}", { standIn.teams = JSONArray(); MockResponse().setResponseCode(204) }) {
            button(R.string.action_leave_team, inDialog = true).performClick()
        }
        waitFor(text(R.string.teams_empty_title))
        assertFalse("no screen waits for the team this account left", shown(text(R.string.team_loading)))
    }

    /** Kaydet on the three forms of the team screen closes the form that is on the screen after the rebuild, once. */
    @Test fun aRebuildDuringKaydetStillClosesTheForm() {
        val viewModel = ownTeam()
        button(R.string.seats_title).performScrollTo().performClick()
        waitFor(text(R.string.team_seats_body))
        rebuildDuring(viewModel, "PUT /teams/t1/seats", { ok(mine()) }) { button(R.string.action_save).performClick() }
        waitFor(text(R.string.blocked_title))
        assertFalse("As ve Yedek Yerleri closed", shown(text(R.string.team_seats_body)))

        button(R.string.action_team_settings).performScrollTo().performClick()
        waitFor(text(R.string.action_pick_logo))
        rebuildDuring(viewModel, "PUT /teams/t1/settings", { ok(mine()) }) { button(R.string.action_save).performClick() }
        waitFor(text(R.string.blocked_title))
        assertFalse("Takım Ayarları closed", shown(text(R.string.action_pick_logo)))

        button(R.string.jersey_title).performScrollTo().performClick()
        waitFor(text(R.string.team_jersey_body))
        val me = standIn.userId("ali")
        rebuildDuring(viewModel, "PUT /teams/t1/members/$me/jersey", { ok(member(me, "Ali Yılmaz", "CAPTAIN", "2026-11-20T10:00:00Z")) }) {
            button(R.string.action_save).performClick()
        }
        waitFor(text(R.string.blocked_title))
        assertFalse("Forma Numaran closed", shown(text(R.string.team_jersey_body)))
        // Each answer closed one screen: the team screen is still there, and the forms open again.
        button(R.string.seats_title).performScrollTo().performClick()
        waitFor(text(R.string.team_seats_body))
        compose.waitForIdle()
        assertTrue("the form opened again stays", shown(text(R.string.team_seats_body)))
    }

    /**
     * AP-3 of the last B4 check: the captain deleted the team on another phone, and this phone still shows it. Takımı Sil
     * here gets 404 TEAM_NOT_FOUND, and the screen says that the team is gone; it waits for no read.
     */
    @Test fun takimiSilOfATeamThatIsGoneSaysSo() {
        val viewModel = ownTeam()
        standIn.teams = JSONArray()
        standIn.answers["DELETE /teams/t1"] = { standIn.refuse(404, "TEAM_NOT_FOUND") }
        button(R.string.action_delete_team).performScrollTo().performClick()
        waitFor(text(R.string.team_delete_body))
        button(R.string.action_delete_team, inDialog = true).performClick()
        until { count("DELETE /teams/t1") == 1 && !viewModel.state.value.serverTeams.busy && !viewModel.state.value.serverTeams.loading }
        compose.waitForIdle()
        assertTrue("the screen says that the team is gone", shown(text(R.string.team_gone)))
        assertFalse("the screen waits for no read", shown(text(R.string.team_loading)))
        assertFalse("the question is gone", shown(text(R.string.team_delete_body)))
        systemBack()
        waitFor(text(R.string.teams_empty_title))
        assertFalse("the Teams tab shows no refusal of the team screen", shown(text(R.string.team_gone)))
    }

    /** AP-3: the captain removes the member while that member taps Takımdan Ayrıl, so the server answers 403 NOT_A_MEMBER. */
    @Test fun takimdanAyrilAfterARemovalSaysThatTheTeamIsNoLongerShown() {
        val viewModel = ownTeam("MEMBER")
        val route = "DELETE /teams/t1/members/${standIn.userId("ali")}"
        standIn.teams = JSONArray()
        standIn.answers[route] = { standIn.refuse(403, "NOT_A_MEMBER") }
        button(R.string.action_leave_team).performScrollTo().performClick()
        waitFor(text(R.string.team_leave_body))
        button(R.string.action_leave_team, inDialog = true).performClick()
        until { count(route) == 1 && !viewModel.state.value.serverTeams.busy && !viewModel.state.value.serverTeams.loading }
        compose.waitForIdle()
        assertTrue("the screen says why it shows no team", shown(text(R.string.team_no_access)))
        assertFalse("the screen waits for no read", shown(text(R.string.team_loading)))
    }

    /**
     * RE-1 and AP-6 of the last B4 check: the server takes Kaydet and never answers. The screen holds the user only for the
     * short wait of the app's other writes, then it says that no answer came, keeps the input and lets the user go back.
     */
    @Test fun aServerThatNeverAnswersHoldsAsVeYedekYerleriOnlyForTheShortWait() {
        val viewModel = ownTeam()
        viewModel.correctionTimeoutMs = 700
        standIn.answers["PUT /teams/t1/seats"] = { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        button(R.string.seats_title).performScrollTo().performClick()
        waitFor(text(R.string.team_seats_body))
        button(R.string.action_save).performClick()
        until { viewModel.state.value.serverTeams.busy }
        compose.onAllNodesWithContentDescription(text(R.string.action_back)).onFirst().assertIsNotEnabled()
        waitFor(text(R.string.net_no_answer))
        assertTrue("the form stays", shown(text(R.string.team_seats_body)))
        compose.onAllNodesWithContentDescription(text(R.string.action_back)).onFirst().assertIsEnabled()
        systemBack()
        waitFor(text(R.string.blocked_title))
        assertFalse(shown(text(R.string.net_no_answer)))
    }

    /**
     * AP-7 of the last B4 check: Logo Seç on Takım Ayarları and on Takım Kur first prepares the picture on the phone, which
     * can take long for a picture that the photo picker fetches. Both forms say so and name no server, the system back
     * leaves them, and a picture that is ready after that goes to no server and to no other form.
     */
    @Test fun aPictureInPreparationNamesNoServerAndTheSystemBackLeavesTheForm() {
        val viewModel = ownTeam()
        val finished = java.util.concurrent.atomic.AtomicInteger()
        var release = CountDownLatch(1)
        viewModel.logoCompressor = com.voleybolveveleybol.volleystat.data.LogoCodec.Compressor { _, _, _ ->
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            finished.incrementAndGet()
            ByteArray(100)
        }
        fun leftWhilePreparing(name: String, back: String) {
            waitFor(text(R.string.logo_preparing))
            assertFalse("$name names no server", shown(text(R.string.account_waiting)))
            systemBack()
            waitFor(back)
            assertFalse("$name closed", shown(text(R.string.action_pick_logo)))
            val before = finished.get()
            release.countDown()
            until { finished.get() == before + 2 && !viewModel.state.value.serverTeams.busy }
            // The preparation ended off the main thread; what it posts there runs before the checks.
            repeat(5) { Thread.sleep(50); compose.waitForIdle() }
            assertEquals("$name: nothing went to the server", 0, standIn.requests.count { it.first.startsWith("PUT /teams") })
            assertEquals(null, viewModel.state.value.serverTeams.draftLogo)
            assertFalse(viewModel.state.value.serverTeams.preparingLogo)
        }
        tapText(text(R.string.action_team_settings))
        waitFor(text(R.string.action_pick_logo))
        scenario!!.onActivity { viewModel.setLogo("t1", picture("ayarlar-bekle.png")) }
        leftWhilePreparing("Takım Ayarları", text(R.string.blocked_title))

        systemBack()
        waitFor(text(R.string.action_create_team))
        button(R.string.action_create_team).performClick()
        waitFor(text(R.string.action_pick_logo))
        release = CountDownLatch(1)
        scenario!!.onActivity { viewModel.pickDraftLogo(picture("kur-bekle.png")) }
        leftWhilePreparing("Takım Kur", text(R.string.action_create_team))
    }

    /**
     * The server gave the captaincy to someone else while Takım Ayarları prepares a picture. The next read closes the form,
     * and the picture goes with it: the app sends nothing, and the team screen shows no refusal.
     */
    @Test fun aPictureInPreparationGoesWithTakimAyarlariWhenTheCaptaincyIsGone() {
        val viewModel = ownTeam()
        val finished = java.util.concurrent.atomic.AtomicInteger()
        val release = CountDownLatch(1)
        viewModel.logoCompressor = com.voleybolveveleybol.volleystat.data.LogoCodec.Compressor { _, _, _ ->
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            finished.incrementAndGet()
            ByteArray(100)
        }
        tapText(text(R.string.action_team_settings))
        waitFor(text(R.string.action_pick_logo))
        scenario!!.onActivity { viewModel.setLogo("t1", picture("devir.png")) }
        waitFor(text(R.string.logo_preparing))
        standIn.teams = JSONArray().put(mine("MEMBER"))
        scenario!!.onActivity { viewModel.loadTeams() }
        waitFor(text(R.string.action_leave_team))
        assertFalse("the form closed", shown(text(R.string.action_pick_logo)))
        assertFalse("nothing is in preparation any more", viewModel.state.value.serverTeams.preparingLogo)
        release.countDown()
        until { finished.get() == 2 && !viewModel.state.value.serverTeams.busy }
        // The preparation ended off the main thread; what it posts there runs before the checks.
        repeat(5) { Thread.sleep(50); compose.waitForIdle() }
        assertEquals("nothing went to the server", 0, standIn.requests.count { it.first.startsWith("PUT /teams") })
        assertEquals("the team screen shows no refusal", null, viewModel.state.value.serverTeams.problem)
    }

    /**
     * Plan P7 through the real navigation: Takım Ayarları, Forma Numaran and Çıkarılanlar open from the team screen, each
     * sends its call and goes back, and Takımı Sil ends on the Teams tab without the team.
     */
    @Test fun theCaptainsScreensOpenFromTheTeamScreenAndTakimiSilEndsOnTheList() {
        standIn.teams = JSONArray().put(team("t1", "Kuzey Spor", 0, captain))
        val viewModel = teamsTab("Kuzey Spor")
        val me = standIn.userId("ali")
        val mine = { name: String, jersey: Int? ->
            team("t1", name, 0, member(me, "Ali Yılmaz", "CAPTAIN", "2026-11-20T10:00:00Z").put("jersey", jersey ?: JSONObject.NULL))
                .put("myJersey", jersey ?: JSONObject.NULL)
        }
        standIn.teams = JSONArray().put(mine("Kuzey Spor", null))
        // The team's own read answers with the team as the stand-in holds it now.
        standIn.answers["GET /teams/t1"] = { standIn.teams.optJSONObject(0)?.let(::ok) ?: standIn.refuse(404, "TEAM_NOT_FOUND") }
        tapText("Kuzey Spor")
        waitFor(text(R.string.action_team_settings))

        // Takım Ayarları: the form starts from the team, Kaydet sends the name and goes back.
        standIn.answers["PUT /teams/t1/settings"] = {
            standIn.teams = JSONArray().put(mine("Güney Spor", null))
            ok(mine("Güney Spor", null))
        }
        tapText(text(R.string.action_team_settings))
        waitFor(text(R.string.action_pick_logo))
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_team_name))).performTextReplacement("Güney Spor")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_save))).performClick()
        waitFor(text(R.string.blocked_title))
        until { count("PUT /teams/t1/settings") == 1 }
        assertTrue(shown("Güney Spor"))

        // Forma Numaran: the own number goes to the member's own route.
        standIn.answers["PUT /teams/t1/members/$me/jersey"] = {
            standIn.teams = JSONArray().put(mine("Güney Spor", 4))
            ok(member(me, "Ali Yılmaz", "CAPTAIN", "2026-11-20T10:00:00Z").put("jersey", 4))
        }
        tapText(text(R.string.jersey_title))
        waitFor(text(R.string.team_jersey_body))
        compose.onNode(hasSetTextAction() and hasText(text(R.string.field_my_jersey))).performTextReplacement("4")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_save))).performClick()
        waitFor(text(R.string.blocked_title))
        assertEquals(1, count("PUT /teams/t1/members/$me/jersey"))
        until { viewModel.state.value.serverTeams.teamOf("t1")?.myJersey == 4 }

        // Çıkarılanlar: the list, and Engeli Kaldır.
        standIn.answers["GET /teams/t1/blocks"] = {
            ok(JSONObject().put("blocked", JSONArray().put(JSONObject().put("userId", "u-9").put("displayName", "Engelli Kişi").put("blockedAt", "2026-11-22T10:00:00Z"))))
        }
        standIn.answers["DELETE /teams/t1/blocks/u-9"] = {
            standIn.answers["GET /teams/t1/blocks"] = { ok(JSONObject().put("blocked", JSONArray())) }
            MockResponse().setResponseCode(204)
        }
        tapText(text(R.string.blocked_title))
        waitFor("Engelli Kişi")
        compose.onNode(hasClickAction() and hasText(text(R.string.action_unblock))).performClick()
        waitFor(text(R.string.blocked_empty))
        assertEquals(1, count("DELETE /teams/t1/blocks/u-9"))
        compose.onAllNodesWithContentDescription(text(R.string.action_back)).onFirst().performClick()

        // Takımı Sil: the question, then the Teams tab without the team.
        standIn.answers["DELETE /teams/t1"] = {
            standIn.teams = JSONArray()
            MockResponse().setResponseCode(204)
        }
        waitFor(text(R.string.action_delete_team))
        compose.onNode(hasClickAction() and hasText(text(R.string.action_delete_team))).performScrollTo().performClick()
        waitFor(text(R.string.team_delete_body))
        compose.onAllNodes(hasClickAction() and hasText(text(R.string.action_delete_team))).onLast().performClick()
        waitFor(text(R.string.teams_empty_title))
        assertEquals(1, count("DELETE /teams/t1"))
        assertFalse(shown("Güney Spor"))
    }
}
