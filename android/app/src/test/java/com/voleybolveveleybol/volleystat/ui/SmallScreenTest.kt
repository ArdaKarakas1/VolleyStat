package com.voleybolveveleybol.volleystat.ui

import com.voleybolveveleybol.volleystat.ui.screens.HomeScreen
import com.voleybolveveleybol.volleystat.ui.screens.ProfileScreen
import com.voleybolveveleybol.volleystat.RecordingFile
import com.voleybolveveleybol.volleystat.RecordingCopy
import com.voleybolveveleybol.volleystat.AppUiState
import com.voleybolveveleybol.volleystat.ui.screens.ScoreCheckDialog
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.AccountUi
import com.voleybolveveleybol.volleystat.AnalysisUi
import com.voleybolveveleybol.volleystat.CorrectionProblem
import com.voleybolveveleybol.volleystat.JobLoad
import com.voleybolveveleybol.volleystat.ui.screens.RalliesScreen
import com.voleybolveveleybol.volleystat.ui.screens.StatusScreen
import com.voleybolveveleybol.volleystat.ui.screens.MarkRalliesScreen
import com.voleybolveveleybol.volleystat.model.Span
import com.voleybolveveleybol.volleystat.model.VideoCheck
import com.voleybolveveleybol.volleystat.model.RallyMark
import com.voleybolveveleybol.volleystat.model.Marking
import com.voleybolveveleybol.volleystat.LegacyQuestion
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.RalliesLoad
import com.voleybolveveleybol.volleystat.ReportLoad
import com.voleybolveveleybol.volleystat.UnconfirmedDeletion
import com.voleybolveveleybol.volleystat.model.AnalysisJob
import com.voleybolveveleybol.volleystat.model.AnalysisSummary
import com.voleybolveveleybol.volleystat.model.Coverage
import com.voleybolveveleybol.volleystat.model.Draft
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.MatchRecord
import com.voleybolveveleybol.volleystat.model.MatchReport
import com.voleybolveveleybol.volleystat.model.MatchRules
import com.voleybolveveleybol.volleystat.model.Player
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.voleybolveveleybol.volleystat.model.PlayerLine
import com.voleybolveveleybol.volleystat.model.Rally
import com.voleybolveveleybol.volleystat.model.RecordingRoom
import com.voleybolveveleybol.volleystat.model.RoomLimit
import com.voleybolveveleybol.volleystat.model.RallyList
import com.voleybolveveleybol.volleystat.model.ReviewCard
import com.voleybolveveleybol.volleystat.model.ReviewDeck
import com.voleybolveveleybol.volleystat.model.SetScore
import com.voleybolveveleybol.volleystat.model.StatValue
import com.voleybolveveleybol.volleystat.model.Team
import com.voleybolveveleybol.volleystat.model.TeamStats
import com.voleybolveveleybol.volleystat.model.VideoSource
import com.voleybolveveleybol.volleystat.model.gapTarget
import com.voleybolveveleybol.volleystat.model.rallyTarget
import com.voleybolveveleybol.volleystat.part
import com.voleybolveveleybol.volleystat.ui.screens.ClipPlaceholder
import com.voleybolveveleybol.volleystat.ui.screens.ConfirmDialog
import com.voleybolveveleybol.volleystat.ui.screens.LegacyScreen
import com.voleybolveveleybol.volleystat.ui.screens.LoginScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchCreateScreen
import com.voleybolveveleybol.volleystat.ui.screens.MatchTeamsScreen
import com.voleybolveveleybol.volleystat.ui.screens.PlayersScreen
import com.voleybolveveleybol.volleystat.ui.screens.RallyEditorScreen
import com.voleybolveveleybol.volleystat.ui.screens.FRAMING_TAG
import com.voleybolveveleybol.volleystat.ui.screens.RecordOverlay
import com.voleybolveveleybol.volleystat.ui.screens.RecordUi
import com.voleybolveveleybol.volleystat.ui.screens.RegisterScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReportScreen
import com.voleybolveveleybol.volleystat.ui.screens.ReviewScreen
import com.voleybolveveleybol.volleystat.ui.theme.VolleyStatTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The older screens on a small phone and with large text. Each screen shows in an activity of its own, because a dialog and a
 * sheet have a window of their own and take the text size from the phone. Every team, player and number here is invented.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h568dp-xhdpi")
class SmallScreenTest {
    @get:Rule val compose = createEmptyComposeRule()

    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private fun text(id: Int, vararg arguments: Any) = context.getString(id, *arguments)
    private val density get() = context.resources.displayMetrics.density

    /** A phone by its width and height in dp and by its text size. */
    private data class Phone(val width: Int, val height: Int, val scale: Float)

    private val smallest = Phone(320, 568, 1f)
    private val large = Phone(320, 568, 1.5f)
    private val largest = Phone(320, 568, 2f)
    private val narrowLargest = Phone(360, 640, 2f)
    private val usual = Phone(411, 891, 1f)

    @After fun usualTextAgain() = RuntimeEnvironment.setFontScale(1f)

    /** Where the bar with the three buttons stands on a phone that lies on its side. */
    private enum class Bar { SIDE, BELOW }

