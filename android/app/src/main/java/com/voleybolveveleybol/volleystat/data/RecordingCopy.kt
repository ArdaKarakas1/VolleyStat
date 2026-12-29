package com.voleybolveveleybol.volleystat.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.voleybolveveleybol.volleystat.model.SPACE_RESERVE_BYTES
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Where the copy of a recording goes: the file the person named in the system's save dialog, or a stand-in of a test. */
interface CopyTarget {
    /** What is free in that place. Null when the phone does not tell, as for a file that lies with an online service. */
    fun freeBytes(): Long?

    /** Hands [write] the emptied file, and comes back when every byte has reached it. */
    fun write(write: (OutputStream) -> Unit)

    /** The length the file has now. Null when the phone does not tell. */
    fun length(): Long?

    /** Takes away what this copy left there. */
    fun discard(): HalfFile
}

/** What became of a copy without its end. NONE: the copy had not written anything. LEFT: the app could not take the file away, so the person has to. */
enum class HalfFile { NONE, GONE, LEFT }

/** How a copy ended. Only DONE leaves a file. INTERRUPTED: the app ended in the middle, and its next start found the mark of the copy. */
enum class CopyEnd { DONE, STOPPED, NO_SPACE, FAILED, INTERRUPTED }

data class CopyResult(val end: CopyEnd, val half: HalfFile = HalfFile.NONE)

/**
 * Copies [source] to [target]. It looks at the free space before the first byte, and a copy that does not reach its last byte takes
 * its file away: half a match with the name of a whole one is worse than none. [stopped] is asked before every piece, and
 * [progress] hears the bytes that have been written.
 */
fun copyRecording(source: File, target: CopyTarget, stopped: () -> Boolean, progress: (Long) -> Unit): CopyResult {
    val size = source.length()
    fun without(end: CopyEnd) = CopyResult(end, target.discard())
    return try {
        val free = target.freeBytes()
        // The phone keeps the same reserve as during a recording.
        if (free != null && free < size + SPACE_RESERVE_BYTES) return without(CopyEnd.NO_SPACE)
        var written = 0L
        target.write { output ->
            source.inputStream().use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    // Thrown, so that the end of a stopped copy does not wait until the storage has taken every byte.
                    if (stopped()) throw CopyStopped()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    written += count
                    progress(written)
                }
            }
        }
        val arrived = target.length()
        if (written != size || (arrived != null && arrived != size)) without(CopyEnd.FAILED) else CopyResult(CopyEnd.DONE)
    } catch (stop: CopyStopped) {
        without(CopyEnd.STOPPED)
    } catch (error: Exception) {
        // A provider can throw what it likes. Whatever it was, the copy is not there.
        without(if (error.diskFull()) CopyEnd.NO_SPACE else CopyEnd.FAILED)
    }
}

private class CopyStopped : Exception()

private fun Throwable.diskFull(): Boolean =
    generateSequence(this) { it.cause }.take(5).any { it is ErrnoException && (it.errno == OsConstants.ENOSPC || it.errno == OsConstants.EDQUOT) }

/**
 * The file behind the address the system's save dialog gave. The address carries the right to write it, so the app asks for no
 * permission. [beforeOpening] runs right before the app opens the file to write, which empties it, and [afterOpening] right after.
 * Between the two lies the answer of the place, and an online service can take its time with it. [touched] says that an earlier
 * start of the app has opened the file that way.
 */
class DocumentTarget(
    private val resolver: ContentResolver,
    private val uri: Uri,
    private var touched: Boolean = false,
    private val beforeOpening: () -> Unit = {},
    private val afterOpening: () -> Unit = {},
) : CopyTarget {

    /** The phone says how much is free where an open file lies. An online service hands out a pipe, which has no such number. */
    override fun freeBytes(): Long? = runCatching {
        open("r").use { file -> Os.fstatvfs(file.fileDescriptor).run { (f_bavail * f_frsize).takeIf { f_blocks > 0 } } }
    }.getOrNull()

    override fun write(write: (OutputStream) -> Unit) {
        beforeOpening()
        // "t" empties the file first: the person may have chosen an older and longer one.
        val file = open("wt")
        touched = true
        ParcelFileDescriptor.AutoCloseOutputStream(file).use { output ->
            afterOpening()
            write(output)
            output.flush()
            // The bytes reach the storage itself before the copy counts as done.
            try {
                Os.fsync(file.fileDescriptor)
            } catch (error: ErrnoException) {
                // A pipe, as an online service hands out, can not promise that.
                if (error.errno != OsConstants.EINVAL) throw error
            }
            if (file.canDetectErrors()) file.checkError()
        }
    }

    override fun length(): Long? = runCatching { open("r").use { it.statSize } }.getOrNull()?.takeIf { it >= 0 }

    override fun discard(): HalfFile {
        if (!touched) {
            // The dialog made an empty file. A file with content is the person's own, and this copy has not changed it.
            if (length() == 0L) delete()
            return HalfFile.NONE
        }
        if (delete()) return HalfFile.GONE
        // Some places can not delete. Emptied, the file at least plays nowhere, and the person hears that it is there.
        runCatching { open("wt").close() }
        return HalfFile.LEFT
    }

    private fun delete(): Boolean = runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false)

    private fun open(mode: String): ParcelFileDescriptor = resolver.openFileDescriptor(uri, mode) ?: throw IOException("The place gave no file")
}

/**
 * Remembers the copy that runs, in a file of the account. The system can end the app in the middle, and then nobody is left to take
 * the half file away. The next start finds the mark and does it. The mark goes only when the copy is whole or gone.
 */
class CopyMark(private val file: File) {
    /**
     * [opened]: the app has opened the file at [target] to write, so what lies there is its own. Until then the file can be an older
     * one of the person that the copy has not changed.
     */
    data class Running(val target: Uri, val name: String, val opened: Boolean = false)

    fun set(running: Running) {
        file.parentFile?.mkdirs()
        file.writeText("${running.name}\n${running.target}" + if (running.opened) OPENED else "")
    }

    /** Adds to the mark that the target is open. The lines before it stay as they are, so an end of the app right now loses nothing. */
    fun setOpened() = file.appendText(OPENED)

    fun read(): Running? = runCatching {
        file.readLines().let { lines -> Running(Uri.parse(lines[1]), lines[0], opened = lines.size > 2) }
    }.getOrNull()

    fun clear() {
        file.delete()
    }

    private companion object {
        const val OPENED = "\nopened"
    }
}

private const val READ_AND_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** Keeps the right to [uri] beyond the end of the app, so that the next start can still take a half copy away. */
fun ContentResolver.keepAccess(uri: Uri) {
    runCatching { takePersistableUriPermission(uri, READ_AND_WRITE) }
}

/** Gives that right back. The app never looks at a finished copy again. */
fun ContentResolver.dropAccess(uri: Uri) {
    runCatching { releasePersistableUriPermission(uri, READ_AND_WRITE) }
}
