// The phone's clipboard. Everybody may put something on it, but Android only shows it to the app the user is looking at.
package com.zidarc.myfileshare

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri

/** Marks what we put there ourselves, so it isn't sent back to where it came from. */
private const val OURS = "MyFileShare"

/** What a password manager sets, on every version of Android. */
private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

private val Context.clipboard get() = getSystemService(ClipboardManager::class.java)

fun Context.putOnClipboard(text: String) = put { ClipData.newPlainText(OURS, text) }

fun Context.putOnClipboard(files: List<Uri>) = put {
    ClipData.newUri(contentResolver, OURS, files.first()).apply { files.drop(1).forEach { addItem(ClipData.Item(it)) } }
}

private fun Context.put(data: () -> ClipData) = try {
    clipboard.setPrimaryClip(data())
} catch (e: RuntimeException) { // too big for Android, or the file is already gone
    Diary.note("could not put it on the clipboard: ${e.javaClass.simpleName}")
}

/** What the user copied: a text, or files like a picture from the gallery. */
class Copied(val text: String?, val files: List<Uri>, val secret: Boolean, val ours: Boolean, val time: Long)

/** Null if there is nothing, or if Android doesn't let us look right now. */
fun Context.readClipboard(): Copied? {
    val data = try { clipboard.primaryClip } catch (_: RuntimeException) { null } ?: return null
    val items = List(data.itemCount, data::getItemAt)
    val files = items.mapNotNull { it.uri }.filter { it.scheme == "content" }
    val text = items.mapNotNull { it.text?.toString() ?: it.uri?.takeIf { uri -> uri.scheme != "content" }?.toString() }.joinToString("\n").ifEmpty { null }
    if (text == null && files.isEmpty()) return null
    val about: ClipDescription = data.description
    return Copied(text, files, about.extras?.getBoolean(SENSITIVE) == true, about.label == OURS, about.timestamp)
}