    /**
     * [content] on [phone]. A [keyboard] of 250 dp is one the test reports to the screen; no real one opens here. With a [bar] the system
     * takes its part of the screen, and without one the content has all of it.
     */
    private fun on(phone: Phone, keyboard: Boolean = false, bar: Bar? = null, dark: Boolean = false, content: @Composable () -> Unit, check: () -> Unit) {
        val side = if (phone.width > phone.height) "land" else "port"
        RuntimeEnvironment.setQualifiers("+w${phone.width}dp-h${phone.height}dp-$side-xhdpi")
        RuntimeEnvironment.setFontScale(phone.scale)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    val insets = if (keyboard) keyboardInsets() else bar?.let(::systemBars)
                    VolleyStatTheme(dark = dark) {
                        if (insets != null) DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(insets)) { content() } else content()
                    }
                }
            }
            compose.waitForIdle()
            check()
        }
    }

    private fun px(dp: Int) = Math.round(dp * density)

    private fun systemBars(bar: Bar): WindowInsetsCompat = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(24), 0, 0))
        .setInsets(WindowInsetsCompat.Type.navigationBars(), if (bar == Bar.SIDE) Insets.of(0, 0, px(48), 0) else Insets.of(0, 0, 0, px(48)))
        .build()

    private fun keyboardInsets(): WindowInsetsCompat {
        return WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, px(24), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px(48)))
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px(250)))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
    }

    // ----- What a test asks of a node -----

    private fun scrollerOf(node: SemanticsNode): SemanticsNode? = generateSequence(node.parent) { it.parent }.firstOrNull { SemanticsProperties.VerticalScrollAxisRange in it.config }

    /** Brings the node onto the screen where something scrolls. The part of it that shows then is as tall as the node itself. */
    private fun reach(what: String, node: SemanticsNodeInteraction): SemanticsNode {
        val before = node.fetchSemanticsNode(what)
        // The calendar turns its pages sideways, so the part that scrolls up and down is asked by name.
        scrollerOf(before)?.let { scroller -> scroll(scroller, before.positionInRoot.y - scroller.boundsInRoot.center.y + before.size.height / 2f) }
        return node.fetchSemanticsNode(what).also {
            assertTrue("$what shows ${it.boundsInRoot.height / density} dp of ${it.size.height / density}", it.size.height > 0 && it.boundsInRoot.height >= it.size.height - 1)
        }
    }

    private fun scroll(scroller: SemanticsNode, by: Float) {
        compose.onNode(SemanticsMatcher("the scrolling part") { it.id == scroller.id }, useUnmergedTree = true).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, by) }
        compose.waitForIdle()
    }

    /** The height, in dp, of the scrolling part that holds the node. */
    private fun roomAround(node: SemanticsNodeInteraction): Float = scrollerOf(node.fetchSemanticsNode())!!.boundsInRoot.height / density

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val out = mutableListOf<TextLayoutResult>()
        node.fetchSemanticsNode().config.getOrNull(SemanticsActions.GetTextLayoutResult)!!.action!!.invoke(out)
        return out.single()
    }

    /** Every letter of the text has its place: no ellipsis, no line past the bottom and none past the side. */
    private fun assertWhole(what: String, node: SemanticsNodeInteraction) {
        val layout = layoutOf(node)
        val lines = 0 until layout.lineCount
        assertFalse("$what ends in an ellipsis after ${layout.lineCount} lines", lines.any { layout.isLineEllipsized(it) })
        assertFalse("$what loses lines at the bottom", layout.didOverflowHeight)
        lines.forEach { line ->
            val wide = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue("$what is ${wide / density} dp wide in ${layout.size.width / density}", wide <= layout.size.width + 1)
        }
    }

    /** Whole, and no line ends inside a word. */
    private fun assertReadable(what: String, node: SemanticsNodeInteraction) {
        assertWhole(what, node)
        val layout = layoutOf(node)
        val text = layout.layoutInput.text.text
        (0 until layout.lineCount - 1).map(layout::getLineEnd).forEach { end ->
            assertTrue("$what breaks inside a word: '${text.substring(0, end)}'", text[end - 1].isWhitespace() || text[end].isWhitespace())
        }
    }

    private fun word(text: String) = compose.onNode(hasText(text), useUnmergedTree = true)
    private fun button(text: String) = compose.onNode(hasClickAction() and hasText(text))

    // ----- 04: the sheets -----

    private val names = listOf("Kuzey Gençlik", "Güney Voleybol", "Batı Spor", "Doğu Spor", "Merkez Lisesi", "Okul Takımı", "Mahalle Takımı", "Yaz Ligi Takımı", "Kış Ligi Takımı", "Genç Kızlar")

    private fun openWhole() {
        val expandable = SemanticsMatcher("a sheet that opens further") { SemanticsActions.Expand in it.config }
        if (compose.onAllNodes(expandable).fetchSemanticsNodes().isNotEmpty()) compose.onNode(expandable).performSemanticsAction(SemanticsActions.Expand)
        compose.waitForIdle()
    }

    @Test fun theTeamSheetReachesItsLastTeamAndTheFieldForANewOne() {
        // Five saved teams filled the smallest phone, ten the usual one. The field and its button came after them.
        listOf(smallest to 6, largest to 3, usual to 10).forEach { (phone, count) ->
            val teams = List(count) { Team("t$it", names[it]) }
            var added: String? = null
            on(phone, content = { MatchTeamsScreen(Draft(), teams, { _, team -> added = team.name }, { Team("new", it) }, {}, {}, {}) }) {
                compose.onAllNodesWithText(text(R.string.match_team_pick)).onFirst().performClick()
                openWhole()
                reach("the last of $count teams on $phone", button(names[count - 1]))
                reach("the field on $phone", compose.onNode(hasSetTextAction() and hasText(text(R.string.teams_new_label)))).let { field ->
                    compose.onNode(SemanticsMatcher("the field") { it.id == field.id }).performSemanticsAction(SemanticsActions.SetText) { it(AnnotatedString("Yeni Takım")) }
                }
                reach("the button on $phone", button(text(R.string.team_sheet_add)))
                button(text(R.string.team_sheet_add)).performClick()
                compose.waitForIdle()
                assertEquals("on $phone", "Yeni Takım", added)
            }
        }
    }

    @Test fun theRosterSheetReachesBothTeamsInHalfAScreen() {
        // The app shares the screen with another one.
        val teams = listOf(Team("t1", "Kuzey Gençlik ve Spor Kulübü Kadın Takımı"), Team("t2", "Güney Mahallesi Voleybol Gönüllüleri"))
        var opened: String? = null
        val draft = Draft(homeTeam = teams[0].name, awayTeam = teams[1].name, homeTeamId = "t1", awayTeamId = "t2")
        on(Phone(320, 300, 2f), content = { MatchTeamsScreen(draft, teams, { _, _ -> }, { null }, { opened = it.name }, {}, {}) }) {
            button(text(R.string.match_rosters_action)).performScrollTo().performClick()
            openWhole()
            val last = compose.onAllNodes(hasClickAction() and hasText(teams[1].name)).onLast()
            reach("the second team", last)
            last.performClick()
            compose.waitForIdle()
            assertEquals(teams[1].name, opened)
        }
    }

    // ----- 03: the date -----

    @Test fun theDateCanBeSavedOnASmallPhoneAndOnItsSide() {
        listOf(Phone(568, 320, 1f), Phone(891, 411, 1f), smallest, largest).forEach { phone ->
            var saved: Draft? = null
            on(phone, content = { MatchCreateScreen(Draft(), "2026-08-12", { edit -> saved = edit(Draft()) }, {}, {}) }) {
                compose.onNode(hasClickAction() and hasText(text(R.string.match_date), substring = true)).performScrollTo().performClick()
                compose.waitForIdle()
                // August 2026 needs six weeks, the tallest month there is. The calendar names a day in the language of the phone, which is English here.
                val last = compose.onNode(hasClickAction() and hasText("August 31, 2026", substring = true))
                reach("the last day on $phone", last)
                last.performClick()
                val save = compose.onAllNodes(hasClickAction() and hasText(text(R.string.action_continue))).onLast()
                val seen = reach("the button of the dialog on $phone", save)
                assertTrue("the button of the dialog on $phone ends at ${seen.boundsInRoot.right / density}", seen.boundsInRoot.right <= phone.width * density)
                save.performClick()
                compose.waitForIdle()
                assertEquals("on $phone", "2026-08-31", saved?.playedOn)
            }
        }
    }

    @Test fun theYearsOfTheCalendarOpenOnItsSide() = on(Phone(568, 320, 1f), content = { MatchCreateScreen(Draft(), "2026-08-12", {}, {}, {}) }) {
        compose.onNode(hasClickAction() and hasText(text(R.string.match_date), substring = true)).performScrollTo().performClick()
        // The years are a list that scrolls by itself, inside the calendar that scrolls too.
        compose.onNode(hasClickAction() and hasText("August 2026")).performClick()
        compose.onNode(hasClickAction() and hasText("2027", substring = true)).performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText("August 2027")).fetchSemanticsNodes().isNotEmpty())
    }

    // ----- 06: the record screen -----

    private val low = RecordUi(room = RecordingRoom(24, RoomLimit.SPACE, short = true))
    @Composable private fun Overlay(ui: RecordUi, onStart: () -> Unit = {}, onStop: () -> Unit = {}) = RecordOverlay(ui, onStart, onStop, {}, {}, {}) { Box(Modifier.fillMaxSize()) }
    private val size = RecordingRoom(107, RoomLimit.SIZE, short = false)

    @Test fun noMessageTakesTheRoomOfTheRecordButton() {
        val states = mapOf(
            "ready" to RecordUi(room = RecordingRoom(107, RoomLimit.SIZE, short = false)), "low space" to low, "stopped by itself" to low.copy(failed = true),
            "no camera" to low.copy(cameraUnavailable = true), "running" to low.copy(recording = true, elapsedMs = 5_400_000),
            "wide lens" to low.copy(smallestZoom = 0.6f), "no wide lens" to low.copy(smallestZoom = 1f),
        )
        listOf(smallest, large, largest, narrowLargest, Phone(568, 320, 1f), Phone(568, 320, 2f)).forEach { phone ->
            states.forEach { (name, ui) ->
                on(phone, content = { Overlay(ui) }) {
                    val label = text(if (ui.recording) R.string.record_stop else R.string.record_start)
                    val button = compose.onNode(hasClickAction() and hasContentDescription(label)).fetchSemanticsNode()
                    assertEquals("the height of the button, $name on $phone", 80f, button.boundsInRoot.height / density, 0.5f)
                    assertEquals("the width of the button, $name on $phone", 80f, button.boundsInRoot.width / density, 0.5f)
                }
            }
        }
    }

    @Test fun theLensSwitchKeepsItsSizeBesideTheRecordButton() {
        listOf(smallest, large, largest, narrowLargest, Phone(568, 320, 1f), Phone(568, 320, 2f)).forEach { phone ->
            on(phone, content = { Overlay(low.copy(smallestZoom = 0.6f)) }) {
                listOf(text(R.string.record_zoom_wide, "0,6x"), text(R.string.record_zoom_normal)).forEach { lens ->
                    val bounds = compose.onNode(hasClickAction() and hasContentDescription(lens)).fetchSemanticsNode().boundsInRoot
                    assertEquals("the height of $lens on $phone", 48f, bounds.height / density, 0.5f)
                    assertEquals("the width of $lens on $phone", 48f, bounds.width / density, 0.5f)
                }
            }
        }
    }

    @Test fun everyMessageOfTheRecordScreenCanBeReadToItsEnd() {
        listOf(largest, narrowLargest, Phone(568, 320, 1.5f), Phone(568, 320, 2f)).forEach { phone ->
            on(phone, content = { Overlay(low.copy(failed = true)) }) {
                reach("the error on $phone", word(text(R.string.record_error)))
                reach("the space that is left on $phone", compose.onNode(hasText(text(R.string.record_room_short, 20), substring = true), useUnmergedTree = true))
            }
        }
    }

    /** The captain fits the court into the brackets, so no message may move them or lie over them. */
    @Test fun noMessageMovesOrCoversTheBrackets() {
        val states = mapOf(
            "nothing to say" to RecordUi(), "ready" to RecordUi(room = size), "low space" to low, "no space" to RecordUi(room = RecordingRoom(0, RoomLimit.SPACE, short = true)),
            "stopped by itself" to low.copy(failed = true), "no camera" to low.copy(cameraUnavailable = true), "held upright" to low.copy(heldUpright = true),
            "wide lens" to low.copy(smallestZoom = 0.6f), "no wide lens" to RecordUi(room = size, smallestZoom = 1f), "no wide lens and low space" to low.copy(smallestZoom = 1f),
        )
        listOf(
            Triple(Phone(800, 360, 1f), null, 200f), Triple(Phone(568, 320, 1f), null, 180f),
            Triple(Phone(800, 360, 1f), Bar.SIDE, 200f), Triple(Phone(568, 320, 1f), Bar.SIDE, 180f), Triple(Phone(568, 320, 1f), Bar.BELOW, 130f),
        ).forEach { (phone, bar, least) ->
            val places = states.mapValues { (name, ui) ->
                var brackets = Rect.Zero
                on(phone, bar = bar, content = { Overlay(ui) }) {
                    brackets = compose.onNodeWithTag(FRAMING_TAG).fetchSemanticsNode().boundsInRoot
                    val arm = 28 * density
                    val corners = listOf(brackets.topLeft, brackets.topRight - Offset(arm, 0f), brackets.bottomLeft - Offset(0f, arm), brackets.bottomRight - Offset(arm, arm)).map { Rect(it, Size(arm, arm)) }
                    everyWord().forEach { words -> assertFalse("$name on $phone: ${words.config[SemanticsProperties.Text]} lies over a bracket", corners.any { it.overlaps(words.boundsInRoot) }) }
                }
                brackets
            }
            assertEquals("the brackets on $phone, $bar: $places", 1, places.values.toSet().size)
            val shown = places.values.first()
            assertTrue("$phone, $bar: ${shown.width / density} x ${shown.height / density}", shown.height >= least * density && shown.width >= 300 * density)
        }
    }

    /** The brackets frame what the file will hold. The picture can be narrower than the screen or lower, and the black beside it is not filmed. */
    @Test fun theBracketsStandInsideThePicture() {
        val tall = Phone(360, 900, 1f)
        listOf(
            Triple(Phone(800, 360, 1f), true, null), Triple(Phone(800, 360, 1f), true, Bar.SIDE), Triple(Phone(568, 320, 1f), true, Bar.BELOW),
            Triple(tall, false, null), Triple(tall, false, Bar.BELOW),
            // A window of a split screen has another shape than the display, and the picture keeps the shape of the display.
            Triple(Phone(411, 600, 1f), true, null), Triple(Phone(600, 411, 1f), false, null),
        ).forEach { (phone, wide, bar) ->
            on(phone, bar = bar, content = { RecordOverlay(RecordUi(), {}, {}, {}, {}, {}, pictureWide = wide) { Box(Modifier.fillMaxSize().testTag("picture")) } }) {
                val picture = compose.onNodeWithTag("picture").fetchSemanticsNode().boundsInRoot
                val brackets = compose.onNodeWithTag(FRAMING_TAG).fetchSemanticsNode().boundsInRoot
                assertEquals("$phone, wide $wide, $bar: $brackets in $picture", brackets, brackets.intersect(picture))
            }
        }
    }

    /** The box about the lens has its button at its side, so a box that is cut off can hide the way to close it. */
    @Test fun withTheUsualTextSizeEveryBoxShowsWhole() {
        val states = mapOf(
            "ready" to RecordUi(room = size), "low space" to low, "held upright" to RecordUi(room = size, heldUpright = true), "held upright and low space" to low.copy(heldUpright = true),
            "no wide lens" to RecordUi(room = size, smallestZoom = 1f), "no wide lens and low space" to low.copy(smallestZoom = 1f),
            "camera error" to RecordUi(room = size, failed = true), "camera error and low space" to low.copy(failed = true),
        )
        listOf(568 to 320, 640 to 360, 731 to 411, 780 to 360, 891 to 411).forEach { (width, height) ->
            Bar.entries.forEach { bar ->
                states.forEach { (name, ui) ->
                    on(Phone(width, height, 1f), bar = bar, content = { Overlay(ui) }) {
                        val close = compose.onAllNodesWithContentDescription(text(R.string.record_no_wide_close)).fetchSemanticsNodes()
                        // An error keeps the line about the space below it on purpose, and the lowest screen has no room for both. So the error shows
                        // whole, and the person scrolls to the line.
                        val words = if (ui.failed) listOf(word(text(R.string.record_error)).fetchSemanticsNode()) else everyWord()
                        (words + close).forEach { box ->
                            assertEquals("$name on $width x $height, $bar: ${box.config.getOrNull(SemanticsProperties.Text) ?: "the close button"}", box.size.height / density, box.boundsInRoot.height / density, 0.6f)
                        }
                        if (ui.failed) reach("the line below the error, $name on $width x $height, $bar", compose.onNode(hasText("yaklaşık", substring = true), useUnmergedTree = true))
                    }
                }
            }
        }
    }

    /** Every text, with the part of it that the screen shows. */
    private fun everyWord() = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()

    /** The near corners of the court lie in the lower half of the picture. Larger text gets a larger part of it. */
    @Test fun theLongestWordsLeaveTheNearHalfOfThePictureFree() {
        val states = listOf(low.copy(smallestZoom = 1f), low.copy(failed = true))
        listOf(Phone(800, 360, 1f), Phone(568, 320, 1f), Phone(568, 320, 1.3f)).forEach { phone ->
            (Bar.entries + null).forEach { bar ->
                states.forEach { ui ->
                    on(phone, bar = bar, content = { Overlay(ui) }) {
                        val end = everyWord().maxOf { it.boundsInRoot.bottom } / density
                        assertTrue("on $phone, $bar the words end at $end", end <= phone.height / 2f * phone.scale + 0.5f)
                    }
                }
            }
        }
    }

    /** A window with no room for two arms and a gap between them would draw crosses. */
    @Test fun aWindowThatIsTooLowForTheBracketsShowsNone() = on(Phone(568, 170, 1f), content = { Overlay(RecordUi()) }) {
        compose.onNodeWithTag(FRAMING_TAG).assertDoesNotExist()
    }

    // ----- 12: the range editor -----

    private val video = LocalVideo("/data/kayit.mp4", VideoSource.CAMERA, "kayit.mp4", 1_000, "video/mp4", 60_000, 1920, 1080, null)
    private fun match(home: String = "Kuzey Gençlik", away: String = "Güney Voleybol") = MatchRecord("m1", home, away, 1L, video)
    private val job = AnalysisJob("j1", "v1", AnalysisSummary.NEEDS_REVIEW, null, null, null, "demo", "MOCK", true, null, 3, 3, 3)
    private val rallies = RallyList(
        listOf(rally(1, 2_000, 9_000), rally(2, 15_000, 24_000), rally(3, 40_000, 49_000)),
        version = 7, confirmed = false, videoDurationMs = 60_000, matches = listOf(part(SetScore(1, 0, 0, false))),
    )
    private fun rally(sequence: Int, startMs: Long, endMs: Long) = Rally("r$sequence", sequence, startMs, endMs, true, Rally.PROPOSED, null, null)
    private val quiet = AnalysisUi("m1", JobLoad.READY, job, rallies = rallies, ralliesLoad = RalliesLoad.READY)

    private var analysis by mutableStateOf(quiet)
    private val bar get() = compose.onNode(hasContentDescription(text(R.string.editor_seek)))

    @Test fun aRefusedCorrectionLeavesTheRangeEditorItsForm() {
        val editors = mapOf("a rally" to rallyTarget(rallies, "r2")!!, "a pause" to gapTarget(rallies, 24_000)!!)
        editors.forEach { (name, target) ->
            listOf(large, largest, narrowLargest, Phone(891, 411, 1f)).forEach { phone ->
                analysis = quiet
                on(phone, content = { RallyEditorScreen(target, analysis, FakeControl(20_000).video, { _, _ -> }, {}, {}, { _, _ -> }, {}, onChooseWinner = {}) }) {
                    val room = roomAround(bar)
                    // The user stands at the end of the form when the answer comes.
                    scroll(scrollerOf(bar.fetchSemanticsNode())!!, 9_999f)
                    listOf(
                        quiet.copy(correcting = true) to text(R.string.correction_sending),
                        quiet.copy(correctionProblem = CorrectionProblem.STALE) to text(R.string.correction_stale),
                        quiet.copy(correctionProblem = CorrectionProblem.UNREACHABLE) to text(R.string.correction_unreachable),
                    ).forEach { (state, words) ->
                        analysis = state
                        compose.waitForIdle()
                        assertEquals("the form of $name on $phone keeps its height next to '$words'", room, roomAround(bar), 1f)
                        val line = word(words).fetchSemanticsNode()
                        assertTrue("'$words' starts on the screen, $name on $phone", line.boundsInRoot.height > 0 && line.boundsInRoot.top >= line.positionInRoot.y - 1)
                    }
                    reach("the bar on $phone", bar)
                }
            }
        }
    }

    /** The user reads why the server refused, scrolls to the step button and taps it as often as the moment needs. */
    @Test fun afterARefusalTheControlsOfTheRangeEditorStayUnderTheFinger() {
        // On the first four the refusal opens the form. On the others it stands above the buttons and the form has to scroll.
        listOf(large, largest, Phone(360, 640, 1.5f), Phone(891, 411, 1f), smallest, Phone(360, 640, 1f), Phone(411, 731, 1f)).forEach { phone ->
            listOf(CorrectionProblem.UNREACHABLE, CorrectionProblem.OVERLAP, CorrectionProblem.STALE).forEach { problem ->
                analysis = quiet
                val control = FakeControl(20_000)
                val clear = { analysis = analysis.copy(correctionProblem = null) }
                on(phone, content = { RallyEditorScreen(rallyTarget(rallies, "r2")!!, analysis, control.video, { _, _ -> }, {}, {}, { _, _ -> }, {}, onProblemSeen = clear) }) {
                    analysis = quiet.copy(correctionProblem = problem, overlapsRally = 3)
                    compose.waitForIdle()
                    val step = button(text(R.string.editor_back_02))
                    val place = reach("the step button on $phone", step).boundsInRoot
                    repeat(3) { tap ->
                        compose.onRoot().performTouchInput { click(place.center) }
                        compose.waitForIdle()
                        assertEquals("the step button after tap ${tap + 1}, $problem on $phone", place, step.fetchSemanticsNode().boundsInRoot)
                    }
                    assertEquals("each tap moved the picture, $problem on $phone", 19_400L, control.positionMs)
                    // The bar starts a drag, which is the other way to move the picture.
                    val drag = reach("the bar on $phone", bar).boundsInRoot
                    bar.performSemanticsAction(SemanticsActions.SetProgress) { it(5_000f) }
                    compose.waitForIdle()
                    assertEquals("the bar under the finger, $problem on $phone", drag, bar.fetchSemanticsNode().boundsInRoot)
                }
            }
        }
    }

    @Test fun withRoomForItTheRefusalStaysAboveTheButtons() {
        listOf(smallest, usual).forEach { phone ->
            analysis = quiet.copy(correctionProblem = CorrectionProblem.OVERLAP, overlapsRally = 3)
            on(phone, content = { RallyEditorScreen(rallyTarget(rallies, "r2")!!, analysis, FakeControl(20_000).video, { _, _ -> }, {}, {}, { _, _ -> }, {}) }) {
                val line = word(text(R.string.correction_overlap, 3))
                assertEquals("on $phone nothing scrolls the line away", null, scrollerOf(line.fetchSemanticsNode()))
                assertTrue("on $phone the form keeps a third of the screen", roomAround(bar) >= phone.height / 3f)
            }
        }
    }

    @Test fun theStepButtonsNameTheirUnitWithTheLargestText() = on(
        largest, content = { RallyEditorScreen(rallyTarget(rallies, "r2")!!, quiet, FakeControl(20_000).video, { _, _ -> }, {}, {}, { _, _ -> }, {}) },
    ) {
        listOf(R.string.editor_back_1, R.string.editor_back_02, R.string.editor_forward_02, R.string.editor_forward_1).forEach { assertWhole(text(it), word(text(it))) }
    }

    // ----- Dialogs -----

    @Test fun theQuestionBeforeAMatchLeavesThePhoneOrTwoRalliesMergeCanBeReadToItsEnd() {
        val removal = Triple(text(R.string.remove_from_phone_title), text(R.string.remove_from_phone_body), text(R.string.action_remove_from_phone))
        // The merge that names every effect it has.
        val effects = listOf(text(R.string.merge_body, 2, 3), text(R.string.merge_body_previous_answer, 2), text(R.string.merge_body_reopens, 3))
        val merge = Triple(text(R.string.merge_title), effects.joinToString(" "), text(R.string.merge_confirm))
        listOf(removal, merge).forEach { (title, body, confirm) ->
            on(largest, content = { ConfirmDialog(title, body, confirm, {}, {}) }) {
                assertWhole("the body of '$title'", word(body))
                assertReachesItsEnd("the body of '$title'", word(body))
            }
        }
    }

    @Test fun theQuestionBeforeThePhonesDataGoesCanBeReadToItsEnd() {
        val label = text(R.string.action_delete_from_phone)
        val body = text(R.string.delete_from_phone_body, "deneme")
        listOf(large, largest, narrowLargest).forEach { phone ->
            on(phone, content = { LoginScreen(AccountUi(unconfirmedDeletion = UnconfirmedDeletion("user-1", "deneme")), { _, _ -> }, {}) }) {
                button(label).performScrollTo().performClick()
                compose.waitForIdle()
                assertWhole("the body on $phone", word(body))
                assertReachesItsEnd("the body on $phone", word(body))
            }
        }
    }

    /** The text is taller than the dialog leaves it, and it scrolls by all that does not show. */
    private fun assertReachesItsEnd(what: String, node: SemanticsNodeInteraction) {
        val hidden = layoutOf(node).size.height - node.fetchSemanticsNode().boundsInRoot.height
        assertTrue("$what does not fit, or this test shows nothing", hidden > 1)
        scroll(node.fetchSemanticsNode(), 9_999f)
        assertEquals("$what shows its last line", hidden, node.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value(), 1f)
    }

    // ----- 08: the winner -----

    @Test fun twoTeamsThatDifferInTheirLastLetterReadDifferently() {
        val home = "Karşıyaka Gençlik A"
        val away = "Karşıyaka Gençlik B"
        val card = ReviewCard("c1", "r1", 1, ReviewCard.RALLY_WINNER, "SCORE", 2_000, 9_000, null, listOf(ReviewCard.HOME, ReviewCard.AWAY, ReviewCard.NOT_A_RALLY, ReviewCard.UNSURE), "OPEN", null, 1)
        listOf(smallest, large, largest, narrowLargest, usual.copy(scale = 2f)).forEach { phone ->
            on(phone, content = { ReviewScreen(match(home, away), AnalysisUi("m1", JobLoad.READY, job, ReviewDeck(listOf(card), 0, 1)), false, emptyList(), {}, {}, {}, {}, {}) { ClipPlaceholder() } }) {
                listOf(home, away, text(R.string.review_not_a_rally), text(R.string.review_unsure)).forEach { assertWhole("'$it' on $phone", word(it)) }
            }
        }
    }

    // ----- 08: who scored -----

    private val jerseys = listOf(4 to "Ece", 7 to "Deniz", 9 to "Zeynep Naz", 12 to "", 18 to "Ayşe Karamanoğlu").map { (jersey, name) -> Player("p$jersey", name, jersey) }

    private fun whoScored(roster: List<Player>, job: AnalysisJob = this.job, onAnswer: (String) -> Unit = {}): @Composable () -> Unit = {
        fun card(type: String, answer: String?) = ReviewCard(type, "r1", 1, type, if (type == ReviewCard.RALLY_WINNER) "SCORE" else "DETAIL", 2_000, 9_000, null, listOf(ReviewCard.UNKNOWN_PLAYER), if (answer == null) "OPEN" else "ANSWERED", answer, 1)
        val deck = ReviewDeck(listOf(card(ReviewCard.RALLY_WINNER, ReviewCard.HOME), card(ReviewCard.SCORER, null)), 1, 2)
        ReviewScreen(match(), AnalysisUi("m1", JobLoad.READY, job, deck, cursor = 1), true, roster, onAnswer, {}, {}, {}, {}) { ClipPlaceholder() }
    }

    @Test fun theClipStaysInSightWhileAPersonLooksForThePlayer() {
        listOf(smallest, large, largest, usual, Phone(640, 360, 1f)).forEach { phone ->
            on(phone, content = whoScored(jerseys)) {
                val clip = compose.onNodeWithContentDescription(text(R.string.review_clip_description))
                jerseys.map { if (it.name.isBlank()) text(R.string.review_jersey, it.jersey!!) else text(R.string.review_jersey_named, it.jersey!!, it.name) }.forEach { player ->
                    reach("'$player' on $phone", button(player))
                    assertWhole("'$player' on $phone", word(player))
                }
                reach("the way out on $phone", button(text(R.string.review_unknown_player)))
                clip.assertIsDisplayed()
            }
        }
    }

    /** A job of a real match. The demo's banner takes the first lines of the screen, and a captain at work never sees it. */
    private val real = job.copy(mock = false)

    @Test fun aPhoneOnItsSideShowsTheQuestionWithAnAnswerWithoutScrolling() {
        // Large text on the lowest screen leaves the form about a hundred and fifty points of height, and the question takes half of
        // them. There the first answer shows with its first line, so the person sees that there is one and can tap it.
        listOf(Phone(740, 360, 1f), Phone(568, 320, 1f), Phone(568, 320, 1.5f)).forEach { phone ->
            on(phone, bar = Bar.SIDE, content = whoScored(jerseys, real)) {
                fun whole(what: String, node: SemanticsNode) = assertTrue("$what shows ${node.boundsInRoot.height / density} of ${node.size.height / density} on $phone", node.boundsInRoot.height >= node.size.height - 1)
                whole("the question", word(text(R.string.review_question_scorer)).fetchSemanticsNode())
                val answers = listOf(R.string.review_type_jersey, R.string.review_unknown_player).map { button(text(it)).fetchSemanticsNode() }
                val part = if (phone.scale == 1f) 1f else 0.5f
                assertTrue("an answer shows on $phone", answers.any { it.size.height > 0 && it.boundsInRoot.height >= it.size.height * part - 1 })
                // The number of the rally and the way to its limits are there as well, below the answers.
                val fix = reach("the way to the rally's limits on $phone", button(text(R.string.review_fix_rally)))
                assertTrue(fix.positionInRoot.y > button(text(R.string.review_unknown_player)).fetchSemanticsNode().positionInRoot.y)
            }
        }
    }

    // ----- 08: the end -----

    private fun endCard(rally: Int, type: String, answer: String?) = ReviewCard("$type$rally", "r$rally", rally, type, if (type == ReviewCard.RALLY_WINNER) "SCORE" else "DETAIL", 2_000, 9_000, null, emptyList(), if (answer == null) "OPEN" else "ANSWERED", answer, 1)
    private fun end(vararg cards: ReviewCard): @Composable () -> Unit = {
        val deck = ReviewDeck(cards.toList(), cards.count { !it.open }, cards.size)
        ReviewScreen(match(), AnalysisUi("m1", JobLoad.READY, real, deck, cursor = cards.size), true, emptyList(), {}, {}, {}, {}, {}) { ClipPlaceholder() }
    }

    private val theEnd = end(
        endCard(1, ReviewCard.RALLY_WINNER, ReviewCard.HOME), endCard(1, ReviewCard.TERMINAL_ACTION, ReviewCard.UNSURE),
        endCard(2, ReviewCard.RALLY_WINNER, ReviewCard.AWAY), endCard(2, ReviewCard.TERMINAL_ACTION, "ATTACK"), endCard(2, ReviewCard.SCORER, ReviewCard.UNKNOWN_PLAYER),
        endCard(3, ReviewCard.RALLY_WINNER, ReviewCard.UNSURE), endCard(4, ReviewCard.RALLY_WINNER, null),
    )
    /** Every rally has its winner, and one point has no player. The report sends the person here for that one. */
    private val theDecidedEnd = end(
        endCard(1, ReviewCard.RALLY_WINNER, ReviewCard.HOME), endCard(1, ReviewCard.TERMINAL_ACTION, "OPPONENT_ERROR"),
        endCard(2, ReviewCard.RALLY_WINNER, ReviewCard.AWAY), endCard(2, ReviewCard.TERMINAL_ACTION, "ATTACK"), endCard(2, ReviewCard.SCORER, ReviewCard.UNKNOWN_PLAYER),
    )

    @Test fun theEndOfTheReviewOnAPhoneOnItsSideShowsWhatIsUndecidedAboveItsButtons() {
        val ways = listOf(text(R.string.action_go_to_rally, 3), text(R.string.review_go_open), text(R.string.action_open_report))
        listOf(Phone(740, 360, 1f), Phone(568, 320, 1f)).forEach { phone ->
            on(phone, bar = Bar.SIDE, content = theEnd) {
                compose.onNodeWithText(text(R.string.review_end_open_winners, 1)).assertIsDisplayed()
                // Side by side, so the three ways out take the height of one.
                val tops = ways.map { button(it).fetchSemanticsNode() }.onEach { assertTrue("$it", it.boundsInRoot.height >= it.size.height - 1) }.map { it.positionInRoot.y }
                assertEquals("on $phone", 1, tops.toSet().size)
                listOf(R.string.review_end_unsure_types, R.string.review_end_unknown_players).forEach { reach("'${text(it, 1)}' on $phone", compose.onNodeWithText(text(it, 1))) }
            }
        }
        on(Phone(740, 360, 1f), bar = Bar.SIDE, content = theEnd) {
            val row = compose.onNodeWithText(text(R.string.review_end_open_winners, 1)).fetchSemanticsNode()
            assertTrue("the first row is whole", row.boundsInRoot.height >= row.size.height - 1)
        }
        // Upright the ways out stand one above the other, as on every other screen.
        on(usual, content = theEnd) { assertEquals(3, ways.map { button(it).fetchSemanticsNode().positionInRoot.y }.toSet().size) }
    }

    @Test fun aDecidedReviewOnAPhoneOnItsSideStillShowsWhatIsUnknown() {
        val row = text(R.string.review_end_unknown_players, 1)
        listOf(Phone(740, 360, 1f), Phone(800, 360, 1f), Phone(640, 360, 1f), Phone(568, 320, 1f)).forEach { phone ->
            on(phone, bar = Bar.SIDE, content = theDecidedEnd) {
                listOf(text(R.string.review_empty_title), text(R.string.review_empty_body), row).forEach { words ->
                    val node = word(words).fetchSemanticsNode()
                    assertTrue("'$words' shows ${node.boundsInRoot.height / density} of ${node.size.height / density} dp on $phone", node.size.height > 0 && node.boundsInRoot.height >= node.size.height - 1)
                }
                reach("the way to the rally on $phone", button(text(R.string.action_go_to_rally, 2)))
            }
        }
    }

    @Test fun theEndOfTheReviewInPictures() {
        listOf(
            Triple(Phone(740, 360, 1f), false, "08_dogrulama_sonu_yatay"), Triple(Phone(740, 360, 1f), true, "08_dogrulama_sonu_yatay_koyu"),
            Triple(Phone(568, 320, 1f), false, "kucuk_08_dogrulama_sonu_yatay"), Triple(usual, false, "08_dogrulama_sonu_belirsizler"), Triple(smallest, true, "kucuk_08_dogrulama_sonu_belirsizler_koyu"),
        ).forEach { (phone, dark, name) ->
            on(phone, bar = if (phone.width > phone.height) Bar.SIDE else Bar.BELOW, dark = dark, content = theEnd) { captureScreenRoboImage("build/outputs/roborazzi/$name.png") }
        }
        listOf(
            Triple(Phone(740, 360, 1f), false, "08_dogrulama_sonu_oyuncusuz_yatay"), Triple(Phone(740, 360, 1f), true, "08_dogrulama_sonu_oyuncusuz_yatay_koyu"),
            Triple(Phone(568, 320, 1f), false, "kucuk_08_dogrulama_sonu_oyuncusuz_yatay"), Triple(usual, false, "08_dogrulama_sonu_oyuncusuz"),
        ).forEach { (phone, dark, name) ->
            on(phone, bar = if (phone.width > phone.height) Bar.SIDE else Bar.BELOW, dark = dark, content = theDecidedEnd) { captureScreenRoboImage("build/outputs/roborazzi/$name.png") }
        }
        listOf(Phone(568, 320, 1.5f) to "kucuk_08_dogrulama_oyuncu_buyuk_yazi_yatay", Phone(740, 360, 1f) to "08_dogrulama_oyuncu_yatay").forEach { (phone, name) ->
            on(phone, bar = Bar.SIDE, content = whoScored(jerseys, real)) { captureScreenRoboImage("build/outputs/roborazzi/$name.png") }
        }
    }

    @Test fun aNumberIsTypedAboveTheKeyboardWithTheClipInSight() {
        listOf(smallest, large, largest, usual).forEach { phone ->
            var saved: String? = null
            var keyboard by mutableStateOf(false)
            val screen = whoScored(emptyList()) { saved = it }
            on(phone, content = { DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(if (keyboard) keyboardInsets() else WindowInsetsCompat.CONSUMED)) { screen() } }) {
                // The keyboard comes up after the field, and takes the room the field stands in.
                button(text(R.string.review_type_jersey)).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
                keyboard = true
                compose.waitForIdle()
                val field = compose.onNode(hasSetTextAction())
                // Nobody scrolls here: the field comes into sight by itself when it opens.
                field.fetchSemanticsNode().let { assertTrue("the field shows ${it.boundsInRoot.height / density} dp of ${it.size.height / density} on $phone", it.boundsInRoot.height >= it.size.height - 1) }
                assertTrue("the field ends above the keyboard on $phone", field.fetchSemanticsNode().boundsInRoot.bottom <= px(phone.height - 250) + 1)
                field.performTextInput("23")
                compose.onNodeWithContentDescription(text(R.string.review_clip_description)).assertIsDisplayed()
                reach("the save button on $phone", button(text(R.string.action_save)))
                compose.onNodeWithText(text(R.string.action_save)).performClick()
                assertEquals("JERSEY:23", saved)
            }
        }
    }

    /** The open field in pictures, with a number the roster knows and with one it does not. ScreenshotTest has no keyboard and no taps. */
    @Test fun theFieldForANumberInPictures() {
        listOf(Triple(usual, false, "7") to "08_dogrulama_oyuncu_numara_yaziliyor", Triple(usual, true, "7") to "08_dogrulama_oyuncu_numara_yaziliyor_koyu", Triple(smallest, false, "31") to "kucuk_08_dogrulama_oyuncu_numara_yaziliyor", Triple(smallest, true, "31") to "kucuk_08_dogrulama_oyuncu_numara_yaziliyor_koyu").forEach { (state, name) ->
            val (phone, dark, typed) = state
            on(phone, keyboard = true, dark = dark, content = whoScored(jerseys)) {
                button(text(R.string.review_type_jersey)).performSemanticsAction(SemanticsActions.OnClick)
                compose.waitForIdle()
                compose.onNode(hasSetTextAction()).performTextInput(typed)
                compose.waitForIdle()
                captureScreenRoboImage("build/outputs/roborazzi/$name.png")
            }
        }
    }

    // ----- 09 and 10: the report -----

    private val stats = TeamStats(StatValue(9, "PARTIAL"), StatValue(4, "PARTIAL"), StatValue(1, "PARTIAL"), StatValue(1, "PARTIAL"), StatValue(null, "UNKNOWN"))
    private val report = MatchReport(
        "j1", "demo", "MOCK", mock = true, verificationStatus = "PARTIALLY_VERIFIED", ralliesProposed = 18, ralliesVerified = 13, ralliesRejected = 1, ralliesUnresolved = 1, ralliesOpen = 3,
        scoreStatus = "PARTIAL", matches = listOf(part(SetScore(1, 7, 6, false))), scoreStoppedAtRally = 14, ralliesMayBeMissing = true, home = stats, away = stats,
        players = listOf(PlayerLine(true, 7, 6, 5, 1, 0)), unattributedHome = 1, unattributedAway = 2, coverage = listOf(Coverage("RALLY_WINNER", 18, 13)), rules = MatchRules.FIVB, corrections = 0, ralliesUserCreated = 0,
    )

    /** Two teams of one club, which differ in their last letter, and the parts of the app that put numbers under their names. */
    private val clubA = "Karşıyaka Gençlik A"
    private val clubB = "Karşıyaka Gençlik B"
    private val namePhones = listOf(smallest, large, largest, narrowLargest, usual, usual.copy(scale = 1.5f))

    private fun assertBothNamesReadable(phone: Phone, times: Int) = listOf(clubA, clubB).forEach { name ->
        val nodes = compose.onAllNodes(hasText(name), useUnmergedTree = true)
        assertEquals("'$name' on $phone", times, nodes.fetchSemanticsNodes().size)
        (0 until times).forEach { assertReadable("'$name' ($it) on $phone", nodes[it]) }
    }

    @Test fun theReportShowsBothNamesWholeAboveTheScoreAndAboveTheStatistics() {
        namePhones.forEach { phone ->
            on(phone, content = { ReportScreen(match(clubA, clubB), ReportLoad.READY, report, {}, {}, {}, {}, {}) }) {
                assertBothNamesReadable(phone, times = 2)
                val (left, right) = listOf(clubA, clubB).map { name -> compose.onAllNodes(hasText(name), useUnmergedTree = true).fetchSemanticsNodes().map { it.positionInRoot } }
                left.zip(right).forEach { (home, away) -> assertTrue("home is on the left or on top on $phone", home.y < away.y || (home.y == away.y && home.x < away.x)) }
            }
        }
    }

    @Test fun theQuestionThatConfirmsTheScoresShowsBothNamesWhole() {
        val sets = listOf(part(SetScore(1, 25, 21, true), SetScore(2, 3, 1, false)))
        namePhones.forEach { phone ->
            on(phone, content = { ScoreCheckDialog(match(clubA, clubB), sets, MatchRules.FIVB, {}, {}, {}) }) {
                assertBothNamesReadable(phone, times = 1)
                listOf(text(R.string.score_check_set, 1), text(R.string.score_check_set_open, 2)).forEach { assertReadable("'$it' on $phone", word(it)) }
                reach("the open set on $phone", word(text(R.string.score_check_set_open, 2)))
            }
        }
    }

    @Test fun theChoiceOfTheTeamShowsBothNamesWhole() {
        namePhones.forEach { phone ->
            on(phone, content = { PlayersScreen(match(clubA, clubB), report, emptyList(), emptyList()) {} }) { assertBothNamesReadable(phone, times = 1) }
        }
        // One long word finds no room in half the width of a small phone: the two choices stand one below the other there.
        val names = listOf("Büyükçekmecespor A", "Büyükçekmecespor B")
        namePhones.forEach { phone ->
            on(phone, content = { PlayersScreen(match(names[0], names[1]), report, emptyList(), emptyList()) {} }) { names.forEach { assertReadable("'$it' on $phone", word(it)) } }
        }
    }

    @Test fun theActionsOfARecordingCanBeReadWithTheLargestText() {
        val free = RecordingFile("kayit-1796000000000.mp4", "/files/recordings/kayit-1.mp4", 3_110_000_000, 1_796_000_000_000)
        val state = AppUiState(recordings = listOf(free), recordingLengths = mapOf(free.path to 5_400_000L))
        listOf(smallest, large, largest).forEach { phone ->
            var copy by mutableStateOf<RecordingCopy?>(null)
            on(phone, content = { ProfileScreen(state.copy(recordingCopy = copy), "0.10.2", {}, {}, {}, { true }) }) {
                listOf(R.string.action_use_recording, R.string.action_save_copy).forEach { action ->
                    reach("the button on $phone", button(text(action)))
                    assertReadable("${text(action)} on $phone", word(text(action)))
                }
                copy = RecordingCopy(free.name, free.sizeBytes, free.sizeBytes / 2)
                compose.waitForIdle()
                assertReadable("the progress on $phone", word(text(R.string.copy_running, 50)))
                reach("the stop on $phone", button(text(R.string.action_stop_copy)))
            }
        }
    }

    @Test fun theCardOfAnUnfinishedSetupKeepsBothActionsWhole() {
        listOf(smallest, large, largest).forEach { phone ->
            on(phone, content = { HomeScreen(AppUiState(draft = Draft(homeTeam = "Kuzey Gençlik", awayTeam = "Güney Voleybol")), {}, {}, {}, {}, {}) }) {
                reach("the deletion on $phone", button(text(R.string.action_discard_draft)))
                assertReadable("the way back on $phone", word(text(R.string.home_draft_action)))
                assertReadable("the deletion on $phone", word(text(R.string.action_discard_draft)))
            }
        }
    }

    @Test fun theReportSaysThatTheScoreIsPartialWithLargeText() {
        listOf(large, largest, narrowLargest).forEach { phone ->
            on(phone, content = { ReportScreen(match(), ReportLoad.READY, report, {}, {}, {}, {}, {}) }) {
                listOf(R.string.report_verification_partial, R.string.report_score_partial).map { text(it) }.forEach { chip ->
                    reach("'$chip' on $phone", word(chip))
                    assertWhole("'$chip' on $phone", word(chip))
                }
            }
        }
    }

    @Test fun theColumnsOfThePlayerTableKeepTheirNamesWithTheLargestText() {
        listOf(largest, narrowLargest).forEach { phone ->
            on(phone, content = { PlayersScreen(match(), report, emptyList(), emptyList()) {} }) {
                listOf(R.string.players_col_attack, R.string.players_col_block, R.string.players_col_serve, R.string.players_col_dig, R.string.players_col_points).map { text(it) }.forEach { column ->
                    assertWhole("'$column' on $phone", compose.onAllNodes(hasText(column), useUnmergedTree = true).onFirst())
                }
            }
        }
    }

    // ----- The account screens -----

    @Test fun aMoveThatWasNotSavedLeavesTheQuestionItsRoom() {
        val question = LegacyQuestion(List(8) { "Hazırlık Maçı $it" }, teams = 2, recordings = 3, draft = true)
        var failed by mutableStateOf(false)
        listOf(large, largest).forEach { phone ->
            failed = false
            on(phone, content = { LegacyScreen(question, saveFailed = failed, moving = false) {} }) {
                val note = word(text(R.string.legacy_keep_note))
                val room = roomAround(note)
                note.performScrollTo()
                failed = true
                compose.waitForIdle()
                assertEquals("the room for the question on $phone", room, roomAround(note), 1f)
                val line = word(text(R.string.store_save_failed)).fetchSemanticsNode()
                assertTrue("the failure starts on the screen, $phone", line.boundsInRoot.height > 0 && line.boundsInRoot.top >= line.positionInRoot.y - 1)
            }
        }
    }

    @Test fun onASmallPhoneTheKeyboardLeavesTheFieldsTheRoomOfTheSecondButton() {
        val login: @Composable () -> Unit = { LoginScreen(AccountUi(), { _, _ -> }, {}) }
        val register: @Composable () -> Unit = { RegisterScreen(AccountUi(), { _, _, _, _ -> }, {}, {}) }
        listOf(Triple(login, R.string.action_login, R.string.action_create_account), Triple(register, R.string.action_create_account, R.string.action_have_account)).forEach { (screen, first, second) ->
            val field = hasSetTextAction() and hasText(text(R.string.field_password))
            listOf(smallest, largest).forEach { phone ->
                on(phone, keyboard = true, content = screen) {
                    val room = roomAround(compose.onNode(field))
                    assertTrue("the form of ${text(first)} on $phone keeps $room dp", room >= 150)
                    reach("${text(first)} on $phone", button(text(first)))
                }
                // Without a keyboard both ways on are there.
                on(phone, content = screen) { listOf(first, second).forEach { reach("${text(it)} on $phone", button(text(it))) } }
            }
            // A phone with room for both keeps both, so nothing moves while the user types.
            on(usual, keyboard = true, content = screen) { listOf(first, second).forEach { reach("${text(it)} on $usual", button(text(it))) } }
        }
    }

    // ----- 19: marking rallies while watching -----

    private val listed = Marking(jobId = "j1", listVersion = 4, durationMs = 5_400_000, listed = listOf(Span(20_000, 32_000), Span(50_000, 62_000)))
    private fun marking(match: MatchRecord, marking: Marking, atMs: Long, plays: Boolean = false): @Composable () -> Unit = {
        val control = remember { FakeControl(atMs) { Box(Modifier.fillMaxSize().testTag("picture")) }.also { it.playing = plays } }
        MarkRalliesScreen(match, marking, quiet, control.video, onMark = { it(marking) }, onOpenList = {}, onBack = {})
    }
    /** What of a node shows without scrolling, in dp. */
    private fun shows(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot.height / density
    private fun tall(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().size.height / density

    /** A person watches the picture and taps two buttons per rally. Both, the picture and the line that says what a tap did stand there at once. */
    @Test fun theMarkingScreenShowsThePictureAndTheTapsOfARallyTogether() {
        val club = match("Karşıyaka Belediyesi Voleybol", "Karşıyaka Belediyesi Gençlik")
        val open = listed.copy(openServeMs = 80_000)
        listOf(
            Triple(usual, match(), Bar.BELOW), Triple(usual.copy(scale = 1.5f), match(), Bar.BELOW), Triple(Phone(360, 640, 1f), match(), Bar.BELOW),
            Triple(smallest, match(), Bar.BELOW), Triple(large, match(), Bar.BELOW), Triple(large, club, Bar.BELOW),
            Triple(Phone(891, 411, 1f), match(), Bar.SIDE), Triple(Phone(568, 320, 1f), match(), Bar.SIDE), Triple(Phone(568, 320, 1.5f), match(), Bar.SIDE),
        ).forEach { (phone, match, bar) ->
            // While the match plays the line says that the rally has begun, and after a return that it is still open.
            listOf(Triple(false, true, R.string.mark_open_rally), Triple(true, true, R.string.mark_open_rally), Triple(false, false, R.string.mark_still_open)).forEach { (dark, plays, says) ->
                on(phone, bar = bar, dark = dark, content = marking(match, open, 88_000, plays)) {
                    val picture = compose.onNodeWithTag("picture")
                    assertEquals("the whole picture on $phone", tall(picture), shows(picture), 1f)
                    // Before the match plays the person reads. The words may take more of a low screen for that long.
                    assertTrue("the picture on $phone is ${tall(picture)} dp high", tall(picture) >= if (plays) 130 else 100)
                    val both = listOf(match.homeTeam, match.awayTeam)
                    (both + text(R.string.mark_serve)).forEach { label ->
                        val button = button(label)
                        assertReadable("'$label' on $phone", word(label))
                        assertEquals("the whole button '$label' on $phone", tall(button), shows(button), 1f)
                        assertTrue("'$label' on $phone is ${tall(button)} dp high", tall(button) >= 56)
                    }
                    val (home, away) = both.map { button(it).fetchSemanticsNode().positionInRoot }
                    assertTrue("home is on the left or on top on $phone", home.y < away.y || (home.y == away.y && home.x < away.x))
                    val line = word(text(says, 3))
                    // Two long names one below the other take the room of the lines on the smallest phone. The border of the picture says it there.
                    if (match != club) assertEquals("the line about the tap on $phone", tall(line), shows(line), 1f)
                }
            }
        }
    }

    /** Every button and every word of every state can be reached, also with the largest text the phone offers. */
    @Test fun everythingOfTheMarkingScreenCanBeReached() {
        val refused = listed.copy(marks = listOf(RallyMark(55_000, 70_000, ReviewCard.HOME, asked = true, refused = "RALLY_OVERLAP"), RallyMark(100_000, 109_000, ReviewCard.AWAY, held = true)))
        val clash = listed.copy(openServeMs = 40_000)
        val rare = mapOf(refused to listOf(R.string.mark_undo, R.string.mark_change_winner), clash to listOf(R.string.mark_drop_serve, R.string.mark_winner_later))
        listOf(smallest, large, largest, narrowLargest, usual, usual.copy(scale = 2f), Phone(568, 320, 1f), Phone(568, 320, 1.5f), Phone(568, 320, 2f)).forEach { phone ->
            listOf(refused to 110_000L, clash to 50_000L).forEach { (state, atMs) ->
                on(phone, bar = if (phone.width > phone.height) Bar.SIDE else Bar.BELOW, content = marking(match(), state, atMs)) {
                    (rare.getValue(state) + listOf(R.string.mark_back_10, R.string.mark_back_3, R.string.mark_forward_10, R.string.mark_forward_60, R.string.editor_fast, R.string.report_open_rallies)).forEach { id ->
                        reach("'${text(id)}' on $phone", button(text(id)))
                        assertReadable("'${text(id)}' on $phone", word(text(id)))
                    }
                    if (state == refused) {
                        listOf(R.string.mark_refused_go, R.string.mark_refused_delete).forEach { reach("'${text(it)}' on $phone", button(text(it))) }
                        assertReadable("why the server refused, on $phone", word(text(R.string.mark_refused_overlap, "00:55", "01:10", 2)))
                    } else {
                        assertReadable("the help on $phone", word(text(R.string.mark_clash_help, text(R.string.mark_drop_serve))))
                    }
                }
            }
        }
    }

    /** What a person hears about says it stands: the way in, and the list a person starts from nothing, on the smallest phone. */
    @Test fun theWaysToTheMarkingScreenCanBeReadWithLargeText() {
        val failed = AnalysisJob("j1", "v1", AnalysisSummary.FAILED, null, null, null, "motion-baseline", "REAL", false, "NO_RALLIES_FOUND", 0, 0, 0, proposed = null, canAddRallies = true)
        val waits = match().copy(check = VideoCheck("v1", VideoCheck.READY, null, 1920, 1080, 30.0, 60_000, "h264", emptyList()), marking = listed.copy(marks = listOf(RallyMark(100_000, 109_000, ReviewCard.AWAY))))
        val empty = AnalysisUi("m1", JobLoad.READY, failed, rallies = rallies.copy(rallies = emptyList(), version = 0), ralliesLoad = RalliesLoad.READY)
        listOf(smallest, large, largest).forEach { phone ->
            on(phone, content = { StatusScreen(waits, null, AnalysisUi("m1", JobLoad.READY, failed), null, {}, {}, {}, {}, {}, {}, {}, onMark = {}) }) {
                listOf(R.string.mark_resume, R.string.action_retry).forEach { reach("'${text(it)}' on $phone", button(text(it))) }
                assertReadable("what waits, on $phone", word(text(R.string.mark_waiting_list, 1)))
            }
            on(phone, content = { RalliesScreen(match(), empty, {}, {}, {}, {}, {}, {}, onMark = {}) }) { reach("the way out of an empty list on $phone", button(text(R.string.mark_open))) }
        }
    }

    private val six = List(6) { Span(100_000L * it + 20_000, 100_000L * it + 32_000) }
    private val whole = Marking(jobId = "j1", listVersion = 12, durationMs = 900_000, listed = six)

    /** The marking screen with its picture at [atMs]. A picture that [plays] is one the person has started. */
    @Composable
    private fun Marks(marking: Marking, atMs: Long, plays: Boolean = true, ended: Boolean = false, fromServer: Boolean = false) {
        val control = remember { FakeControl(atMs) { Box(Modifier.fillMaxSize().testTag("picture")) }.also { it.playing = plays; it.ended = ended } }
        MarkRalliesScreen(match().copy(homeTeam = "Kuzey", awayTeam = "Güney"), marking, quiet, control.video, onMark = { it(marking) }, onOpenList = {}, onBack = {}, fromServer = fromServer)
    }

    /** The person looks at the match and finds these two buttons by their place. */
    @Test fun theRareButtonsOfTheMarkingScreenStayWhereTheyAre() {
        val between = whole.copy(listed = six.dropLast(1), marks = listOf(RallyMark(six.last().startMs, six.last().endMs, "AWAY", held = true)))
        val states: Map<String, @Composable () -> Unit> = mapOf(
            "first" to { Marks(whole.copy(listed = emptyList()), 5_000) },
            "between" to { Marks(between, 540_000) },
            "near" to { Marks(whole, 115_000) },
            "inside" to { Marks(whole, 125_000) },
            "open" to { Marks(whole.copy(openServeMs = 640_000), 645_000) },
            "long" to { Marks(whole.copy(openServeMs = 640_000), 705_000) },
            "before the serve" to { Marks(whole.copy(openServeMs = 640_000), 636_000) },
            "clash" to { Marks(whole.copy(openServeMs = 410_000), 420_000, plays = false) },
            "ended" to { Marks(whole, 900_000, plays = false, ended = true) },
            "no rally" to { Marks(whole.copy(listed = six.map { it.copy(rejected = true) }), 125_000) },
        )
        listOf(smallest, Phone(360, 640, 1f), usual).forEach { phone ->
            val tops = states.mapValues { (_, screen) ->
                var top = 0f
                on(phone, content = screen) {
                    top = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().single { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text(R.string.mark_undo) || it.text == text(R.string.mark_drop_serve) } == true ||
                            node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.endsWith("geri al") } == true
                    }.positionInRoot.y / density - compose.onNodeWithTag("picture").fetchSemanticsNode().positionInRoot.y / density
                }
                top
            }
            assertEquals("$phone: $tops", 1, tops.values.toSet().size)
        }
    }

    /**
     * With large text on a small phone the steps take several rows, and the last one pushes the rare buttons off the first screen.
     * While a line of the screen sends the person to "Servisi Sil", that button stands before the last row.
     */
    @Test fun theButtonThatALineNamesStandsBeforeTheLastRowOfSteps() {
        val clash = whole.copy(openServeMs = 410_000)
        val open = whole.copy(openServeMs = 640_000)
        val side = Phone(568, 320, 1.5f)
        fun top(label: Int) = button(text(label)).fetchSemanticsNode().positionInRoot.y / density
        val order = { top(R.string.mark_drop_serve) < top(R.string.mark_forward_10) }
        listOf(side, side.copy(scale = 1f), large).forEach { phone ->
            on(phone, content = { Marks(clash, 420_000, plays = false) }) { assertTrue("a rally in the way on $phone", order()) }
            on(phone, content = { Marks(open, 645_000, plays = false) }) { assertTrue("a rally that is still open on $phone", order()) }
            // In a rally that the person watches no line names the button, and the steps ahead are on.
            on(phone, content = { Marks(open, 645_000) }) { assertFalse("an open rally on $phone", order()) }
        }
        // The bars of the system leave the steps three rows there. A rally in the way leaves only the steps back on, so the button follows them.
        // The match has run into a rally or to its end, and no return to an open rally brought the button there.
        on(side, content = { Marks(clash, 420_000) }) { assertTrue("a rally in the way of a match that played", order()) }
        on(side, content = { Marks(whole.copy(openServeMs = 525_000), 900_000, ended = true) }) { assertTrue("the end, and a serve inside a rally", order()) }
        on(side, content = { Marks(open, 900_000, ended = true) }) { assertFalse("the end asks for the winner", order()) }
        // One row of steps pushes nothing away, so nothing moves.
        on(Phone(891, 411, 1f), content = { Marks(open, 645_000, plays = false) }) {
            assertTrue("one row", top(R.string.mark_drop_serve) > top(R.string.mark_forward_10))
        }
        listOf(null, Bar.SIDE).forEach { bar ->
            on(side, bar = bar, content = { Marks(clash, 420_000, plays = false) }) {
                assertEquals("'${text(R.string.mark_drop_serve)}' without a scroll, bar $bar", 1f, word(text(R.string.mark_drop_serve)).let { shows(it) / tall(it) }, 0.05f)
            }
            // After a return the line asks for the video first, and its button is on.
            on(side, bar = bar, content = { Marks(open, 645_000, plays = false) }) {
                val play = compose.onNodeWithContentDescription(text(R.string.editor_play)).fetchSemanticsNode().positionInRoot.y / density
                assertTrue("the video before the serve, bar $bar", play < top(R.string.mark_drop_serve) && order())
            }
        }
    }

    /** The match runs into a rally and the rare buttons come up where a step was. The finger that is on its way to the step loses no serve. */
    @Test fun aTapThatWasMeantForAStepDropsNoServe() {
        var marking by mutableStateOf(whole.copy(openServeMs = 410_000))
        val control = FakeControl(415_000).also { it.playing = true }
        val drop = { button(text(R.string.mark_drop_serve)).performClick() }
        on(Phone(568, 320, 1.5f), content = {
            MarkRalliesScreen(match(), marking, quiet, control.video, onMark = { tap -> tap(marking)?.also { marking = it } }, onOpenList = {}, onBack = {})
        }) {
            compose.mainClock.autoAdvance = false
            val step = button(text(R.string.mark_forward_10)).fetchSemanticsNode().id
            control.positionMs = 420_000
            compose.mainClock.advanceTimeBy(100)
            drop()
            compose.mainClock.advanceTimeBy(100)
            compose.mainClock.advanceTimeBy(1_000)
            drop()
            compose.mainClock.advanceTimeBy(100)
            assertEquals("a thumb that taps the step once a second", 410_000L, marking.openServeMs)
            assertEquals("the focus of a screen reader goes with the step", step, button(text(R.string.mark_forward_10)).fetchSemanticsNode().id)
            compose.mainClock.advanceTimeBy(500)
            drop()
            assertEquals("whoever has read the line", null, marking.openServeMs)
            // The second half of a double tap still meets the same two buttons, which rest.
            compose.mainClock.advanceTimeBy(100)
            fun top(label: Int) = button(text(label)).fetchSemanticsNode().positionInRoot.y
            assertTrue(top(R.string.mark_undo) < top(R.string.mark_forward_10))
            compose.mainClock.advanceTimeBy(700)
            assertTrue(top(R.string.mark_undo) > top(R.string.mark_forward_10))
            compose.mainClock.autoAdvance = true
        }
    }

    /** The buttons have moved and rest, and the phone turns before that time is over. Upright they stand elsewhere, and they take the tap the line asks for. */
    @Test fun aPhoneThatTurnsWhileTheButtonsRestStillTakesTheTap() {
        listOf(Phone(568, 320, 1f), Phone(640, 360, 1.3f)).forEach { side ->
            var phone by mutableStateOf(side)
            var marking by mutableStateOf(whole.copy(openServeMs = 410_000))
            val control = FakeControl(415_000).also { it.playing = true }
            on(Phone(911, 911, 1f), content = {
                val turned = Configuration(LocalConfiguration.current).also { it.screenWidthDp = phone.width; it.screenHeightDp = phone.height; it.fontScale = phone.scale }
                CompositionLocalProvider(LocalConfiguration provides turned, LocalDensity provides Density(LocalDensity.current.density, phone.scale)) {
                    Box(Modifier.requiredSize(phone.width.dp, phone.height.dp)) {
                        MarkRalliesScreen(match(), marking, quiet, control.video, onMark = { tap -> tap(marking)?.also { marking = it } }, onOpenList = {}, onBack = {})
                    }
                }
            }) {
                fun top(label: Int) = button(text(label)).fetchSemanticsNode().positionInRoot.y
                compose.mainClock.autoAdvance = false
                control.positionMs = 420_000
                // Frame by frame, as on a phone: one long step would let the rest of the buttons end before the screen has turned.
                fun pass(ms: Int) = repeat(ms / 50) { compose.mainClock.advanceTimeBy(50); compose.onAllNodes(hasClickAction()).fetchSemanticsNodes() }
                pass(700)
                assertTrue("the buttons have moved on $side", top(R.string.mark_drop_serve) < top(R.string.mark_forward_10))
                phone = Phone(side.height, side.width, side.scale)
                pass(3_000)
                compose.mainClock.autoAdvance = true
                compose.waitForIdle()
                button(text(R.string.mark_drop_serve)).performScrollTo().performClick()
                compose.waitForIdle()
                assertEquals("'${text(R.string.mark_drop_serve)}' after a turn of $side", null, marking.openServeMs)
            }
        }
    }

    /** The order that a return brought stays for that rally. A swap at the first step would put "Servisi Sil" under the thumb that steps on. */
    @Test fun theButtonsOfARallyThatIsStillOpenStayWhereTheyAreUntilItIsFinished() {
        var marking by mutableStateOf(whole.copy(openServeMs = 640_000))
        val control = FakeControl(645_000)
        on(Phone(568, 320, 1.5f), content = {
            MarkRalliesScreen(match(), marking, quiet, control.video, onMark = { tap -> tap(marking)?.also { marking = it } }, onOpenList = {}, onBack = {})
        }) {
            fun top(label: Int) = button(text(label)).fetchSemanticsNode().positionInRoot.y
            button(text(R.string.mark_forward_10)).performScrollTo().performClick()
            assertEquals(655_000L, control.positionMs)
            compose.waitForIdle()
            assertTrue(top(R.string.mark_drop_serve) < top(R.string.mark_forward_10))
            button(match().homeTeam).performScrollTo().performClick()
            assertEquals(null, marking.openServeMs)
            // The time of a second tap has to pass first.
            compose.waitUntil(3_000) { top(R.string.mark_undo) > top(R.string.mark_forward_10) }
        }
    }

    /** The download is mobile data. Whoever can press Oynat has its size before their eyes. */
    @Test fun theSizeOfTheVideoStandsOnTheSmallestScreensWithLargeText() {
        val size = text(R.string.mark_no_copy_size, formatBytesInText(1_000))
        listOf(large, Phone(568, 320, 1.5f), smallest, Phone(568, 320, 1f)).forEach { phone ->
            on(phone, content = { Marks(whole, 0, plays = false, fromServer = true) }) {
                val line = word(size)
                assertReadable("the size on $phone", line)
                assertEquals("the size on $phone, without a scroll", tall(line), shows(line), 1f)
                compose.onNodeWithContentDescription(text(R.string.editor_play)).assertIsDisplayed()
            }
        }
    }

    /** "-10" at the end of one line and "sn" at the start of the next is no label. */
    @Test fun aStepIsOneWordOnEveryPhone() {
        listOf(smallest, large, largest, Phone(568, 320, 1.5f), usual).forEach { phone ->
            on(phone, content = { Marks(whole, 125_000) }) {
                listOf(R.string.mark_back_10, R.string.mark_back_3, R.string.mark_forward_10, R.string.mark_forward_60).forEach { label ->
                    // The rows leave room for the label at these sizes. At any other size the space in it is one that no line ends at.
                    assertFalse(text(label), ' ' in text(label))
                    val step = word(text(label))
                    reach("${text(label)} on $phone", step)
                    assertEquals("${text(label)} on $phone", 1, layoutOf(step).lineCount)
                }
            }
        }
    }
}
