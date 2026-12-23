package com.zidarc.myfileshare.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides.Companion.Bottom
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.zidarc.myfileshare.FOLDER
import com.zidarc.myfileshare.Row as Entry
import com.zidarc.myfileshare.SendCopiedActivity
import com.zidarc.myfileshare.Step
import com.zidarc.myfileshare.app
import com.zidarc.myfileshare.canCopyByItself
import com.zidarc.myfileshare.connected
import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Snapshot
import com.zidarc.myfileshare.core.State
import com.zidarc.myfileshare.core.textFits
import com.zidarc.myfileshare.detail
import com.zidarc.myfileshare.isDone
import com.zidarc.myfileshare.isLink
import com.zidarc.myfileshare.nextStep
import com.zidarc.myfileshare.putOnClipboard
import com.zidarc.myfileshare.rows
import com.zidarc.myfileshare.send
import com.zidarc.myfileshare.skip
import com.zidarc.myfileshare.status
import com.zidarc.myfileshare.tryScreens
import com.zidarc.myfileshare.view
import kotlinx.coroutines.launch
import java.util.UUID

fun Context.say(text: String) = Toast.makeText(applicationContext, text, Toast.LENGTH_SHORT).show()

@Composable fun Home(now: Snapshot, onSettings: () -> Unit) {
    val context = LocalContext.current
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val computer = now.computers.find { it.id == chosen } ?: now.computers.first()
    val rows = remember(computer.items) { rows(computer.items) }
    val step = remember(resumes()) { context.nextStep() }
    LazyColumn(Modifier.fillMaxSize().belowStatusBar(), contentPadding = WindowInsets.safeDrawing.only(Bottom).asPaddingValues()) {
        item("status") {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 20.dp)) {
                Row(verticalAlignment = Alignment.Top) {
                    Heading(status(computer), Modifier.weight(1f).padding(vertical = 9.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    IconButton(Icons.settings, "Settings", onSettings)
                }
                Box(Modifier.padding(top = 12.dp)) { Line(context.app.name, computer, rows.find { it.state == State.MOVING }) }
                if (now.computers.size > 1) Row(Modifier.padding(top = 16.dp), Arrangement.spacedBy(8.dp)) {
                    now.computers.forEach { Button(it.name, Modifier.weight(1f), if (it.id == computer.id) Look.PLAIN else Look.QUIET) { chosen = it.id } }
                }
            }
        }
        if (step != null) item("setup") { StepCard(step, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 20.dp)) }
        item("send") { Send(computer) }
        item("top") { HorizontalDivider(color = look.line) }
        if (rows.isEmpty()) item("empty") {
            Text(
                if (canCopyByItself && context.isDone(Step.COPYING)) "Copy some text here and paste it on ${computer.name}. To send a photo or a file from another app, share it to MyFileShare."
                else "Copy some text on ${computer.name} and paste it here. To send a photo or a file from another app, share it to MyFileShare.",
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), look.muted, style = Type.body, textAlign = TextAlign.Center,
            )
        }
        items(rows, { it.key }) { Item(it, computer) }
        if (rows.any { it.state >= State.DONE }) item("clear") {
            Box(Modifier.fillMaxWidth().padding(8.dp), Alignment.Center) { Button("Clear the list", kind = Look.QUIET) { context.app.engine.clear(computer.id) } }
        }
    }
}

/** The one thing that needs the user, if there is one. */
@Composable private fun StepCard(step: Step, modifier: Modifier) = Column(modifier.fillMaxWidth().background(look.surface, Panel).border(1.dp, look.line, Panel).padding(16.dp), Arrangement.spacedBy(4.dp)) {
    val context = LocalContext.current
    val open = opener(step)
    Text(step.title, color = look.ink, style = Type.strong)
    Text(step.why, color = look.muted, style = Type.label)
    Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
        Button(step.button) { open() }
        if (step.optional) Button("Not now", kind = Look.QUIET) { context.skip(step) }
    }
}

