package com.zidarc.myfileshare

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.zidarc.myfileshare.core.Engine
import com.zidarc.myfileshare.core.Event
import com.zidarc.myfileshare.core.Invitation
import com.zidarc.myfileshare.core.Snapshot
import com.zidarc.myfileshare.core.localAddresses
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.IOException

private const val HUB = "https://myfileshare.myfileshare-hub.workers.dev"

/** One engine for the whole app. It lives as long as the process does, and [LinkService] keeps the process alive. */
class App : Application() {
    lateinit var engine: Engine
        private set
    lateinit var presence: Presence
        private set
    lateinit var notices: Notices
        private set
    private val latest = MutableStateFlow<Snapshot?>(null)

    /** What the user calls this phone. */
    val name by lazy { Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: Build.MODEL }

    /** Null until the engine has read what it saved. */
    val state = latest.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        Diary.open(this)
        Diary.note("started, version ${BuildConfig.VERSION_NAME} ${BuildConfig.FLAVOR} on ${Build.MODEL}, Android ${Build.VERSION.SDK_INT}")
        notices = Notices(this)
        val config = Engine.Config(
            name, BuildConfig.VERSION_NAME, File(filesDir, "state.json"), Downloads(this), addresses = ::addresses,
            protect = Vault::seal, unprotect = Vault::open, onWifi = { try { presence.wifi?.bindSocket(it) } catch (_: IOException) {} }, // it just went away, and we'll hear about it
        )
        engine = Engine(config, ::onEvent)
        presence = Presence(this)
        engine.start()
        presence.start()
    }

    /** The code on the laptop: scanned here, or a link from the camera app or our website. False if it is something else. */
    fun join(link: String): Boolean {
        val uri = Uri.parse(link)
        // The website's button puts it in another form, because Android doesn't pass on what is behind a #.
        val invitation = (if (uri.scheme == "myfileshare" && uri.isHierarchical) Invitation(uri.getQueryParameter("hub").orEmpty(), uri.getQueryParameter("k").orEmpty()) else Invitation.parse(link)) ?: return false
        // Any website can make such a link, so it doesn't get to choose the relay.
        val ours = invitation.hub == HUB || BuildConfig.DEBUG && invitation.hub.startsWith("http://127.0.0.1:")
        if (!ours || !invitation.valid) return false
        engine.invited(invitation)
        return true
    }

    /** An emulator isn't reachable at the address it knows, so tests tell it another one. */
    private fun addresses() = (if (BuildConfig.DEBUG) Settings.Global.getString(contentResolver, "mfs_address") else null)?.let(::listOf) ?: localAddresses()

    /** Called on the engine's thread. */
    private fun onEvent(event: Event) {
        when (event) {
            is Event.Changed -> {
                val before = latest.value
                latest.value = event.snapshot
                if (before == null) sweepOutbox(event.snapshot)
                if (before?.computers?.map { it.id to it.name } != event.snapshot.computers.map { it.id to it.name }) publishShortcuts(event.snapshot.computers)
                presence.show(event.snapshot)
                LinkService.show(this, event.snapshot)
            }
            is Event.Busy -> presence.busy(event.busy)
            is Event.Clip -> putOnClipboard(event.text)
            is Event.ClipImage -> putOnClipboard(listOf(shared(File(event.ref))))
            is Event.Received -> received(event)
            is Event.Failed -> notices.failed(event.item)
            is Event.Paired -> Diary.note("paired")
            is Event.Unpaired -> notices.unpaired(event.computer)
            is Event.Log -> Diary.note(event.line)
        }
    }

    /** Something the user sent here on purpose: ready to paste if it can be pasted, and one tap away. */
    private fun received(event: Event.Received) {
        val text = event.items.first().text
        val files = event.items.mapNotNull { it.ref }.map(Uri::parse)
        val pictures = files.filter { contentResolver.getType(it)?.startsWith("image/") == true }
        if (text != null) putOnClipboard(text) else if (pictures.isNotEmpty()) putOnClipboard(pictures)
        notices.received(event.computer, event.items)
    }
}

val Context.app get() = applicationContext as App

/** Lets another app read one of our own files. */
fun Context.shared(file: File): Uri = FileProvider.getUriForFile(this, "$packageName.files", file)
