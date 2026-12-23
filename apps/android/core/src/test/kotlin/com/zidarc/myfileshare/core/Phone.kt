package com.zidarc.myfileshare.core

import java.io.File
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.fail

/** A phone for tests: the engine, a folder instead of Downloads, and everything it told. */
internal class Phone(
    val dir: File = Files.createTempDirectory("mfs-phone").toFile(), private val port: Int = freePort(), open: (ByteArray) -> ByteArray? = ::flip,
    @Volatile var addresses: List<String> = listOf("127.0.0.1"),
) {
    val events = LinkedBlockingQueue<Event>()
    @Volatile var now = Snapshot()
        private set
    val downloads = File(dir, "downloads")
    val state = File(dir, "state.json")
    val engine = Engine(Engine.Config("Test phone", "1", state, Folder(downloads), port, { addresses }, ::flip, open, hurry = 5)) {
        if (it is Event.Changed) now = it.snapshot else events += it
    }.also { it.start() }

    /** Off and on again: a new engine that only has what is on the disk. */
    fun restarted(): Phone {
        engine.stop()
        until("the end") { !engine.running }
        return Phone(dir, port, addresses = addresses)
    }

    fun delete() {
        engine.stop()
        dir.deleteRecursively()
    }

    fun until(what: String, test: (Snapshot) -> Boolean): Snapshot {
        val end = now() + 25_000
        while (now() < end) {
            try {
                now.let { if (test(it)) return it }
            } catch (_: NoSuchElementException) { // not in the list yet
            } catch (_: IndexOutOfBoundsException) {}
            Thread.sleep(10)
        }
        fail("never saw $what. Now: $now\nEvents: $events")
    }

    inline fun <reified T : Event> event(test: (T) -> Boolean = { true }): T {
        val end = now() + 25_000
        while (now() < end) {
            val event = events.poll(100, TimeUnit.MILLISECONDS)
            if (event is T && test(event)) return event
        }
        fail("no ${T::class.simpleName}. Now: $now")
    }

    /** A copy that belongs to the engine, like the app makes when something is shared. */
    fun outgoing(name: String, bytes: ByteArray) = File(Files.createTempDirectory(dir.toPath(), "out").toFile(), name).apply { writeBytes(bytes) }
}

fun flip(bytes: ByteArray) = bytes.map { (it.toInt() xor 1).toByte() }.toByteArray()

/** Free for UDP too: Windows keeps whole blocks of ports to itself, and they differ. */
fun freePort() = generateSequence { ServerSocket(0).use { it.localPort } }.first { port ->
    try { DatagramSocket(port).close().let { true } } catch (_: SocketException) { false }
}

fun noise(size: Int, seed: Int = 1) = Random(seed).nextBytes(size)

/** Files bigger than this don't fit. */
const val DISK = 1_000_000_000L

class Folder(private val dir: File) : Inbox {
    override fun create(name: String, size: Long, clip: Boolean): Part {
        if (size > DISK) throw NoSpace()
        dir.mkdirs()
        return open(free("$name.part").apply { createNewFile() })
    }

    override fun reopen(ref: String) = File(ref).takeIf { it.exists() }?.let(::open)

    private fun free(name: String) = generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) name else "$it $name") }.first { !it.exists() }

    private fun open(file: File) = object : Part {
        private val out = java.io.FileOutputStream(file, true)
        override val ref get() = file.path
        override val length get() = file.length()
        override fun append(bytes: ByteArray, from: Int) = out.write(bytes, from, bytes.size - from)
        override fun finish(): String {
            close()
            return free(file.name.removeSuffix(".part")).also { check(file.renameTo(it)) }.path
        }
        override fun delete() {
            close()
            file.delete()
        }
        override fun close() = out.close()
    }
}
