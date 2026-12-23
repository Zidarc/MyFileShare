package com.zidarc.myfileshare.ui

import android.Manifest.permission.POST_NOTIFICATIONS
import android.content.Intent
import android.provider.Settings.ACTION_PRIVACY_SETTINGS
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.zidarc.myfileshare.BuildConfig
import com.zidarc.myfileshare.Diary
import com.zidarc.myfileshare.Step
import com.zidarc.myfileshare.answered
import com.zidarc.myfileshare.app
import com.zidarc.myfileshare.canCopyByItself
import com.zidarc.myfileshare.core.Computer
import com.zidarc.myfileshare.core.Snapshot
import com.zidarc.myfileshare.isDone
import com.zidarc.myfileshare.open
import com.zidarc.myfileshare.shared
import com.zidarc.myfileshare.steps
import com.zidarc.myfileshare.tryScreens

/** Changes whenever a setup step may have changed: the user comes back from Android's settings, or answered here. */
@Composable fun resumes(): Any = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value to answered

/** What the button of a setup step does. */
@Composable fun opener(step: Step): () -> Unit {
    val activity = LocalActivity.current!!
    val ask = rememberLauncherForActivityResult(RequestPermission()) { allowed ->
        // Refused for good: Android doesn't ask any more, so show the switch itself.
        if (!allowed && !activity.shouldShowRequestPermissionRationale(POST_NOTIFICATIONS)) activity.open(step)
    }
    return { if (step == Step.NOTIFICATIONS) ask.launch(POST_NOTIFICATIONS) else activity.open(step) }
}

@Composable fun Settings(now: Snapshot, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var leaving by remember { mutableStateOf<Computer?>(null) }
    var problem by remember { mutableStateOf("") }
    val changes = resumes()
    Column(Modifier.fillMaxSize().belowStatusBar().verticalScroll(rememberScrollState()).safeDrawingPadding().padding(bottom = 24.dp)) {
        Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(Icons.back, "Back", onBack)
            Heading("Settings")
        }

        Group("On this phone")
        steps().forEach { step -> Setup(step, remember(changes) { context.isDone(step) }) }
        if (canCopyByItself && remember(changes) { context.isDone(Step.COPYING) }) Line("Android's message about it", "Each time you copy, Android says that MyFileShare pasted from your clipboard. You can switch that off under Privacy.", "Open") {
            context.tryScreens(Intent(ACTION_PRIVACY_SETTINGS))
        }
        if (!canCopyByItself) Line("Copy without the extra tap", "The version of this app that you install from your laptop, with a cable, notices by itself that you copied something.")

        Group("Laptops")
        now.computers.forEach { Line(it.name, com.zidarc.myfileshare.status(it), "Disconnect") { leaving = it } }
        Line("Another laptop", problem.ifEmpty { "Open MyFileShare on it and scan its code." }, "Scan") { context.scan { problem = it } }

        Group("About")
        Line("Something doesn't work?", "The log says what the app did and when. It never contains what you sent.", "Share") {
            val log = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, context.shared(Diary.file)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(log, null))
        }
        Line("Version ${BuildConfig.VERSION_NAME}", "")
    }
    leaving?.let { computer ->
        AlertDialog(
            onDismissRequest = { leaving = null }, containerColor = look.surface, titleContentColor = look.ink, textContentColor = look.muted, shape = Panel,
            title = { Text("Disconnect ${computer.name}?", style = Type.title) },
            text = { Text("Nothing goes back and forth any more until you scan its code again. Files you received stay.", style = Type.body) },
            confirmButton = { Button("Disconnect") { context.app.engine.unpair(computer.id); leaving = null } },
            dismissButton = { Button("Keep it", kind = Look.QUIET) { leaving = null } },
        )
    }
}

@Composable private fun Group(name: String) = Text(name, Modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 4.dp).semantics { heading() }, look.ink, style = Type.strong)

@Composable private fun Setup(step: Step, done: Boolean) {
    val open = opener(step)
    if (done) Line(step.title, "Done", null, true) else Line(step.title, step.why, step.button, onClick = open)
}

/** One setting: what it is, why, and what can be done. */
@Composable private fun Line(title: String, text: String, button: String? = null, done: Boolean = false, onClick: () -> Unit = {}) = Column {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = look.ink, style = Type.body)
            if (text.isNotEmpty()) Text(text, color = if (done) look.good else look.muted, style = Type.label)
        }
        if (button != null) Button(button, onClick = onClick)
        if (done) Icon(Icons.tick, null, Modifier.padding(end = 12.dp).size(24.dp), look.good)
    }
    HorizontalDivider(Modifier.padding(start = 16.dp), color = look.line)
}
