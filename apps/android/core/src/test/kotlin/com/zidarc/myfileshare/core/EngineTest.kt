package com.zidarc.myfileshare.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val KEY = "a key for tests"

/** A computer that says exactly what a test wants, honest or not, over a direct connection. */
private class Laptop(port: Int, version: Int = VERSION, prove: Boolean = true) {
    val socket = Socket("127.0.0.1", port).apply { soTimeout = 15_000 }
    private val from = DataInputStream(socket.getInputStream())
    private val into = DataOutputStream(socket.getOutputStream())
    val sealer: Sealer
    private val opener: Opener

    init {
        val mine = random(16)
        put(byteArrayOf(0) + JSONObject().put("v", version).put("n", b64(mine)).put("id", lanId(KEY)).toString().toByteArray())
        val theirs = Hello.parse(take())!!.nonce
        session(KEY, Role.LAPTOP, mine, theirs).let { (seal, open) -> sealer = seal; opener = open }
        if (prove) {
            say("info", "name" to "Test laptop", "os" to "test")
            assertEquals("info", hear().getString("t"))
        }
    }

    fun put(frame: ByteArray) {
        into.writeInt(frame.size)
        into.write(frame)
    }
    private fun take() = ByteArray(from.readInt()).also(from::readFully)
    fun plain() = opener.open(take())!!
    fun say(type: String, vararg fields: Pair<String, Any?>) = put(sealer.seal(message(type, *fields)))
    fun chunk(id: UUID, at: Long, data: ByteArray) = put(sealer.seal(Chunk.make(id, at, data.size).also { data.copyInto(it, Chunk.HEADER) }))

    /** The next message. */
    fun hear() = json(plain())!!

    /** The same, but pieces of files may come first. */
    fun hearAmongPieces() = generateSequence { plain() }.first { it[0] == 0.toByte() }.let { json(it)!! }
    fun offer(id: UUID, name: String, size: Long, vararg more: Pair<String, Any?>) = say("file", "id" to id, "name" to name, "size" to size, *more)
}

/** A relay on slow internet: its answer to "still there?" comes late, because pieces of a file are on their way before it. */
private class SlowRelay {
    private val server = ServerSocket(0)
    val url = "http://127.0.0.1:${server.localPort}"
    val connections = AtomicInteger()

    init {
        thread(isDaemon = true) {
            while (true) server.accept().let { connections.incrementAndGet(); thread(isDaemon = true) { try { talk(it) } catch (_: IOException) {} } }
        }
    }

    private fun talk(socket: Socket) {
        val request = socket.getInputStream().bufferedReader().lineSequence().takeWhile { it.isNotEmpty() }.toList()
        val key = request.first { it.startsWith("Sec-WebSocket-Key", ignoreCase = true) }.substringAfter(": ")
        val proof = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        val out = socket.getOutputStream()
        out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $proof\r\n\r\n".toByteArray())
        repeat(20) {
            out.write(byteArrayOf(0x82.toByte(), 2, 1, 9)) // a sealed frame
            Thread.sleep(200)
        }
        out.write(byteArrayOf(0x81.toByte(), 4) + "pong".toByteArray())
        Thread.sleep(60_000)
    }
}

/** The engine against a computer that misbehaves. Two well-behaved ones are in [InteropTest]. */
class EngineTest {
    private val port = freePort()

    /** Already paired with [KEY]. Without a relay, everything goes directly. */
    private fun phone(copied: Boolean = false, relay: String = "http://127.0.0.1:1"): Phone {
        val dir = Files.createTempDirectory("mfs-phone").toFile()
        val computer = JSONObject().put("key", b64(flip(KEY.toByteArray()))).put("hub", relay).put("name", "Laptop").put("os", "test").put("items", JSONArray())
        File(dir, "state.json").writeText(JSONObject().put("computers", JSONArray(listOf(computer))).toString())
        return Phone(dir, port, if (copied) { _ -> null } else ::flip).also { phone -> if (!copied) phone.until("the computer") { it.computers.size == 1 } }
    }

    private fun with(phone: Phone, test: (Phone) -> Unit) = try { test(phone) } finally { phone.delete() }

