package com.voleybolveveleybol.volleystat.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The minutes a recording still has. Every number here is arithmetic: nobody has measured a real recording. */
class RecordingRoomTest {
    private val gigabyte = 1_000_000_000L
    /** Bytes per millisecond. */
    private fun mbit(rate: Double) = rate * 1_000_000 / 8 / 1000

    /** A recorder that reports every half second of recorded time and writes at [rate] megabits per second from [from] on. */
    private fun RecordingMeter.run(rate: Double, seconds: Int, from: RecordingMeter.Mark = latest): RecordingMeter =
        (1..seconds * 2).fold(this) { meter, half -> meter.read(from.recordedMs + half * 500L, from.bytes + (half * 500L * mbit(rate)).toLong()) }

    @Test fun theLimitLeavesAFileTheServerTakes() {
        assertTrue(MAX_RECORDING_BYTES < MAX_VIDEO_BYTES)
        assertTrue("the recorder ends below the limit it gets", stopBytes(MAX_RECORDING_BYTES) < MAX_RECORDING_BYTES)
        // Android 10 and older end an MP4 by themselves at 95 percent of 4 GiB. The recorder has to come first and say why.
        assertTrue(stopBytes(MAX_RECORDING_BYTES) < (4_294_967_295 * 0.95).toLong())
    }

    @Test fun beforeARecordingTheTargetRateCounts() {
        // 40 GB hold more than one file may.
        assertEquals(RecordingRoom(107, RoomLimit.SIZE, short = false), roomAhead(40 * gigabyte))
        // 4 GB less the reserve, at 37.5 MB a minute.
        assertEquals(RecordingRoom(98, RoomLimit.SPACE, short = false), roomAhead(4 * gigabyte))
        assertEquals(RecordingRoom(32, RoomLimit.SPACE, short = true), roomAhead(1_500_000_000))
        assertEquals("the phone keeps its reserve", RecordingRoom(0, RoomLimit.SPACE, short = true), roomAhead(SPACE_RESERVE_BYTES))
        assertEquals(RecordingRoom(0, RoomLimit.SPACE, short = true), roomAhead(0))
        assertEquals("a phone that does not tell its free space", RecordingRoom(107, RoomLimit.SIZE, short = false), roomAhead(null))
    }

    @Test fun withoutEnoughMeasuredThereIsNoNumber() {
        assertNull(roomLeft(RecordingMeter(), 40 * gigabyte))
        assertNull(roomLeft(RecordingMeter().run(5.0, seconds = 29), 40 * gigabyte))
        assertEquals(106, roomLeft(RecordingMeter().run(5.0, seconds = 30), 40 * gigabyte)!!.minutes)
        // A recorder that reports time and no bytes has not said how fast it writes.
        assertNull(roomLeft(RecordingMeter().run(0.0, seconds = 60), 40 * gigabyte))
    }

    @Test fun theSmallerLimitCounts() {
        val meter = RecordingMeter().run(5.0, seconds = 600)
        assertEquals(RecordingRoom(97, RoomLimit.SIZE, short = false), roomLeft(meter, 40 * gigabyte))
        assertEquals(RecordingRoom(18, RoomLimit.SPACE, short = true), roomLeft(meter, 1 * gigabyte))
        assertEquals(RecordingRoom(97, RoomLimit.SIZE, short = false), roomLeft(meter, null))
        assertEquals("a small limit", RoomLimit.SIZE, roomLeft(meter, 40 * gigabyte, maxBytes = 500_000_000)!!.limit)
    }

    @Test fun theFreeSpaceCanGrowAndShrink() {
        val meter = RecordingMeter().run(5.0, seconds = 600)
        val minutes = listOf(3 * gigabyte, 2 * gigabyte, 100_000_000, 3 * gigabyte).map { roomLeft(meter, it)!!.minutes }
        assertEquals(listOf(72, 45, 0, 72), minutes)
    }

    /** The recorder counts recorded time and stops counting in a pause, so the break between two sets takes no minutes. */
    @Test fun aPauseTakesNoMinutes() {
        val before = RecordingMeter().run(5.0, seconds = 600)
        val paused = (1..100).fold(before) { meter, _ -> meter.read(before.latest.recordedMs, before.latest.bytes) }
        assertEquals(roomLeft(before, 40 * gigabyte), roomLeft(paused, 40 * gigabyte))
        assertEquals("the recording goes on where it was", roomLeft(before.run(5.0, 60), 40 * gigabyte), roomLeft(paused.run(5.0, 60), 40 * gigabyte))
    }

    /** The encoder may write faster than asked. The last minute then counts, and not the calm hour before it. */
    @Test fun aRateThatJumpsUpCountsWithinAMinute() {
        val calm = RecordingMeter().run(5.0, seconds = 1800)
        assertEquals(77, roomLeft(calm, 40 * gigabyte)!!.minutes)
        val busy = calm.run(15.0, seconds = 65)
        assertEquals("a third of the time", 24, roomLeft(busy, 40 * gigabyte)!!.minutes)
    }

    /** One calm minute promises nothing: the whole recording so far still counts. */
    @Test fun aRateThatFallsGivesTheMinutesBackSlowly() {
        val busy = RecordingMeter().run(10.0, seconds = 600)
        assertEquals(43, roomLeft(busy, 40 * gigabyte)!!.minutes)
        assertTrue(roomLeft(busy.run(2.0, seconds = 65), 40 * gigabyte)!!.minutes in 43..50)
    }

    /** At twice the target rate a file ends after 53 minutes. The captain has to hear that in the first set and not in the last. */
    @Test fun theWarningComesInTime() {
        assertTrue(roomLeft(RecordingMeter().run(10.0, seconds = 30), 40 * gigabyte)!!.short)
        assertFalse(roomLeft(RecordingMeter().run(5.0, seconds = 30), 40 * gigabyte)!!.short)
        assertFalse(roomLeft(RecordingMeter().run(5.0, seconds = 86 * 60), 40 * gigabyte)!!.short)
        assertTrue("twenty minutes before the end", roomLeft(RecordingMeter().run(5.0, seconds = 87 * 60), 40 * gigabyte)!!.short)
    }

    @Test fun theScreenShowsRoundMinutesUntilTheEndIsNear() {
        fun shown(minutes: Int) = RecordingRoom(minutes, RoomLimit.SIZE, short = false).roundMinutes
        assertEquals(listOf(105, 95, 20, 19, 7, 1, 0), listOf(107, 99, 24, 19, 7, 1, 0).map(::shown))
    }
}
