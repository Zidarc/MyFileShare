package com.zidarc.myfileshare.core

import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.Future
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Progress is shown at most this often. */
private const val SHOW_EVERY = 150L

/** Milliseconds that stand still while the phone sleeps, so nothing runs out just because it slept. */
internal fun now() = System.nanoTime() / 1_000_000

sealed interface Event {
    /** Something is different. */
    data class Changed(val snapshot: Snapshot) : Event
    data class Paired(val computer: String) : Event
    data class Unpaired(val computer: String) : Event

    /** An automatic clipboard copy from the computer. */
    data class Clip(val text: String) : Event
    data class ClipImage(val ref: String) : Event

    /** Finished: one text, one file, or all files of a batch. */
    data class Received(val computer: String, val items: List<Item>) : Event
    data class Failed(val item: Item) : Event

    /** Whether the processor must stay awake, because something is moving or we are reconnecting. */
    data class Busy(val busy: Boolean) : Event
    data class Log(val line: String) : Event
}

/** What a screen shows. */
data class Snapshot(val computers: List<Computer> = emptyList(), val joining: Joining? = null)

data class Computer(
    val id: String, val name: String, val os: String, val link: Connection, val outdated: Boolean,
    /** Big files wait, because this connection costs money. */
    val metered: Boolean,
    /** Newest first. */
    val items: List<Item>,
)

enum class Connection { WIFI, INTERNET, AWAY, OFFLINE }

/** The pairing that is going on. */
data class Joining(val step: Step, val computer: String? = null) {
    enum class Step { LOOKING, ASK, CONNECTING, EXPIRED, OFFLINE, OUTDATED, FAILED }
}

/**
 * The phone's side of MyFileShare: stays connected to the paired computers and moves things both ways. All of its state lives on
 * one thread, so nothing here needs locks. `emit` is called on that thread too, so it must be quick.
 */
class Engine(internal val config: Config, internal val emit: (Event) -> Unit) {
    class Config(
        val name: String, val version: String, val state: File, val inbox: Inbox, val port: Int = 47530, val addresses: () -> List<String> = ::localAddresses,
        /** Encrypts the pairing keys for the disk, in a way only this phone can undo. */
        val protect: (ByteArray) -> ByteArray, val unprotect: (ByteArray) -> ByteArray?,
        /** Makes a socket use the Wi-Fi, even if that has no internet and Android would rather use mobile data. */
        val onWifi: (DatagramSocket) -> Unit = {},
        /** Tests divide the time limits by this. */
        val hurry: Int = 1,
    )

    internal val inbox get() = config.inbox

    /** Our frames are encrypted, so compressing them would only cost battery: don't offer it. */
    internal val http = OkHttpClient.Builder().addInterceptor { it.proceed(it.request().newBuilder().removeHeader("Sec-WebSocket-Extensions").build()) }.build()

    private val loop = ScheduledThreadPoolExecutor(1) { Thread(it, "engine") }.apply {
        removeOnCancelPolicy = true
        rejectedExecutionHandler = ThreadPoolExecutor.DiscardPolicy() // what still arrives after stop() doesn't matter
    }
    private val peers = mutableListOf<Peer>()

    /** Computers whose key didn't open. Kept as they are, because a phone's key store can fail for a moment. */
    private val locked = mutableListOf<JSONObject>()
    private var lan: Lan? = null
    private var code: Code? = null
    internal var hasNetwork = true
        private set
    internal var metered = false
        private set
    private var dirty = false
    private var changed = true
    private var shown = 0L
    private var busy = false
    private var wake: Future<*>? = null

    /** The computers by the name they use on the Wi-Fi. Other threads read this, so it is replaced, never changed. */
    @Volatile internal var byLanId: Map<String?, Peer> = emptyMap()
        private set

    // --- What the app calls, from any thread ---

    fun start() = step {
        load()
        peers.forEach { it.relay.connect() }
        listen()
    }

