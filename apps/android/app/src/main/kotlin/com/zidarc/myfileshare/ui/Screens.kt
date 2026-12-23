package com.zidarc.myfileshare.ui

import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.zidarc.myfileshare.app
import com.zidarc.myfileshare.core.Joining
import com.zidarc.myfileshare.tryScreens

@Composable fun Screens() = Box(Modifier.fillMaxSize().background(look.bg)) {
    val app = LocalContext.current.app
    val state by app.state.collectAsState()
    val now = state ?: return@Box // for a few milliseconds after the app starts
    var settings by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(now.computers.isEmpty()) { if (now.computers.isEmpty()) settings = false } // the next laptop starts at the beginning
    val joining = now.joining
    when {
        joining != null -> Join(joining)
        now.computers.isEmpty() -> Connect()
        settings -> Settings(now) { settings = false }
        else -> Home(now) { settings = true }
    }
}

/** A sentence or two and what to do about it, in reach of the thumb. */
@Composable private fun Message(title: String, text: String, buttons: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f, fill = false).widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(top = 48.dp), Arrangement.spacedBy(12.dp)) {
            Heading(title, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text(text, color = look.muted, style = Type.body)
        }
        Column(Modifier.widthIn(max = 480.dp).padding(top = 24.dp), Arrangement.spacedBy(8.dp)) { buttons() }
    }

// --- Connect a laptop ---

@Composable private fun Connect() {
    var problem by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    Message("Connect your laptop", problem.ifEmpty { "Open MyFileShare on your laptop. It shows a code. Scan it once, and the two stay connected.\n\nNo code? Then your laptop still knows another phone, or this one from before. Tap Disconnect in its settings first." }) {
        Button("Scan the code", Modifier.fillMaxWidth(), Look.PRIMARY) { context.scan { problem = it } }
        if (problem.isNotEmpty()) Button("Open the camera", Modifier.fillMaxWidth()) { context.tryScreens(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)) }
    }
}

/** Google's scanner, which needs no camera permission. */
fun Context.scan(problem: (String) -> Unit) {
    val options = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
    GmsBarcodeScanning.getClient(this, options).startScan()
        .addOnSuccessListener { code -> if (!app.join(code.rawValue.orEmpty())) problem("That was another code. Scan the one MyFileShare shows on your laptop.") }
        .addOnFailureListener { problem("The scanner isn't ready on this phone. Open the camera, point it at the code on your laptop and tap the link.") }
}

@Composable private fun Join(joining: Joining) {
    val context = LocalContext.current
    val engine = context.app.engine
    val laptop = joining.computer?.ifEmpty { null } ?: "your laptop"
    BackHandler { engine.dismiss() }
    val again: @Composable () -> Unit = {
        Button("Scan the code", Modifier.fillMaxWidth(), Look.PRIMARY) { context.scan {} }
        Button("Cancel", Modifier.fillMaxWidth(), Look.QUIET) { engine.dismiss() }
    }
    when (joining.step) {
        Joining.Step.LOOKING -> Message("Looking for your laptop", "This takes a moment.") { Button("Cancel", Modifier.fillMaxWidth(), Look.QUIET) { engine.dismiss() } }
        Joining.Step.ASK -> Message("Connect to $laptop?", "Your laptop now says that ${context.app.name} found it. If it doesn't, this code is somebody else's, so tap Cancel.\n\nOnce connected, the two can send each other files, and what you copy on one can be pasted on the other.") {
            Button("Connect", Modifier.fillMaxWidth(), Look.PRIMARY) { engine.accept() }
            Button("Cancel", Modifier.fillMaxWidth(), Look.QUIET) { engine.dismiss() }
        }
        Joining.Step.CONNECTING -> Message("Connecting to $laptop", "This takes a moment.") { Button("Cancel", Modifier.fillMaxWidth(), Look.QUIET) { engine.dismiss() } }
        Joining.Step.EXPIRED -> Message("This code is too old", "Your laptop shows a new one every few minutes. Scan the one it shows now.", again)
        Joining.Step.OFFLINE -> Message("No internet on this phone", "It is needed once, to connect your laptop. Switch it on, then scan the code again.", again)
        Joining.Step.OUTDATED -> Message("One of the two apps is too old", "Update MyFileShare on both, then scan the code again.", again)
        Joining.Step.FAILED -> Message("That didn't work", "Your laptop didn't answer. Make sure MyFileShare is still open on it, then scan the code again.", again)
    }
}
