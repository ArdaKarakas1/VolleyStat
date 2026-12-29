package com.voleybolveveleybol.volleystat.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.VideoSource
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

/** The phone's own copy of a video counts only when it is the server's video byte for byte. Every doubt sends the players to the server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneCopyTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var gallery: StandInGallery
    /** What the phone says about the last change of the video. */
    private var changedAt: Long? = 1_796_000_000
    private val copies = PhoneCopy(ApplicationProvider.getApplicationContext<Context>().contentResolver) { changedAt }
    private val bytes = ByteArray(3_000_000) { (it % 251).toByte() }
    private val digest = sha256Hex(bytes)

    @Before fun openGallery() {
        gallery = StandInGallery.open()
    }

    private fun sha256Hex(of: ByteArray) =
        java.security.MessageDigest.getInstance("SHA-256").digest(of).joinToString("") { "%02x".format(it) }

    private fun file(of: ByteArray = bytes) = folder.newFile().apply { writeBytes(of) }

    private fun video(location: String, source: VideoSource, size: Long = bytes.size.toLong()) =
        LocalVideo(location, source, "mac.mp4", size, "video/mp4", 60_000, 1920, 1080, null)

    private fun picked(size: Long = bytes.size.toLong(), address: String = StandInGallery.PICKED) = video(address, VideoSource.GALLERY, size)

    @Test fun aRecordingOfTheAppPlaysFromItsFile() {
        val file = file()
        assertEquals(Uri.fromFile(file), copies.find(video(file.path, VideoSource.CAMERA), digest))
    }

    @Test fun aRecordingThatIsGoneOrHasAnotherLengthPlaysFromTheServer() {
        val file = file()
        val recording = video(file.path, VideoSource.CAMERA)
        file.appendBytes(ByteArray(1))
        assertNull("another number of bytes", copies.find(recording, digest))
        file.delete()
        assertNull("no file", copies.find(recording, digest))
    }

    @Test fun aGalleryVideoPlaysFromThePhoneOnlyWithTheServersDigest() {
        gallery.file = file()
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        assertNull("a video whose digest the app does not know", copies.find(picked(), null))

        // The same length and another content: another match, or the same one after an edit in place.
        gallery.file = file(bytes.copyOf().also { it[2_999_999] = 7 })
        changedAt = 1_796_000_100
        assertNull(copies.find(picked(), digest))
    }

    @Test fun aProvenVideoIsReadAgainOnlyWhenTheFileHasChanged() {
        gallery.file = file()
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        assertEquals("one look and one read", 2, gallery.opened)
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        assertEquals("the proof stands: one more look", 3, gallery.opened)

        gallery.file = file(ByteArray(10))
        assertNull("another length", copies.find(picked(), digest))
        // An app that edits a video in place can keep its length. The time of the change gives it away.
        gallery.file = file(ByteArray(bytes.size))
        changedAt = 1_796_000_100
        assertNull("an edited video", copies.find(picked(), digest))
        gallery.file = file()
        assertEquals("the same bytes under another time are proven again", Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
    }

    @Test fun theWholeFileIsAnnouncedBeforeItIsReadAndNotWhileTheProofStands() {
        gallery.file = file()
        val readsAt = mutableListOf<Int>()
        fun find() = copies.find(picked(), digest, onRead = { readsAt += gallery.opened })
        assertEquals(Uri.parse(StandInGallery.PICKED), find())
        assertEquals("after the look and before the read", listOf(1), readsAt)
        find()
        assertEquals("nothing was read", listOf(1), readsAt)
        changedAt = 1_796_000_100
        find()
        assertEquals("another time of the last change", listOf(1, 4), readsAt)
        gallery.file = file(ByteArray(10))
        assertNull(find())
        assertEquals("a file of another length is not read", listOf(1, 4), readsAt)
    }

    @Test fun aProofIsForOneDigestAndAPhoneThatTellsNoTimeKeepsIt() {
        changedAt = null
        gallery.file = file()
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        assertNull("another match whose video the server knows under another digest", copies.find(picked(), sha256Hex(ByteArray(3))))
        val looks = gallery.opened
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        assertEquals("no player waits for a second read of the whole match", looks + 1, gallery.opened)
    }

    @Test fun aGalleryVideoTheAppMayNotOpenAnyMorePlaysFromTheServer() {
        gallery.file = file()
        gallery.permitted = false
        assertNull("the permission ended", copies.find(picked(), digest))
        gallery.permitted = true
        assertEquals(Uri.parse(StandInGallery.PICKED), copies.find(picked(), digest))
        gallery.permitted = false
        assertNull("the permission ended after the proof", copies.find(picked(), digest))
        gallery.permitted = true
        gallery.file = null
        assertNull("the video was deleted", copies.find(picked(), digest))
    }

    @Test fun aVideoOfACloudAlbumIsNeverFetchedForTheComparison() {
        gallery.file = file()
        assertNull(copies.find(picked(address = "content://media/picker/0/com.example.cloud.photos/media/17"), digest))
        assertNull(copies.find(picked(address = "content://com.example.files/17"), digest))
        assertEquals(0, gallery.opened)
    }

    @Test fun theComparisonStopsWhenNobodyWaitsForItAnyMore() {
        gallery.file = file()
        var asked = 0
        assertNull(copies.find(picked(), digest) { ++asked == 2 })
        assertEquals("it stopped at the second piece", 2, asked)
    }

    @Test fun theAddressSaysWhoKeepsTheVideo() {
        fun onThePhone(address: String) = liesOnThePhone(Uri.parse(address))
        assertTrue(onThePhone(StandInGallery.PICKED))
        assertTrue("the picker of an older Android names the media store itself", onThePhone("content://media/external/video/media/17"))
        assertTrue(onThePhone("content://com.android.providers.media.documents/document/video%3A17"))
        assertFalse(onThePhone("content://media/picker/0/com.google.android.apps.photos.cloudpicker/media/17"))
        assertFalse(onThePhone("content://media/picker_get_content/0/com.google.android.apps.photos.cloudpicker/media/17"))
        assertFalse(onThePhone("content://com.google.android.apps.docs.storage/document/17"))
    }
}