    fun stop() {
        step {
            code?.relay?.close()
            peers.forEach { it.relay.close() }
            lan?.close()
            save()
        }
        loop.shutdown()
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    internal val running get() = !loop.isTerminated

    fun send(computer: String, text: String) = step { if (textFits(text)) byLanId[computer]?.send(text) }

    /** The files must be copies that belong to us: each is deleted as soon as the computer has it. */
    fun send(computer: String, files: List<File>) = step { byLanId[computer]?.send(files) ?: files.forEach { it.delete() } }

    /** The user copied something: put it on the clipboard of the computers. */
    fun copied(text: String) = step { if (textFits(text)) peers.forEach { it.copy(text) } }

    /**
     * The same for a picture, which only goes over Wi-Fi. The file must be ours: it is deleted afterwards.
     * shortcut: only one computer gets it; make a copy for each when somebody uses two at the same time.
     */
    fun copied(picture: File) = step {
        peers.filter { it.best()?.kind == Kind.WIFI }.maxByOrNull { it.seen }?.copy(picture) ?: picture.delete()
    }
    fun cancel(id: UUID) = step { peers.forEach { it.cancel(id) } }
    fun retry(id: UUID) = step { peers.forEach { it.retry(id) } }

    /** Don't wait for Wi-Fi. */
    fun force(id: UUID) = step { peers.forEach { it.force(id) } }

    /** Takes everything that is finished off the list. Received files stay. */
    fun clear(computer: String) = step { byLanId[computer]?.clear() }

    /** The default network changed. `moved`: it is another one than before, so old connections can't work any more. */
    fun network(available: Boolean, metered: Boolean, moved: Boolean) = step {
        val back = available && !hasNetwork
        hasNetwork = available
        this.metered = metered
        if (available && (moved || back)) {
            peers.forEach(Peer::moved)
            code?.relay?.restart()
        }
        peers.forEach(Peer::tellInfo)
        changed()
    }

    /** The phone joined or left a Wi-Fi, even one without internet: help the computers find it. */
    fun addressesChanged() = step {
        lan?.listenForProbes()
        peers.forEach(Peer::tellInfo)
    }

    /** Call [check] when this many milliseconds passed, even if the phone sleeps. */
    val rest: Long get() = byLanId.values.minOfOrNull { it.relay.rest.millis } ?: Rest.LONG

    /** Are the connections still good? Called when somebody looks, and now and then to keep them alive. */
    fun check() = step { peers.forEach(Peer::check) }

    /** A QR code was scanned. Connects, then waits for `accept`. */
    fun invited(invitation: Invitation) = step {
        code?.relay?.close()
        code = Code(invitation).also { it.relay.connect() }
        changed()
    }

    fun accept() = step { code?.accept() }

    fun dismiss() = step {
        code?.relay?.close()
        code = null
        changed()
    }

    fun unpair(computer: String) = step { byLanId[computer]?.let { remove(it, bye = true) } }

    // --- For the parts ---

    /** Runs something on the engine's thread, and then everything that follows from it. */
    internal fun step(action: () -> Unit) {
        loop.execute {
            try {
                action()
                peers.toList().forEach { it.onTime(); it.pump() }
                settle()
            } catch (e: Exception) {
                log("BUG: ${e.stackTraceToString()}") // keep running: the rest of the state is still good
            }
        }
    }

    internal fun later(millis: Long, action: () -> Unit): Future<*> = loop.schedule({ step(action) }, millis, TimeUnit.MILLISECONDS)
    internal fun log(line: String) = emit(Event.Log(line))
    internal fun changed() { changed = true }
    internal fun dirty() { dirty = true; changed = true }

    internal fun info() = message(
        "info", "name" to config.name, "os" to "android", "app" to config.version, "metered" to metered,
        "port" to lan?.port, "ips" to JSONArray(config.addresses()),
    )

    internal fun knock(ips: List<InetAddress>) { lan?.knock(ips) }

    internal fun unpaired(peer: Peer) {
        remove(peer, bye = false)
        emit(Event.Unpaired(peer.name))
    }

    // --- Inside ---

    private fun load() {
        if (!config.state.exists()) return
        try {
            val computers = JSONObject(config.state.readText()).getJSONArray("computers")
            for (i in 0 until computers.length()) computers.getJSONObject(i).let { json -> Peer.from(this, json)?.let(peers::add) ?: locked.add(json) }
            if (locked.isNotEmpty()) log("${locked.size} pairing(s) can't be opened on this phone")
        } catch (e: JSONException) {
            // Keep the unreadable file for a look, and start fresh instead of not starting at all.
            log("could not read the state: ${e.javaClass.simpleName}") // its message may quote the file
            config.state.renameTo(File(config.state.path + ".broken"))
        }
        byLanId = peers.associateBy { it.id }
    }

    internal fun save() {
        dirty = false
        val new = File(config.state.path + ".new")
        try {
            FileOutputStream(new).use {
                it.write(JSONObject().put("computers", JSONArray(peers.map(Peer::toJson) + locked)).toString().toByteArray())
                it.fd.sync() // or a power cut could leave us with an empty file
            }
            if (!new.renameTo(config.state)) { // Windows, in tests, doesn't replace
                config.state.delete()
                new.renameTo(config.state)
            }
        } catch (e: IOException) {
            log("could not save: $e")
        }
    }

    /** Only while there is somebody to listen for. */
    private fun listen() {
        byLanId = peers.associateBy { it.id }
        if (peers.isEmpty()) {
            lan?.close()
            lan = null
        } else if (lan == null) {
            lan = Lan(this, config.port)
        }
    }

    private fun remove(peer: Peer, bye: Boolean) {
        peer.end(bye)
        peers -= peer
        listen()
        save()
        changed()
    }

    private fun settle() {
        if (dirty) save()
        val wakes = peers.mapNotNull { it.nextWake() }.toMutableList()
        val now = now()
        if (changed) {
            if (now >= shown + SHOW_EVERY) {
                changed = false
                shown = now
                emit(Event.Changed(snapshot()))
            } else {
                wakes += shown + SHOW_EVERY
            }
        }
        val isBusy = peers.any { it.busy } || code != null
        if (isBusy != busy) {
            busy = isBusy
            emit(Event.Busy(busy))
        }
        wake?.cancel(false)
        wake = wakes.minOrNull()?.let { later(maxOf(1, it - now)) {} }
    }

    private fun snapshot() = Snapshot(
        peers.sortedWith(compareBy<Peer> { it.best() == null }.thenByDescending { it.seen }).map { peer ->
            val link = when (peer.best()?.kind) {
                Kind.WIFI -> Connection.WIFI
                Kind.RELAY -> Connection.INTERNET
                else -> if (peer.relay.online) Connection.AWAY else Connection.OFFLINE
            }
            Computer(peer.id, peer.name, peer.os, link, peer.outdated, peer.metered, peer.slots.map { it.item }.filterNot { it.clip || it.gone }.reversed())
        },
        code?.let { Joining(it.step, it.computer) },
    )

    /** The pairing that is going on: the link has the key from the QR code and is good for nothing else. */
    private inner class Code(private val invitation: Invitation) : Owner {
        val relay = Relay(this@Engine, invitation.hub, invitation.key, Kind.CODE, this)
        var step = Joining.Step.LOOKING
            private set
        var computer: String? = null
            private set
        private var os = ""
        private var link: Link? = null
        private var exchange: Exchange? = null

        init {
            within(10_000, Joining.Step.LOOKING) { if (relay.online) Joining.Step.EXPIRED else Joining.Step.OFFLINE }
        }

        /** If it is still at this step after a while, something is wrong. */
        private fun within(millis: Long, during: Joining.Step, next: () -> Joining.Step) {
            later(millis) {
                if (code === this && step == during) step = next()
                changed()
            }
        }

        override fun opened(link: Link) {
            this.link = link
            link.send(info())
        }

        override fun closed(link: Link) { this.link = null }

        override fun outdated() {
            step = Joining.Step.OUTDATED
            changed()
        }

        override fun heard(link: Link, plain: ByteArray) {
            val m = if (plain.firstOrNull() == 0.toByte()) json(plain) else null
            when (m?.optString("t")) {
                "info" -> {
                    computer = m.optString("name")
                    os = m.optString("os")
                    if (exchange == null) step = Joining.Step.ASK
                }
                "paired" -> exchange?.finish(invitation.key, m.optString("pub"))?.let(::adopt)
            }
            changed()
        }

        /** The user agreed. */
        fun accept() {
            if (step != Joining.Step.ASK) return
            val mine = Exchange().also { exchange = it }
            step = Joining.Step.CONNECTING
            changed()
            link?.say("pair", "pub" to mine.public)
            within(15_000, Joining.Step.CONNECTING) { Joining.Step.FAILED }
        }

        private fun adopt(key: String) {
            val name = computer.orEmpty()
            // The same computer again, after it forgot us: the old pairing is dead.
            peers.filter { it.name == name && it.os == os }.forEach { remove(it, bye = true) }
            val peer = Peer(this@Engine, key, invitation.hub, name, os).apply { seen = System.currentTimeMillis() }
            peers += peer
            listen()
            save()
            peer.relay.connect()
            code = null
            relay.close()
            emit(Event.Paired(name))
        }
    }
}
