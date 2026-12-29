package com.voleybolveveleybol.volleystat.data

import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import org.robolectric.Robolectric
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The place behind the system's save dialog: a folder whose files are the documents. A test can hold a write up or forbid the deletion. */
class StandInStorage : DocumentsProvider() {
    lateinit var folder: File
    @Volatile var deletes = true
    /** Holds the phone up when the app opens a document to write to it. */
    @Volatile var gate: CountDownLatch? = null
    @Volatile var writes = 0
    /** The documents the app has opened to write. A test adds the one that an app which was closed since has written. */
    val written: MutableSet<String> = ConcurrentHashMap.newKeySet()
    /** Holds the phone up when the app looks at a document it has [written]: the copy is whole, and the app does not know it yet. */
    @Volatile var lookGate: CountDownLatch? = null

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?) = null
    override fun queryDocument(documentId: String, projection: Array<out String>?) = null
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?) = null

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = File(folder, documentId)
        if (!file.exists()) throw FileNotFoundException(documentId)
        if ('w' in mode) {
            writes++
            written += documentId
            gate?.await(20, TimeUnit.SECONDS)
        } else if (documentId in written) lookGate?.await(20, TimeUnit.SECONDS)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
    }

    override fun deleteDocument(documentId: String) {
        if (!deletes) throw UnsupportedOperationException("this place deletes nothing")
        if (!File(folder, documentId).delete()) throw FileNotFoundException(documentId)
    }

    /** What the save dialog hands out for [name]: it has made the file, empty, unless the person chose one that was there. */
    fun named(name: String): Uri {
        File(folder, name).createNewFile()
        return DocumentsContract.buildDocumentUri(AUTHORITY, name)
    }

    companion object {
        private const val AUTHORITY = "com.voleybolveveleybol.volleystat.test.storage"

        fun open(folder: File): StandInStorage {
            val info = ProviderInfo().apply {
                authority = AUTHORITY
                exported = true
                grantUriPermissions = true
                readPermission = android.Manifest.permission.MANAGE_DOCUMENTS
                writePermission = android.Manifest.permission.MANAGE_DOCUMENTS
            }
            return Robolectric.buildContentProvider(StandInStorage::class.java).create(info).get().also { it.folder = folder.apply { mkdirs() } }
        }
    }
}
