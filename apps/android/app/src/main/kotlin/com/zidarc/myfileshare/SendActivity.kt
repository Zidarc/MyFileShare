package com.zidarc.myfileshare

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.textFits
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Invisible. Takes what another app shares, hands it to the engine and closes. The user stays in the app they were in and only
 * sees a short message.
 */
open class SendActivity : ComponentActivity() {
    private val copied get() = this is SendCopiedActivity
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!copied) lifecycleScope.launch { run(::sendShared) }
    }

    /** Android shows us the clipboard only from this moment on. */
    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (focused && copied && !started) lifecycleScope.launch { run(::sendCopied) }
    }

    private suspend fun run(send: suspend (List<Computer>) -> String?) {
        started = true
        val computers = app.state.filterNotNull().first().computers
        if (computers.isEmpty()) startActivity(Intent(this, MainActivity::class.java))
        val message = if (computers.isEmpty()) "Connect your laptop first" else send(computers)
        if (message != null) Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
        finish()
    }

    private suspend fun sendCopied(computers: List<Computer>): String? {
        val copied = readClipboard() ?: return "You haven't copied anything yet"
        if (copied.files.isNotEmpty()) return sendFiles(computers, copied.files)
        val text = copied.text!!
        if (!textFits(text)) return TOO_LONG
        val here = computers.filter { it.connected }
        // Straight to the clipboard, without leaving a trace in the list. If nobody is there, the list is where it waits.
        if (here.isNotEmpty() || copied.secret) app.engine.copied(text) else app.engine.send(computers.first().id, text)
        return if (here.isEmpty()) later(computers.first()) else "Copied to ${here.joinToString(" and ") { it.name }}"
    }

    private suspend fun sendShared(computers: List<Computer>): String? {
        val files = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        } else {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        if (files.isNotEmpty()) return sendFiles(computers, files)
        val text = (intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT) ?: intent.getCharSequenceExtra(Intent.EXTRA_TEXT))?.toString()
        if (text.isNullOrBlank()) return "There is nothing to send"
        if (!textFits(text)) return TOO_LONG
        val computer = choose(computers) ?: return null
        app.engine.send(computer.id, text)
        return if (computer.connected) "Sent to ${computer.name}" else later(computer)
    }

    private suspend fun sendFiles(computers: List<Computer>, files: List<Uri>): String? {
        val computer = choose(computers) ?: return null
        return app.send(computer, files)
    }

    private fun later(computer: Computer) = "${computer.name} is away. It gets this when it is back."

    /** Which laptop is meant: the one picked in the share menu, the only one, the only one that is there, or ask. */
    private suspend fun choose(computers: List<Computer>): Computer? {
        val picked = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)
        val computer = computers.find { it.id == picked } ?: computers.singleOrNull() ?: computers.singleOrNull { it.connected } ?: ask(computers) ?: return null
        getSystemService(ShortcutManager::class.java).reportShortcutUsed(computer.id) // so it stays at the front of the share menu
        return computer
    }

    private suspend fun ask(computers: List<Computer>) = suspendCancellableCoroutine { answer ->
        AlertDialog.Builder(this).setTitle("Send to").setItems(computers.map { it.name }.toTypedArray()) { _, which -> answer.resume(computers[which]) }
            .setOnCancelListener { answer.resume(null) }.show()
    }

    private companion object {
        const val TOO_LONG = "That text is too long. Save it as a file and send the file."
    }
}

/** The same for what was copied. On its own, because no other app may start this. */
class SendCopiedActivity : SendActivity()
