package com.voleybolveveleybol.volleystat.data

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The phone's media provider with one video. A test can take the video or the permission for it away, or hold the phone up on the way to it. */
class StandInGallery : ContentProvider() {
    @Volatile var file: File? = null
    @Volatile var permitted = true
    @Volatile var gate: CountDownLatch? = null
    @Volatile var opened = 0

    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        opened++
        gate?.await(20, TimeUnit.SECONDS)
        if (!permitted) throw SecurityException("no access to $uri")
        return ParcelFileDescriptor.open(file ?: throw FileNotFoundException("$uri"), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun getType(uri: Uri) = "video/mp4"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    companion object {
        /** The address the photo picker gives for a video that lies on the phone. */
        const val PICKED = "content://media/picker/0/com.android.providers.media.photopicker/media/17"

        fun open(): StandInGallery = Robolectric.buildContentProvider(StandInGallery::class.java).create("media").get()
    }
}
