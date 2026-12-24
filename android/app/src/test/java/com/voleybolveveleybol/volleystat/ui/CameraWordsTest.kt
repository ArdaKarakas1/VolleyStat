package com.voleybolveveleybol.volleystat.ui

import androidx.compose.ui.unit.dp
import com.voleybolveveleybol.volleystat.R
import com.voleybolveveleybol.volleystat.model.RecordingRoom
import com.voleybolveveleybol.volleystat.model.RoomLimit
import com.voleybolveveleybol.volleystat.ui.screens.CameraWord
import com.voleybolveveleybol.volleystat.ui.screens.CameraWords
import com.voleybolveveleybol.volleystat.ui.screens.RecordUi
import com.voleybolveveleybol.volleystat.ui.screens.cameraWords
import com.voleybolveveleybol.volleystat.ui.screens.lowScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the camera screen says over the picture, and what it leaves out. */
class CameraWordsTest {
    private val whole = RecordingRoom(107, RoomLimit.SIZE, short = false)
    private fun space(minutes: Int, short: Boolean = true) = RecordingRoom(minutes, RoomLimit.SPACE, short)
    private fun size(minutes: Int) = RecordingRoom(minutes, RoomLimit.SIZE, short = true)
    private fun words(ui: RecordUi, upright: Boolean = false, noWideClosed: Boolean = false) = cameraWords(ui, upright, noWideClosed)
    private fun CameraWords.texts() = listOf(warning?.text, line?.text)

    @Test fun beforeARecordingTheMinutesComeAlone() {
        assertEquals(listOf(null, R.string.record_room_size), words(RecordUi(room = whole)).texts())
        assertEquals(105, words(RecordUi(room = whole)).line!!.minutes)
        assertEquals(listOf(null, R.string.record_room_space), words(RecordUi(room = space(98, short = false))).texts())
        assertEquals(listOf(null, null), words(RecordUi()).texts())
    }

    @Test fun aPhoneWithTooLittleSpaceIsAWarning() {
        assertEquals(listOf(R.string.record_room_short, null), words(RecordUi(room = space(43))).texts())
        assertEquals(listOf(R.string.record_room_none, null), words(RecordUi(room = space(0))).texts())
        // A limit of the server that is close is no fault of the phone: nobody can make room for it.
        assertEquals(listOf(null, R.string.record_room_size), words(RecordUi(room = size(60))).texts())
    }

    /** One warning at a time: what stops the picture comes first, and the minutes stay as a plain line. */
    @Test fun oneWarningStandsAtATime() {
        val low = RecordUi(room = space(43), smallestZoom = 1f)
        assertEquals(listOf(R.string.record_no_camera, null), words(low.copy(cameraUnavailable = true, failed = true), upright = true).texts())
        assertEquals(listOf(R.string.record_error, R.string.record_room_short), words(low.copy(failed = true), upright = true).texts())
        assertEquals(listOf(R.string.record_rotate, R.string.record_room_short), words(low, upright = true).texts())
        assertEquals("a recording keeps the way it started", listOf(R.string.record_left_space, null), words(low.copy(recording = true), upright = true).texts())
    }

    /** The card about the lens waits until the phone lies on its side, and it goes when the person closes it. */
    @Test fun theMissingWideLensIsNamedOnceTheRestIsRight() {
        val narrow = RecordUi(room = whole, smallestZoom = 1f)
        assertTrue(words(narrow).noWide)
        assertTrue("beside a warning about the space", words(narrow.copy(room = space(43))).noWide)
        listOf(
            "held upright" to words(narrow, upright = true), "stopped by itself" to words(narrow.copy(failed = true)), "no camera" to words(narrow.copy(cameraUnavailable = true)),
            "closed" to words(narrow, noWideClosed = true), "recording" to words(narrow.copy(recording = true)),
            "a wide lens" to words(narrow.copy(smallestZoom = 0.6f)), "no camera yet" to words(narrow.copy(smallestZoom = null)),
        ).forEach { (state, said) -> assertEquals(state, false, said.noWide) }
    }

