package com.voleybolveveleybol.volleystat.data

import android.content.ContentResolver
import android.net.Uri
import android.system.Os
import com.voleybolveveleybol.volleystat.model.LocalVideo
import com.voleybolveveleybol.volleystat.model.VideoSource
import java.io.File
import java.io.FileDescriptor
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

private const val UNKNOWN_TIME = -1L

/**
 * Finds this phone's own copy of a video the server holds, so that the players need no connection for it.
 *
 * What both sides know: the phone hashed the file before it sent it, and the server made a video of it only after it had counted the
 * same bytes and found the same SHA-256 over them (complete_upload in backend/app/main.py). A file with that digest is therefore the
 * server's video, byte for byte. The server cuts no clip of its own: it hands out the same file, and the same player reads the same
 * clip bounds from it. Both ways show the same stretch, whatever the video's time base, its first frame or its key frames are.
 * The length and the picture size prove nothing: two recordings of one evening can share both.
 */
class PhoneCopy(
    private val resolver: ContentResolver,
    /** When an open file changed last, in seconds. Null when the phone does not tell. */
    private val changedAt: (FileDescriptor) -> Long? = { file -> runCatching { Os.fstat(file).st_mtime }.getOrNull() },
) {
    /**
     * The gallery videos this process has compared, by address and digest, with the time of their last change at that moment. This is
     * a fact about a file on the phone, so it holds for whichever account is signed in.
     */
    private val proven = ConcurrentHashMap<Pair<String, String>, Long>()

    /**
     * The address of the copy, or null when the players have to ask the server: the file is gone or another one, the permission
     * for it is gone, or something else is in doubt. [sha256] is the digest the server confirmed. The comparison of a gallery video
     * reads the whole file, once for as long as the file does not change. [onRead] runs before it does: the file has no proof, or
     * has lost the one it had. The comparison ends early, without a result, when [stopped] says so.
     */
    fun find(video: LocalVideo, sha256: String?, onRead: () -> Unit = {}, stopped: () -> Boolean = { false }): Uri? = try {
        when (video.source) {
            VideoSource.CAMERA -> recording(video)
            VideoSource.GALLERY -> galleryVideo(video, sha256, onRead, stopped)
        }
    } catch (error: Exception) {
        // A permission that ended with the last start of the phone comes as a SecurityException, a deleted file as an IOException,
        // and a provider can throw what it likes. Each of them only means that the server is asked.
        null
    }

    /**
     * A recording of the app's own camera. It lies in the app's private folder under a name of its own, and nothing writes to it once
     * the recorder has closed it. The same name with the same number of bytes is the same file.
     */
    private fun recording(video: LocalVideo): Uri? {
        val file = File(video.location)
        if (!file.isFile || file.length() != video.sizeBytes) return null
        file.inputStream().use { if (it.read() < 0) return null }
        return Uri.fromFile(file)
    }

    /**
     * A video from the gallery is not the app's: another app can edit it in place, and the phone can give its address to another
     * file. Only the digest proves it, and the proof ends when the length of the file or the time of its last change is another one.
     * A phone that tells no such time leaves the length alone to go by.
     */
    private fun galleryVideo(video: LocalVideo, sha256: String?, onRead: () -> Unit, stopped: () -> Boolean): Uri? {
        val uri = Uri.parse(video.location)
        if (sha256 == null || !liesOnThePhone(uri)) return null
        // Looked at before the comparison reads: a change in the middle of it then ends the proof at the next question.
        val (size, changed) = resolver.openFileDescriptor(uri, "r")?.use { it.statSize to (changedAt(it.fileDescriptor) ?: UNKNOWN_TIME) } ?: return null
        if (size != video.sizeBytes) return null
        val file = video.location to sha256
        if (proven[file] == changed) return uri
        onRead()
        val digest = resolver.openInputStream(uri)?.use { sha256Of(it, stopped) }
        if (digest != sha256) return null
        proven[file] = changed
        return uri
    }

    private fun sha256Of(input: InputStream, stopped: () -> Boolean): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1024 * 1024)
        while (true) {
            if (stopped()) return null
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/**
 * Whether the provider behind [uri] keeps its files on this phone. The photo picker also offers the videos of a cloud album, and
 * reading one of those would fetch the whole match over the connection that the copy is there to spare. The picker writes the
 * provider into the address: content://media/picker/0/<provider>/media/<number>. An address this rule does not know counts as
 * one that is not on the phone.
 */
internal fun liesOnThePhone(uri: Uri): Boolean = when (uri.authority) {
    "media" -> uri.pathSegments.firstOrNull()?.startsWith("picker") != true || "com.android.providers.media.photopicker" in uri.pathSegments
    "com.android.providers.media.documents", "com.android.externalstorage.documents", "com.android.providers.downloads.documents" -> true
    else -> false
}
