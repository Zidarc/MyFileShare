// Sending files. The right to read what another app shares ends with the screen that got it, and the laptop may be off. So the engine
// gets copies that belong to us, each in a folder of its own so it can keep its name, and deletes them when the laptop has them.
package com.zidarc.myfileshare

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants.ENOSPC
import android.webkit.MimeTypeMap
import android.widget.Toast
import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Connection
import com.zidarc.myfileshare.core.Snapshot
import com.zidarc.myfileshare.core.safeName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID

/** Goes on when the screen that started it is gone. */
private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main)

val Computer.connected get() = link == Connection.WIFI || link == Connection.INTERNET

/** Opens the files while we still may, and copies and sends them in the background. Returns what to tell the user. */
suspend fun App.send(computer: Computer, files: List<Uri>): String {
    val open = try { withContext(Dispatchers.IO) { files.map(::open) } } catch (e: IOException) {
        Diary.note("could not open what was shared: ${e.javaClass.simpleName}")
        return if (files.size == 1) "This file can't be read" else "One of these files can't be read"
    }
    work.launch {
        val copies = mutableListOf<File>()
        val awake = presence.lock("copying").apply { acquire(AWAKE) } // the screen may go off right after sharing
        try {
            withContext(Dispatchers.IO) { open.forEach { copies += toOutbox(it) } }
            engine.send(computer.id, copies)
        } catch (e: IOException) {
            Diary.note("could not copy what was shared: ${e.javaClass.simpleName}")
            open.forEach { it.data.close() }
            copies.forEach { it.delete() }
            val full = generateSequence<Throwable>(e) { it.cause }.any { it is ErrnoException && it.errno == ENOSPC }
            Toast.makeText(this@send, if (full) "Not enough space on this phone to send that" else "That could not be read", Toast.LENGTH_LONG).show()
        } finally {
            awake.release()
        }
    }
    val what = if (open.size == 1) open[0].name else "${open.size} files"
    return if (computer.connected) "Sending $what to ${computer.name}" else "${computer.name} is away. It gets $what when it is back."
}

/** A file from another app. It can be read to the end, even after the right to open it is gone. */
class Shared(val name: String, val data: InputStream)

fun Context.open(file: Uri): Shared {
    if (file.scheme != ContentResolver.SCHEME_CONTENT) throw IOException("not something another app shares") // file:// could point into our own folder
    try {
        return Shared(nameOf(file), contentResolver.openInputStream(file) ?: throw IOException("no data"))
    } catch (e: RuntimeException) {
        throw IOException(e)
    }
}

/** What the other app calls it. Never trusted: it could contain a path. */
private fun Context.nameOf(file: Uri): String {
    val type = contentResolver.getType(file)
    val name = safeName(photoName(file, type) ?: about(file, OpenableColumns.DISPLAY_NAME) ?: file.lastPathSegment.orEmpty())
    if ('.' in name) return name
    val extension = type?.let(MimeTypeMap.getSingleton()::getExtensionFromMimeType) ?: return name
    return "$name.$extension" // without it, the laptop doesn't know how to open the file
}

/** Android's photo picker hides the real name behind a number. When it was taken says more. */
private fun Context.photoName(file: Uri, type: String?): String? {
    if (file.authority != MediaStore.AUTHORITY || !file.path.orEmpty().startsWith("/picker")) return null
    val taken = about(file, MediaStore.MediaColumns.DATE_TAKEN)?.toLongOrNull() ?: return null
    return (if (type?.startsWith("video/") == true) "Video " else "Photo ") + SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(taken)
}

private fun Context.about(file: Uri, column: String) = contentResolver.query(file, arrayOf(column), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }

private val Context.outbox get() = File(filesDir, "outbox")

fun Context.toOutbox(shared: Shared): File {
    val copy = File(File(outbox, UUID.randomUUID().toString()).apply { mkdirs() }, shared.name)
    try {
        shared.data.use { from -> copy.outputStream().use { from.copyTo(it, 256 * 1024) } }
    } catch (e: IOException) {
        copy.delete()
        throw e
    }
    return copy
}

/** Deletes what nobody will send any more, for example because the app was stopped in the middle of copying. */
fun Context.sweepOutbox(snapshot: Snapshot) {
    val needed = snapshot.computers.flatMap { it.items }.mapNotNull { it.ref }.toSet()
    val hourAgo = System.currentTimeMillis() - 3600_000
    outbox.listFiles()?.filter { folder -> folder.lastModified() < hourAgo && folder.listFiles().orEmpty().none { it.path in needed } }?.forEach { it.deleteRecursively() }
}