@Composable private fun Send(computer: Computer) = Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), Arrangement.spacedBy(8.dp)) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val text = rememberTextFieldState()
    val filled = text.text.isNotBlank()
    val send = { files: List<Uri> -> if (files.isNotEmpty()) scope.launch { context.say(context.app.send(computer, files)) } }
    val photos = rememberLauncherForActivityResult(PickMultipleVisualMedia()) { send(it) }
    val files = rememberLauncherForActivityResult(OpenMultipleDocuments()) { send(it) }
    val hint = "Type or paste something for ${computer.name}"
    BasicTextField(
        text, Modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = Type.body.copy(color = look.ink), cursorBrush = SolidColor(look.amber),
        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
        decorator = { field ->
            Box(Modifier.background(look.surface, Control).border(BorderStroke(1.dp, look.line), Control).heightIn(min = 64.dp).padding(12.dp)) {
                if (text.text.isEmpty()) Text(hint, color = look.muted, style = Type.body)
                field()
            }
        },
    )
    if (filled) Button("Send text", Modifier.fillMaxWidth(), Look.PRIMARY) {
        val typed = text.text.toString()
        if (textFits(typed)) {
            context.app.engine.send(computer.id, typed)
            text.clearText()
        } else {
            context.say("That text is too long. Save it as a file and send the file.")
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button("Photos", Modifier.weight(1f), if (filled) Look.PLAIN else Look.PRIMARY) { photos.launch(PickVisualMediaRequest()) }
        Button("Files", Modifier.weight(1f)) { files.launch(arrayOf("*/*")) }
    }
    if (!(canCopyByItself && context.isDone(Step.COPYING))) Button("Send what I copied", Modifier.fillMaxWidth()) { context.startActivity(Intent(context, SendCopiedActivity::class.java)) }
}

private val PICTURE = Regex(".*\\.(jpe?g|png|gif|webp|bmp|heic|avif)", RegexOption.IGNORE_CASE)

@Composable private fun Item(row: Entry, computer: Computer) = Column(Modifier.background(look.surface)) {
    val context = LocalContext.current
    val engine = context.app.engine
    fun all(vararg states: State, action: (UUID) -> Unit) = row.items.filter { it.state in states }.forEach { action(it.id) }
    val text = row.text
    val icon = when {
        row.items.size > 1 -> Icons.files
        text != null -> if (isLink(text)) Icons.link else Icons.text
        PICTURE.matches(row.title) -> Icons.picture
        else -> Icons.file
    }
    Row(Modifier.defaultMinSize(minHeight = 68.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), look.muted)
        Column(Modifier.weight(1f)) {
            Text(row.title, color = look.ink, style = Type.strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail(row, computer), color = if (row.state == State.FAILED) look.bad else look.muted, style = Type.label)
        }
        when (row.state) {
            State.WAITING, State.MOVING -> {
                if (row.waitsForWifi(computer.metered)) Button(if (row.sent) "Send now" else "Get it now", kind = Look.QUIET) { all(State.WAITING, action = engine::force) }
                Button("Cancel", kind = Look.QUIET) { all(State.WAITING, State.MOVING, action = engine::cancel) }
            }
            State.FAILED, State.STOPPED -> if (row.items.any { it.again }) Button("Try again", kind = Look.QUIET) { row.items.filter { it.again }.forEach { engine.retry(it.id) } }
            State.DONE -> if (text != null) {
                if (isLink(text)) Button("Open", kind = Look.QUIET) { context.show(Intent(Intent.ACTION_VIEW, Uri.parse(text.trim()))) }
                Button("Copy", kind = Look.QUIET) { context.putOnClipboard(text) }
            } else if (!row.sent) {
                if (row.items.size == 1) Button("Open", kind = Look.QUIET) { context.show(view(Uri.parse(row.first.ref))) } else Button("Show", kind = Look.QUIET) { context.showFolder() }
            }
        }
    }
    if (row.state == State.MOVING) LinearProgressIndicator({ row.progress }, Modifier.fillMaxWidth().height(2.dp), look.amber, look.line, StrokeCap.Butt, 0.dp) {} else HorizontalDivider(color = look.line)
}

private fun Context.show(what: Intent) = try { startActivity(what) } catch (_: ActivityNotFoundException) { say("No app on this phone can open this") } catch (_: SecurityException) { say("This file isn't here any more") }

/** The folder with everything received, in the phone's file app. */
private fun Context.showFolder() {
    val folder = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/$FOLDER")
    if (!tryScreens(Intent(Intent.ACTION_VIEW).setDataAndType(folder, DocumentsContract.Document.MIME_TYPE_DIR), Intent("android.intent.action.VIEW_DOWNLOADS"))) say("They are in Downloads, in the folder $FOLDER")
}
