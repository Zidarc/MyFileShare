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
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.UUID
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
    fun offer(id: UUID, name: String, size: Long, vararg more: Pair<String, Any?>) = say("file", "id" to id, "name" to name, "size" to size, *more)
}

/** The engine against a computer that misbehaves. Two well-behaved ones are in [InteropTest]. */
class EngineTest {
    private val port = freePort()

    /** Already paired with [KEY]. The relay doesn't exist, so everything goes directly. */
    private fun phone(copied: Boolean = false): Phone {
        val dir = Files.createTempDirectory("mfs-phone").toFile()
        val computer = JSONObject().put("key", b64(flip(KEY.toByteArray()))).put("hub", "http://127.0.0.1:1").put("name", "Laptop").put("os", "test").put("items", JSONArray())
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
