package com.voleybolveveleybol.volleystat.data

import android.app.Application
import android.net.Uri
import android.system.ErrnoException
import android.system.OsConstants
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.model.SPACE_RESERVE_BYTES
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

private const val MIB = 1024 * 1024

/** The copy of a recording: a whole file, or none that looks like one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RecordingCopyTest {
    @get:Rule val folder = TemporaryFolder()
    private val bytes = ByteArray(3 * MIB + 17) { (it % 251).toByte() }
    private lateinit var recording: File

    @Before fun film() {
        recording = folder.newFile("kayit-1.mp4").apply { writeBytes(bytes) }
    }

    /** A place in memory. [taken] is what it tells of its length when that is not the truth, [breaks] what its storage throws at a byte. */
    private class Place(val free: Long? = null, val taken: Long? = null, val breaks: (Int) -> Unit = {}) : CopyTarget {
        val content = ByteArrayOutputStream()
        var written = false
        var discarded = false

        override fun freeBytes() = free
        override fun length() = taken ?: content.size().toLong()
        override fun write(write: (OutputStream) -> Unit) {
            written = true
            write(object : OutputStream() {
                override fun write(byte: Int) = content.write(byte)
                override fun write(buffer: ByteArray, offset: Int, count: Int) {
                    breaks(content.size())
                    content.write(buffer, offset, count)
                }
            })
        }
        override fun discard(): HalfFile {
            discarded = true
            return if (written) HalfFile.GONE else HalfFile.NONE
        }
    }

    @Test fun aWholeCopyStaysAndTellsHowFarItIs() {
        listOf(null, bytes.size + SPACE_RESERVE_BYTES).forEach { free ->
            val place = Place(free)
            val steps = mutableListOf<Long>()
            assertEquals(CopyResult(CopyEnd.DONE), copyRecording(recording, place, { false }, steps::add))
            assertArrayEquals(bytes, place.content.toByteArray())
            assertFalse(place.discarded)
            assertEquals(listOf(1L * MIB, 2L * MIB, 3L * MIB, 3L * MIB + 17), steps)
        }
    }

    @Test fun aPlaceWithoutEnoughRoomGetsNoByte() {
        val place = Place(free = bytes.size + SPACE_RESERVE_BYTES - 1)
        assertEquals(CopyResult(CopyEnd.NO_SPACE), copyRecording(recording, place, { false }, {}))
        assertFalse(place.written)
        assertTrue("the empty file of the save dialog goes", place.discarded)
    }

    @Test fun aStoppedCopyLeavesNoHalfFile() {
        val place = Place()
        var copied = 0L
        assertEquals(CopyResult(CopyEnd.STOPPED, HalfFile.GONE), copyRecording(recording, place, { copied >= MIB }) { copied = it })
        assertEquals("it ends after the piece that was on its way", MIB, place.content.size())
        assertTrue(place.discarded)
    }

    @Test fun aFullStorageIsNamedAndAnyOtherFailureIsNot() {
        val full = Place { if (it >= MIB) throw IOException("write failed", ErrnoException("write", OsConstants.ENOSPC)) }
        assertEquals(CopyResult(CopyEnd.NO_SPACE, HalfFile.GONE), copyRecording(recording, full, { false }, {}))
        val pulled = Place { if (it >= MIB) throw IOException("write failed", ErrnoException("write", OsConstants.EIO)) }
        assertEquals(CopyResult(CopyEnd.FAILED, HalfFile.GONE), copyRecording(recording, pulled, { false }, {}))
        val angry = Place { throw SecurityException("not yours") }
        assertEquals(CopyResult(CopyEnd.FAILED, HalfFile.GONE), copyRecording(recording, angry, { false }, {}))
    }

    @Test fun aFileThatArrivedShorterIsNoCopy() {
        val place = Place(taken = bytes.size - 1L)
        assertEquals(CopyResult(CopyEnd.FAILED, HalfFile.GONE), copyRecording(recording, place, { false }, {}))
        assertTrue(place.discarded)
    }

    // ----- The file behind the save dialog -----

    private val resolver get() = ApplicationProvider.getApplicationContext<Application>().contentResolver
    private val storage by lazy { StandInStorage.open(File(folder.root, "Download")) }

    @Test fun theCopyFillsTheFileThePersonNamed() {
        val place = storage.named("mac.mp4")
        val moments = mutableListOf<String>()
        val target = DocumentTarget(resolver, place, beforeOpening = { moments += "before ${storage.writes}" }, afterOpening = { moments += "after ${storage.writes}" })
        val result = copyRecording(recording, target, { false }, {})
        assertEquals(CopyResult(CopyEnd.DONE), result)
        assertArrayEquals(bytes, File(storage.folder, "mac.mp4").readBytes())
        assertEquals("the mark is there before the file changes, and knows when the file was the app's", listOf("before 0", "after 1"), moments)
        assertEquals(1, storage.writes)
    }

    @Test fun anOlderAndLongerFileIsReplacedWhole() {
        File(storage.folder, "mac.mp4").writeBytes(ByteArray(bytes.size + 5_000))
        copyRecording(recording, DocumentTarget(resolver, storage.named("mac.mp4")), { false }, {})
        assertArrayEquals(bytes, File(storage.folder, "mac.mp4").readBytes())
    }

    @Test fun aFileTheCopyNeverTouchedStaysAndTheEmptyOneOfTheDialogGoes() {
        val old = File(storage.folder, "eski.mp4").apply { writeBytes(ByteArray(12)) }
        assertEquals(HalfFile.NONE, DocumentTarget(resolver, storage.named("eski.mp4")).discard())
        assertEquals(12L, old.length())
        assertEquals(HalfFile.NONE, DocumentTarget(resolver, storage.named("yeni.mp4")).discard())
        assertFalse(File(storage.folder, "yeni.mp4").exists())
    }

    @Test fun aHalfFileIsDeletedOrAtLeastEmptiedAndNamed() {
        var copied = 0L
        val half = File(storage.folder, "mac.mp4")
        assertEquals(CopyResult(CopyEnd.STOPPED, HalfFile.GONE), copyRecording(recording, DocumentTarget(resolver, storage.named("mac.mp4")), { copied > 0 }) { copied = it })
        assertFalse(half.exists())

        storage.deletes = false
        copied = 0
        assertEquals(CopyResult(CopyEnd.STOPPED, HalfFile.LEFT), copyRecording(recording, DocumentTarget(resolver, storage.named("mac.mp4")), { copied > 0 }) { copied = it })
        assertEquals("what stays plays nowhere", 0L, half.length())
    }

    @Test fun aFileTheCopyCouldNotOpenIsNotCalledAHalfOne() {
        val gone = storage.named("mac.mp4")
        File(storage.folder, "mac.mp4").delete()
        var opened = false
        assertEquals(CopyResult(CopyEnd.FAILED), copyRecording(recording, DocumentTarget(resolver, gone, afterOpening = { opened = true }), { false }, {}))
        assertFalse("the mark does not claim a file the app never had", opened)
    }

    @Test fun theMarkOfARunningCopyIsReadBackAndADamagedOneIsNone() {
        val file = File(folder.root, "account/copy.mark")
        val mark = CopyMark(file)
        assertNull(mark.read())
        val running = CopyMark.Running(Uri.parse("content://place/document/primary%3AMovies%2Fmac.mp4"), "kayit-1.mp4")
        mark.set(running)
        assertEquals(running, CopyMark(file).read())
        mark.setOpened()
        assertEquals("the place has opened the file", running.copy(opened = true), CopyMark(file).read())
        mark.set(running)
        assertEquals("the next copy starts anew", running, CopyMark(file).read())
        file.writeText("kayit-1.mp4")
        assertNull(CopyMark(file).read())
        mark.clear()
        assertFalse(file.exists())
    }
}
