package com.zidarc.myfileshare.core

import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONException
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.util.concurrent.Future

private const val FIRST_WAIT = 1_000L
private const val MAX_WAIT = 60_000L

/** Another device uses our pairing (a copied phone, for example). Without a pause the two would kick each other out forever. */
private const val REPLACED_WAIT = 60_000L
private const val REPLACED = 4000
private const val PONG_WITHIN = 10_000L

/** The connection to the relay for one key: always on, reconnects by itself. Everything here runs on the engine's thread. */
internal class Relay(private val engine: Engine, private val hub: String, private val key: String, private val kind: Kind, private val owner: Owner) {
    var online = false
        private set

    /** Worth keeping the processor awake for: about to work, or to fail. */
    val busy get() = pong != null || (!online && !closed && engine.hasNetwork && failures < 4)

    val rest = Rest()
    private var socket: WebSocket? = null
    private var since = 0L
    private var failures = 0
    private var retry: Future<*>? = null
    private var pong: Future<*>? = null
    private var heard = 0L
    private var closed = false
    private var link: Link? = null
    private var nonce = random(16)

    /**
     * Their nonces we already combined with ours. The same two again would give the same keys again, and AES-GCM is broken the
     * moment a key and a counter repeat. A relay that turned bad could try that by replaying an old hello.
     */
    private val met = mutableSetOf<String>()

    fun connect() {
        retry?.cancel(false)
        if (closed || socket != null || !engine.hasNetwork) return
        since = now()
        val listener = object : WebSocketListener() {
            // Events of a connection we already gave up on don't count.
            private fun on(from: WebSocket, action: () -> Unit) = engine.step { if (from === socket) action() }
            override fun onOpen(webSocket: WebSocket, response: Response) = on(webSocket) {
                online = true
                rest.alive()
                engine.log("$kind connected")
                engine.changed()
            }
            override fun onMessage(webSocket: WebSocket, text: String) = on(webSocket) { onText(text) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = on(webSocket) { onFrame(bytes.toByteArray()) }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = on(webSocket) { lost("closed with $code", replaced = code == REPLACED) }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = on(webSocket) { lost(t.toString()) }
        }
        socket = engine.http.newWebSocket(Request.Builder().url("$hub/ws?room=${room(key)}&role=phone").build(), listener)
    }

    /** Is the connection still good? If there is none, tries again now. */
    fun check() {
        val open = socket
        if (open == null) {
            failures = 0
            connect()
        } else if (online && pong == null) {
            open.send("ping")
            awaitPong()
        }
    }

    private fun awaitPong() {
        val since = now()
        pong = engine.later(PONG_WITHIN / engine.config.hurry) {
            if (heard > since) return@later awaitPong() // it works, but the answer waits behind what is moving
            rest.dead()
            lost("no answer")
        }
    }

    /** The phone is on another network. The old connection can't work any more, so don't wait to find out. */
    fun restart() {
        if (socket != null) lost("another network")
        rest.reset()
        failures = 0
        connect()
    }

    /** Says what is queued, then ends for good. */
    fun close() {
        closed = true
        retry?.cancel(false)
        pong?.cancel(false)
        socket?.close(1000, null)
        socket = null
        online = false
        drop()
    }

    private fun lost(why: String, replaced: Boolean = false) {
        engine.log("$kind lost: $why")
        socket?.cancel()
        socket = null
        online = false
        pong?.cancel(false)
        pong = null
        drop()
        if (now() - since > MAX_WAIT) failures = 0 // it worked for a while, so this is a new problem
        retry = engine.later(if (replaced) REPLACED_WAIT else minOf(FIRST_WAIT shl failures, MAX_WAIT)) { connect() }
        failures = minOf(failures + 1, 10)
        engine.changed()
    }

    private fun drop() {
        val old = link ?: return
        link = null
        owner.closed(old)
    }

    private fun onText(text: String) {
        pong?.cancel(false)
        pong = null
        rest.alive()
        val news = try { JSONObject(text) } catch (_: JSONException) { return } // "pong"
        if (news.optString("type") != "peer") return
        drop()
        if (news.optBoolean("online")) {
            nonce = random(16)
            met.clear()
            socket?.send(Hello.frame(nonce).toByteString())
        }
    }

    private fun onFrame(frame: ByteArray) {
        rest.alive()
        heard = now()
        val hello = Hello.parse(frame)
        if (hello == null) {
            val open = link ?: return
            val plain = try { open.open(frame) } catch (_: GeneralSecurityException) { return lost("a frame that doesn't open") }
            if (plain != null) owner.heard(open, plain)
            return
        }
        if (hex(hello.nonce) in met) return
        if (hello.version != VERSION) return owner.outdated()
        if (met.size == 16) return lost("too many hellos") // nobody restarts that often without a new "peer online"
        met += hex(hello.nonce)
        drop()
        lateinit var new: Link
        new = Link(kind, session(key, Role.PHONE, nonce, hello.nonce), out = { socket?.send(it.toByteString()) }, hangUp = {
            if (link === new) {
                link = null
                lost("given up")
            }
        })
        link = new
        owner.opened(new)
    }
}