    /** A second box would be cut off there. The card about the lens can be closed and the hint goes with a turn of the phone, so each leaves room for the next. */
    @Test fun aLowScreenShowsOneBoxAtATime() {
        fun low(ui: RecordUi, upright: Boolean = false, noWideClosed: Boolean = false) = cameraWords(ui, upright, noWideClosed, low = true)
        val narrow = RecordUi(room = whole, smallestZoom = 1f)
        val minutes = CameraWords(line = CameraWord(R.string.record_room_size, 105, spoken = R.string.record_little_left))
        assertEquals("the card comes before the minutes", CameraWords(noWide = true), low(narrow))
        assertEquals("the person has closed it", minutes, low(narrow, noWideClosed = true))
        assertEquals("a wide lens needs no card", minutes, low(narrow.copy(smallestZoom = 0.6f)))
        val full = narrow.copy(room = space(43))
        assertEquals("the card waits for the warning", listOf(R.string.record_room_short, null, false), low(full).run { texts() + noWide })
        assertEquals("the hint stands alone", listOf(R.string.record_rotate, null, false), low(full, upright = true).run { texts() + noWide })
        // The space can be the reason why the camera stopped, so the two stay together and scroll.
        listOf(full.copy(failed = true), full.copy(cameraUnavailable = true), full.copy(recording = true), narrow.copy(recording = true)).forEach {
            assertEquals("$it", words(it), low(it))
        }
    }

    @Test fun aScreenIsLowWhenTwoBoxesDoNotFitAboveTheNearHalfOfTheCourt() {
        listOf(568 to 320, 520 to 320, 880 to 320, 592 to 360, 600 to 375).forEach { (width, height) -> assertTrue("$width x $height", lowScreen(width.dp, height.dp)) }
        listOf(640 to 360, 732 to 360, 800 to 360, 683 to 411, 891 to 411, 320 to 568, 411 to 891).forEach { (width, height) -> assertFalse("$width x $height", lowScreen(width.dp, height.dp)) }
    }

    /** What ends a recording is named while there is no number yet. */
    @Test fun aRecordingThatHasJustBegunNamesWhatWouldEndIt() =
        assertEquals(listOf(null, R.string.record_keep_open), words(RecordUi(recording = true)).texts())

    @Test fun aRunningRecordingCountsDown() {
        fun running(room: RecordingRoom) = words(RecordUi(recording = true, room = room)).texts()
        assertEquals(listOf(null, R.string.record_left), running(whole))
        assertEquals(listOf(R.string.record_left_size, null), running(size(17)))
        assertEquals(listOf(R.string.record_left_space, null), running(space(17)))
        assertEquals(listOf(R.string.record_ending_size, null), running(size(0)))
        assertEquals(listOf(R.string.record_ending_space, null), running(space(0)))
    }

    /** In a pause nothing is written: the end comes no closer, and the advice to pause has been followed. */
    @Test fun aPauseNamesWhatIsLeftForTheTimeAfterIt() {
        fun paused(room: RecordingRoom) = words(RecordUi(recording = true, paused = true, room = room))
        listOf(space(17), size(17)).forEach {
            assertEquals(listOf(R.string.record_paused_left, null), paused(it).texts())
            assertEquals(17, paused(it).warning!!.minutes)
        }
        listOf(space(0), size(0)).forEach { assertEquals(listOf(R.string.record_paused_ending, null), paused(it).texts()) }
        assertEquals(listOf(null, R.string.record_paused_left), paused(whole).texts())
    }

    /** The number on the screen changes every minute near the end. The words a screen reader gets by itself hold no number. */
    @Test fun theSpokenWarningHoldsNoNumber() {
        fun spoken(minutes: Int, paused: Boolean = false) = words(RecordUi(recording = true, paused = paused, room = size(minutes))).warning!!.spoken
        assertEquals(setOf(R.string.record_little_left), (1..17).map { spoken(it) }.toSet() + spoken(17, paused = true))
        assertEquals("the end is another message", R.string.record_ending_size, spoken(0))
        assertNull(words(RecordUi(recording = true, room = whole)).warning)
    }
}