    @Test fun `a file is put together only from pieces that fit`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        val id = UUID.randomUUID()
        laptop.offer(id, "..\\..\\Startup\\a.txt", 10)
        laptop.chunk(id, 5, "wrong".toByteArray()) // a gap
        laptop.chunk(id, 0, "hello".toByteArray())
        assertEquals(5, laptop.hear().getInt("at"))
        laptop.chunk(id, 0, "again".toByteArray()) // already have it
        laptop.chunk(id, 5, "too long".toByteArray())
        laptop.chunk(UUID.randomUUID(), 0, "whose?".toByteArray())
        laptop.chunk(id, 5, "world".toByteArray())
        assertEquals("done", laptop.hear().getString("t"))
        val item = phone.event<Event.Received>().items.single()
        assertEquals("a.txt", item.name)
        assertEquals("helloworld", File(item.ref!!).readText())
        assertEquals(phone.downloads, File(item.ref).parentFile)
        laptop.offer(id, "a.txt", 10) // it didn't hear our "done"
        assertEquals("done", laptop.hear().getString("t"))
    }

    @Test fun `what can't be received is refused with a reason`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        laptop.offer(UUID.randomUUID(), "huge.iso", DISK + 1)
        assertEquals("no space", laptop.hear().getString("why"))
        assertEquals("ping", laptop.hear().getString("t"))
        assertEquals("no space", phone.event<Event.Failed>().item.why)
        laptop.offer(UUID.randomUUID(), "strange", -5)
        assertEquals("failed", laptop.hear().getString("why"))
        assertTrue(phone.downloads.list().isNullOrEmpty())
    }

    @Test fun `sends a file at the pace of the receiver and deletes its copy afterwards`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        val photo = noise(9_000_000)
        val copy = phone.outgoing("photo.jpg", photo)
        phone.engine.send(phone.now.computers[0].id, listOf(copy))
        val offer = laptop.hear()
        assertEquals("photo.jpg", offer.getString("name"))
        val id = offer.uuid("id")!!
        val got = java.io.ByteArrayOutputStream()
        while (got.size() < photo.size) {
            // Take everything that comes without an answer: it must stop at the window.
            laptop.socket.soTimeout = 500
            val before = got.size()
            try {
                while (true) laptop.plain().let { got.write(it, Chunk.HEADER, it.size - Chunk.HEADER) }
            } catch (_: SocketTimeoutException) {}
            assertTrue(got.size() - before in 1..Kind.WIFI.window.toInt() + MAX_CHUNK)
            laptop.say("ack", "id" to id, "at" to got.size())
        }
        assertContentEquals(photo, got.toByteArray())
        assertTrue(copy.exists())
        laptop.say("done", "id" to id)
        phone.until("done") { it.computers[0].items.single().state == State.DONE }
        assertFalse(copy.exists())
    }

    @Test fun `only the newest copy goes to the computer`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        phone.until("Wi-Fi") { it.computers[0].link == Connection.WIFI }
        val old = phone.outgoing("old.png", noise(9_000_000)) // more than what is on its way at once
        phone.engine.copied(old)
        val id = laptop.hear().uuid("id")!!
        phone.engine.copied("newer")
        assertEquals("newer", laptop.hearAmongPieces().getString("text"))
        val end = laptop.hearAmongPieces()
        assertEquals("stop" to id, end.getString("t") to end.uuid("id"))
        assertFalse(old.exists())
    }

    @Test fun `copied pictures take no place in the list, and each is taken once`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        fun done() = assertEquals("done", laptop.hear().getString("t"))
        laptop.say("text", "id" to UUID.randomUUID(), "text" to "keep me")
        done()
        repeat(105) {
            val id = UUID.randomUUID()
            laptop.offer(id, "$it.png", 3, "clip" to true)
            laptop.chunk(id, 0, "abc".toByteArray())
            done()
            if (it % 10 == 0) { // it didn't hear our "done"
                laptop.offer(id, "$it.png", 3, "clip" to true, "resume" to true)
                done()
            }
        }
        laptop.say("text", "id" to UUID.randomUUID(), "text" to "and me")
        done()
        phone.until("both texts") { it.computers[0].items.map { item -> item.text } == listOf("and me", "keep me") }
        assertEquals(105, phone.events.count { it is Event.ClipImage })
    }

    @Test fun `a file that was cancelled here while the computer was away doesn't come back`() = with(phone()) { phone ->
        val id = UUID.randomUUID()
        Laptop(port).run {
            offer(id, "film.mp4", 100)
            chunk(id, 0, noise(50))
            assertEquals("ack", hear().getString("t"))
            socket.close()
        }
        phone.until("the end of the link") { it.computers[0].link != Connection.WIFI }
        phone.engine.cancel(id)
        phone.engine.clear(phone.now.computers[0].id)
        phone.until("an empty list") { it.computers[0].items.isEmpty() }
        val back = Laptop(port)
        back.offer(id, "film.mp4", 100, "resume" to true)
        assertEquals("stop", back.hear().getString("t"))
        assertTrue(phone.downloads.list().isNullOrEmpty())
    }

    @Test fun `cancelling on a connection that is already dead counts too`() = with(phone()) { phone ->
        val computer = phone.now.computers[0].id
        val theirs = UUID.randomUUID()
        Laptop(port).run { // it says nothing more after this
            offer(theirs, "theirs.mp4", 100)
            chunk(theirs, 0, noise(50))
        }
        phone.until("half of it") { it.computers[0].items.single().moved == 50L }
        phone.engine.send(computer, listOf(phone.outgoing("ours.mp4", noise(100))))
        val ours = phone.until("ours on its way") { it.computers[0].items[0].run { sent && state == State.MOVING } }.computers[0].items[0].id
        phone.engine.cancel(theirs)
        phone.engine.cancel(ours)
        phone.engine.clear(computer)
        phone.until("an empty list") { it.computers[0].items.isEmpty() }
        phone.until("the end of the link") { it.computers[0].link != Connection.WIFI }

        val back = Laptop(port)
        fun isTold(id: UUID) {
            back.hear().let { assertEquals("stop" to id, it.getString("t") to it.uuid("id")) }
            assertEquals("ping", back.hear().getString("t"))
            back.say("pong")
        }
        isTold(ours)
        back.offer(theirs, "theirs.mp4", 100, "resume" to true)
        isTold(theirs)
        // Now they know, so nothing about it has to stay on the disk.
        val end = now() + 5_000
        while (".mp4" in phone.state.readText()) assertTrue(now() < end, "still remembers it").also { Thread.sleep(10) }
    }

    @Test fun `what was cancelled can be sent after all, if there is something left to send`() = with(phone()) { phone ->
        val computer = phone.now.computers[0].id
        phone.engine.send(computer, "changed my mind twice")
        phone.engine.send(computer, listOf(phone.outgoing("a.txt", noise(10))))
        phone.until("both waiting") { it.computers[0].items.size == 2 }.computers[0].items.forEach { phone.engine.cancel(it.id) }
        val (file, text) = phone.until("both cancelled") { it.computers[0].items.all { item -> item.state == State.STOPPED } }.computers[0].items
        assertEquals(listOf(false, true), listOf(file.again, text.again)) // our copy of the file is deleted
        phone.engine.retry(file.id)
        repeat(2) { phone.engine.retry(text.id) } // a double tap
        assertEquals("changed my mind twice", Laptop(port).hear().getString("text"))
        phone.until("each once") { it.computers[0].items.size == 2 }
    }

    @Test fun `slow internet is not mistaken for none`() {
        val relay = SlowRelay()
        with(phone(relay = relay.url)) { phone ->
            phone.until("the relay") { it.computers[0].link == Connection.AWAY }
            phone.engine.check()
            Thread.sleep(3_500)
            assertEquals(1, relay.connections.get(), "gave up on a connection that works")
        }
    }

    @Test fun `strangers can't keep the computer out`() = with(phone()) { phone ->
        val silent = List(40) { Socket("127.0.0.1", port) }
        val pretending = List(20) { Laptop(port, prove = false) } // they overheard the id, but don't have the key
        val laptop = Laptop(port)
        laptop.say("text", "id" to UUID.randomUUID(), "text" to "still here")
        assertEquals("still here", phone.event<Event.Received>().items.single().text)
        phone.until("Wi-Fi") { it.computers[0].link == Connection.WIFI }
        (silent + pretending.map { it.socket }).forEach { it.close() }
    }

    @Test fun `somebody who talks slowly is cut off`() = with(phone()) {
        Socket("127.0.0.1", port).use { socket ->
            val start = now()
            assertFailsWith<IOException> {
                socket.getOutputStream().write(byteArrayOf(0, 0, 4, 0))
                while (now() < start + 12_000) {
                    Thread.sleep(100)
                    socket.getOutputStream().write(1)
                }
            }
            assertTrue(now() - start in 800..3_000)
        }
    }

    @Test fun `a damaged frame ends the connection and a foreign one doesn't`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        laptop.put(byteArrayOf(1, 9, 9, 9, 9) + noise(40)) // from an older session
        laptop.say("ping")
        assertEquals("pong", laptop.hear().getString("t"))
        laptop.put(laptop.sealer.seal(message("ping")).also { it[it.size - 1] = (it.last() + 1).toByte() })
        assertFailsWith<EOFException> { laptop.hear() }
        phone.until("the end of the link") { it.computers[0].link != Connection.WIFI }
    }

    @Test fun `a computer that goes silent in the middle of a file is noticed`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        val id = UUID.randomUUID()
        laptop.offer(id, "video.mp4", 100)
        laptop.chunk(id, 0, noise(50))
        assertEquals("ack", laptop.hear().getString("t"))
        phone.event<Event.Busy> { it.busy }
        assertEquals("ping", laptop.hear().getString("t")) // after a while: still there?
        assertFailsWith<EOFException> { laptop.hear() } // after another while
        phone.event<Event.Busy> { !it.busy } // the processor may sleep again
        assertEquals(State.WAITING, phone.now.computers[0].items.single().state)

        val back = Laptop(port)
        back.offer(id, "video.mp4", 100, "resume" to true)
        assertEquals(50, back.hear().getInt("at"))
    }

    @Test fun `an app that is too old or too new is told apart from one that is away`() = with(phone()) { phone ->
        assertFailsWith<EOFException> { Laptop(port, version = 2) }
        phone.until("outdated") { it.computers[0].outdated }
        Laptop(port)
        phone.until("fine again") { !it.computers[0].outdated }
    }

    @Test fun `answers only its own computer when asked on the network`() = with(phone()) {
        DatagramSocket().use { socket ->
            socket.soTimeout = 1_000
            fun ask(key: String): Int? {
                val nonce = random(16)
                val question = probeAsk(key, nonce)
                socket.send(DatagramPacket(question, question.size, InetAddress.getLoopbackAddress(), port))
                val answer = DatagramPacket(ByteArray(64), 64)
                try { socket.receive(answer) } catch (_: SocketTimeoutException) { return null }
                assertContentEquals(probeAnswer(key, nonce, port), answer.data.copyOf(answer.length))
                return answer.length
            }
            assertEquals(22, ask(KEY))
            assertNull(ask("somebody else"))
        }
    }

    @Test fun `a copy of the phone's data is worth nothing on another phone`() = with(phone(copied = true)) { phone ->
        phone.engine.send("nobody", "hi")
        Thread.sleep(300)
        assertTrue(phone.now.computers.isEmpty())
        assertFailsWith<IOException> { Laptop(port) } // nobody listens
        // But if it was only a hiccup of this phone's key store, the pairing is still there next time.
        phone.restarted().until("the computer again") { it.computers.size == 1 }.also { phone.engine.stop() }
    }

    @Test fun `a computer can only name addresses of a home network`() {
        val said = JSONArray(listOf("192.168.1.37", "8.8.8.8", "127.0.0.1", "router.local", "10.0.0.5", "300.1.1.1", ""))
        assertEquals(listOf("192.168.1.37", "10.0.0.5"), privateAddresses(said).map { it.hostAddress })
    }

    @Test fun `the pause between checks grows while it works and shrinks when a connection died`() {
        var now = 0L
        val rest = Rest { now }
        assertEquals(Rest.SHORT, rest.millis)
        repeat(3) { now += 1000; rest.alive() } // busy: says nothing about silence
        assertEquals(Rest.SHORT, rest.millis)
        now += rest.millis; rest.alive()
        assertEquals(Rest.SHORT * 3 / 2, rest.millis)
        repeat(9) { now += rest.millis; rest.alive() }
        assertEquals(Rest.LONG, rest.millis)
        now += rest.millis; rest.dead()
        assertEquals(Rest.LONG * 2 / 3, rest.millis)
        repeat(9) { now += rest.millis; rest.alive() }
        assertEquals(Rest.LONG * 2 / 3, rest.millis, "doesn't try what failed")
        rest.reset()
        assertEquals(Rest.SHORT, rest.millis)
    }

    @Test fun `the list stays short, and the key is never on the disk`() = with(phone()) { phone ->
        val laptop = Laptop(port)
        repeat(130) { laptop.say("text", "id" to UUID.randomUUID(), "text" to "number $it") }
        repeat(130) { assertEquals("done", laptop.hear().getString("t")) }
        phone.until("a short list") { it.computers[0].items.size == 100 && it.computers[0].items[0].text == "number 129" }
        assertFalse(KEY in phone.state.readText() || b64(KEY.toByteArray()) in phone.state.readText())
    }
}
