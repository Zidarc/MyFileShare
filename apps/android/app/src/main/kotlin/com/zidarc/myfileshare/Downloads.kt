package com.zidarc.myfileshare

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore.MediaColumns.DISPLAY_NAME
import android.provider.MediaStore.MediaColumns.IS_PENDING
import android.provider.MediaStore.MediaColumns.RELATIVE_PATH
import android.provider.MediaStore
import android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY
import com.zidarc.myfileshare.core.Inbox
import com.zidarc.myfileshare.core.NoSpace
import com.zidarc.myfileshare.core.Part
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

const val FOLDER = "MyFileShare"

/** Leave the phone some room to breathe. */
private const val SPARE = 50_000_000L

/** Received files go to Downloads/MyFileShare, where every file and gallery app finds them. */
class Downloads(private val context: Context) : Inbox {
    private val resolver = context.contentResolver

    /** Pictures that are only for the clipboard. */
    private val copied = File(context.cacheDir, "copied")

    override fun create(name: String, size: Long, clip: Boolean): Part {
        if (size > Environment.getExternalStorageDirectory().usableSpace - SPARE) throw NoSpace()
        if (clip) return Copy(newCopy(copied, name))
        val row = ContentValues().apply {
            put(DISPLAY_NAME, name) // the type follows from the name
            put(RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            put(IS_PENDING, 1) // hidden until it is complete; Android deletes forgotten ones after a week
        }
        val uri = media { resolver.insert(MediaStore.Downloads.getContentUri(VOLUME_EXTERNAL_PRIMARY), row) } ?: throw IOException("no new file")
        return Download(uri)
    }

    override fun reopen(ref: String): Part? = try {
        if (ref.startsWith("content:")) Download(Uri.parse(ref)) else File(ref).takeIf { it.exists() }?.let(::Copy)
    } catch (_: IOException) {
        null
    }

    /** Android's file index reports problems in many ways. For the engine they are all the same. */
    private fun <T> media(action: () -> T): T = try { action() } catch (e: RuntimeException) { throw IOException(e.javaClass.simpleName, e) }

    private inner class Download(private val uri: Uri) : Part {
        private val file = media { resolver.openFileDescriptor(uri, "rw") } ?: throw IOException("the file is gone")
        private val out = ParcelFileDescriptor.AutoCloseOutputStream(file)
        override val ref = uri.toString()
        override var length = file.statSize
            private set

        init { out.channel.position(length) }

        override fun append(bytes: ByteArray, from: Int) {
            out.write(bytes, from, bytes.size - from)
            length += bytes.size - from
        }

        override fun finish(): String {
            close()
            val name = media { resolver.query(uri, arrayOf(DISPLAY_NAME), null, null, null) }?.use { if (it.moveToFirst()) it.getString(0) else null } ?: throw IOException("the file is gone")
            val place = freePlace(name)
            val visible = ContentValues().apply {
                put(DISPLAY_NAME, place.name)
                put(IS_PENDING, 0)
            }
            try {
                if (media { resolver.update(uri, visible, null, null) } != 1) throw IOException("the file is gone")
                return ref
            } catch (e: IOException) {
                if (e.cause !is SQLiteConstraintException) throw e
                // Some file managers delete a file without telling Android, whose list then still has one with this name and refuses
                // ours. The file itself is already in its place, so have Android look at it again.
                media { resolver.delete(uri, null, null) }
                return look(place) ?: throw e
            }
        }

        override fun delete() {
            close()
            media { resolver.delete(uri, null, null) }
        }

        override fun close() = out.close()
    }

    /** Never over another file: "name (2)" if the name is taken. */
    private fun freePlace(name: String): File {
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER)
        val end = name.substring(name.substringBeforeLast('.').length)
        val names = sequenceOf(name) + generateSequence(2) { it + 1 }.map { "${name.removeSuffix(end)} ($it)$end" }
        return names.map { File(folder, it) }.first { !it.exists() }
    }

    /** Updates Android's list for one file, and tells how to open it. */
    private fun look(file: File): String? {
        val found = CompletableFuture<Uri?>()
        MediaScannerConnection.scanFile(context, arrayOf(file.path), null) { _, uri -> found.complete(uri) }
        return try { found.get(5, TimeUnit.SECONDS)?.toString() } catch (_: TimeoutException) { null }
    }

    private class Copy(private val file: File) : Part {
        private val out = FileOutputStream(file, true)
        override val ref: String = file.path
        override val length get() = file.length()
        override fun append(bytes: ByteArray, from: Int) = out.write(bytes, from, bytes.size - from)
        override fun finish() = ref.also { close() }
        override fun delete() {
            close()
            file.delete()
        }
        override fun close() = out.close()
    }
}

/** A new file in a folder of its own, so it can keep its name. Older ones in the same place go away: only the last copy can be pasted. */
fun newCopy(folder: File, name: String): File {
    val now = System.currentTimeMillis()
    folder.listFiles()?.filter { now - it.lastModified() > 3600_000 }?.forEach { it.deleteRecursively() }
    return File(File(folder, now.toString()).apply { mkdirs() }, name)
}
