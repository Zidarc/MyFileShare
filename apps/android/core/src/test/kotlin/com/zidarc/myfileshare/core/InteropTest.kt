package com.zidarc.myfileshare.core

import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

private val HUB: String? = System.getenv("MFS_HUB")
private val DEVICE: String? = System.getenv("MFS_DEVICE")

/** The laptop's real engine in its own program: apps/desktop/src-tauri/engine/examples/device.rs. */
private class RealLaptop(val dir: File, private val wifi: Boolean) {
    private val lines = LinkedBlockingQueue<String>()
    private val process = ProcessBuilder(DEVICE, "laptop", dir.path, HUB).redirectErrorStream(true).apply { if (!wifi) environment()["NO_WIFI"] = "1" }.start()
    private val into = process.outputStream.bufferedWriter()
    val downloads = File(dir, "downloads")

    init {
        thread(isDaemon = true) { process.inputStream.bufferedReader().forEachLine(lines::add) }
    }

    fun say(command: String) {
        into.write(command + "\n")
        into.flush()
    }

    fun heard(text: String): String {
        val end = now() + 25_000
        val seen = mutableListOf<String>()
        while (now() < end) lines.poll(100, TimeUnit.MILLISECONDS)?.let { if (text in it) return it else seen += it.take(300) }
        fail("the laptop never said $text, only $seen")
    }

    fun off() = process.destroyForcibly().waitFor()
    fun restarted(): RealLaptop {
        off()
        return RealLaptop(dir, wifi)
    }
}

/**
 * The phone's engine and the laptop's, through the real relay code. Skipped unless there are both:
 *
 *     npx wrangler dev --port 8787 --ip 127.0.0.1 --cwd apps/hub
 *     cargo build -p engine --features phone --example device      (in apps/desktop/src-tauri)
 *     MFS_HUB=http://127.0.0.1:8787 MFS_DEVICE=.../target/debug/examples/device ./gradlew :core:test
 */
class InteropTest {
    /** Paired the way a user does it. */
    private fun paired(wifi: Boolean, test: (Phone, RealLaptop) -> Unit) {
        assumeTrue(HUB != null && DEVICE != null, "MFS_HUB and MFS_DEVICE are not set")
        val laptop = RealLaptop(Files.createTempDirectory("mfs-laptop").toFile(), wifi)
        // Without Wi-Fi: the laptop can't find the phone if the phone tells it nothing it could dial.
        val phone = Phone(addresses = if (wifi) listOf("127.0.0.1") else emptyList())
        try {
            laptop.say("code")
            val code = laptop.heard("Code(").removePrefix("Code(").removeSuffix(")")
            phone.engine.invited(Invitation.parse(code)!!)
            phone.until("the question") { it.joining?.step == Joining.Step.ASK && it.joining.computer == "Test laptop" }
            phone.engine.accept()
            phone.event<Event.Paired>()
            laptop.heard("Paired(\"Test phone\")")
            phone.until("the link") { it.joining == null && it.computers.single().link == if (wifi) Connection.WIFI else Connection.INTERNET }
            test(phone, laptop)
        } finally {
            laptop.off()
            laptop.dir.deleteRecursively()
            phone.delete()
        }
    }

    private fun both(phone: Phone, laptop: RealLaptop) {
        val computer = phone.now.computers.single().id
        laptop.say("text سلام from the laptop 👋")
        assertEquals("سلام from the laptop 👋", phone.event<Event.Received>().items.single().text)
        laptop.say("clip copied there")
        assertEquals("copied there", phone.event<Event.Clip>().text)
        phone.engine.send(computer, "سلام from the phone 👋")
        laptop.heard("سلام from the phone 👋")
        phone.engine.copied("copied here")
        laptop.heard("Clip(\"copied here\")")

        val video = noise(6_000_000)
        val copy = phone.outgoing("video.mp4", video)
        phone.engine.send(computer, listOf(copy))
        laptop.heard("Received([Item")
        assertContentEquals(video, File(laptop.downloads, "video.mp4").readBytes())
        phone.until("done") { s -> s.computers.single().items.none { it.unfinished } }
        assertFalse(copy.exists())

        val files = List(12) { phone.outgoing("$it.bin", noise(it * 40_000, seed = it)) } // the first is empty
        phone.engine.send(computer, files)
        val batch = laptop.heard("Received([Item")
        repeat(12) {
            assertTrue("\"$it.bin\"" in batch, "a batch arrives as one")
            assertContentEquals(noise(it * 40_000, seed = it), File(laptop.downloads, "$it.bin").readBytes())
        }

        val out = File(laptop.dir, "out").apply { mkdirs() }
        val paths = List(12) { File(out, "$it.bin").apply { writeBytes(noise(it * 40_000, seed = it)) }.path }
        laptop.say("file " + paths.joinToString("|"))
        val got = phone.event<Event.Received>().items
        assertEquals(12, got.size)
        for (item in got) assertContentEquals(File(out, item.name).readBytes(), File(item.ref!!).readBytes())
    }

    @Test fun `everything both ways over Wi-Fi`() = paired(wifi = true) { phone, laptop ->
        both(phone, laptop)
        // An automatic copy of a picture only goes over Wi-Fi, and isn't something the user sent.
        val picture = File(laptop.dir, "clip.png").apply { writeBytes(noise(300_000)) }
        laptop.say("image ${picture.path}")
        assertContentEquals(noise(300_000), File(phone.event<Event.ClipImage>().ref).readBytes())
        assertTrue(phone.now.computers.single().items.none { it.size == 300_000L })
        val photo = phone.outgoing("photo.png", noise(200_000, seed = 5))
        phone.engine.copied(photo)
        laptop.heard("ClipImage(")
        assertContentEquals(noise(200_000, seed = 5), File(laptop.dir, "clips/photo.png").readBytes())
        assertFalse(File(laptop.downloads, "photo.png").exists())
        phone.until("the copy gone") { !photo.exists() && it.computers.single().items.none { it.name == "photo.png" } }
    }

    @Test fun `a copied picture uses no mobile data when the computer is on another network now`() = paired(wifi = true) { phone, laptop ->
        phone.engine.copied(phone.outgoing("copied.png", noise(40_000_000)))
        val clips = File(laptop.dir, "clips")
        while (clips.list().isNullOrEmpty()) Thread.sleep(1)
        laptop.off()
        clips.deleteRecursively()
        // On another network, so it can't dial what it knew.
        phone.addresses = emptyList()
        File(laptop.dir, "state.json").run { writeText(readText().replace(Regex("\"addresses\":\\[[^]]*]"), "\"addresses\":[]")) }
        val elsewhere = RealLaptop(laptop.dir, wifi = false)
        try {
            phone.until("the internet") { it.computers.single().link == Connection.INTERNET }
            Thread.sleep(500)
            assertTrue(clips.list().isNullOrEmpty(), "the picture went over the internet")
            phone.engine.copied("newer")
            elsewhere.heard("Clip(\"newer\")")
        } finally {
            elsewhere.off()
        }
    }

    @Test fun `everything both ways over the internet`() = paired(wifi = false) { phone, laptop -> both(phone, laptop) }

    @Test fun `files carry on after either side was off`() = paired(wifi = false) { phone, laptop ->
        val computer = phone.now.computers.single().id
        val video = noise(40_000_000)
        phone.engine.send(computer, listOf(phone.outgoing("up.mp4", video)))
        phone.until("a part of it") { it.computers.single().items[0].moved > 2_000_000 }
        val again = laptop.restarted()
        try {
            val before = phone.until("the laptop back") { it.computers.single().run { link == Connection.INTERNET && items[0].state == State.MOVING } }.computers.single().items[0].moved
            assertTrue(before > 2_000_000, "started over")
            again.heard("Received([Item")
            assertContentEquals(video, File(again.downloads, "up.mp4").readBytes())

            val film = File(again.dir, "down.mp4").apply { writeBytes(video) }
            again.say("file ${film.path}")
            phone.until("a part of it") { it.computers.single().items[0].moved > 2_000_000 }
            val back = phone.restarted()
            try {
                assertTrue(back.until("the list") { it.computers.isNotEmpty() }.computers.single().items[0].moved > 2_000_000)
                assertContentEquals(video, File(back.event<Event.Received>().items.single().ref!!).readBytes())
                assertEquals(1, back.downloads.list()!!.size)
            } finally {
                back.engine.stop()
            }
        } finally {
            again.off()
        }
    }

    @Test fun `what is sent while the computer is off arrives later`() = paired(wifi = true) { phone, laptop ->
        val computer = phone.now.computers.single().id
        laptop.off()
        phone.until("away") { it.computers.single().link == Connection.AWAY }
        phone.engine.send(computer, "read this later")
        phone.engine.send(computer, listOf(phone.outgoing("later.pdf", noise(1000))))
        phone.until("two waiting") { s -> s.computers.single().items.count { it.state == State.WAITING } == 2 }
        val back = phone.restarted()
        val on = laptop.restarted()
        try {
            on.heard("read this later")
            on.heard("later.pdf")
            back.until("both done") { s -> s.computers.singleOrNull()?.items.orEmpty().count { it.state == State.DONE } == 2 }
        } finally {
            on.off()
            back.engine.stop()
        }
    }

    @Test fun `either side can stop a file`() = paired(wifi = false) { phone, laptop ->
        val computer = phone.now.computers.single().id
        val copy = phone.outgoing("one.bin", noise(30_000_000))
        phone.engine.send(computer, listOf(copy))
        phone.until("moving") { it.computers.single().items[0].moved > 500_000 }
        phone.engine.cancel(phone.now.computers.single().items[0].id)
        phone.until("stopped") { it.computers.single().items[0].state == State.STOPPED }
        assertFalse(copy.exists())

        phone.engine.send(computer, listOf(phone.outgoing("two.bin", noise(30_000_000))))
        phone.until("moving") { it.computers.single().items[0].run { name == "two.bin" && moved > 500_000 } }
        laptop.say("cancel")
        phone.until("stopped") { it.computers.single().items[0].run { name == "two.bin" && state == State.STOPPED } }

        phone.engine.send(computer, "still working")
        laptop.heard("still working")
        assertEquals(emptyList(), laptop.downloads.list()?.toList().orEmpty())
    }

    @Test fun `unpairing reaches the other side, and a new code works afterwards`() = paired(wifi = true) { phone, laptop ->
        laptop.say("bye")
        phone.event<Event.Unpaired>()
        phone.until("nobody") { it.computers.isEmpty() }
        laptop.say("code")
        val code = laptop.heard("Code(").removePrefix("Code(").removeSuffix(")")
        phone.engine.invited(Invitation.parse(code)!!)
        phone.until("the question") { it.joining?.step == Joining.Step.ASK }
        phone.engine.accept()
        phone.until("Wi-Fi") { it.computers.singleOrNull()?.link == Connection.WIFI }
        phone.engine.unpair(phone.now.computers.single().id)
        laptop.heard("Unpaired")

        // The code was good for one phone only.
        phone.engine.invited(Invitation.parse(code)!!)
        phone.until("too late") { it.joining?.step == Joining.Step.EXPIRED }
    }

    @Test fun `another network means new connections at once`() = paired(wifi = false) { phone, laptop ->
        phone.engine.network(available = false, metered = false, moved = false)
        phone.engine.network(available = true, metered = true, moved = true)
        phone.until("mobile data") { it.computers.single().run { metered && link == Connection.INTERNET } }
        val big = phone.outgoing("big.bin", noise(METERED_LIMIT.toInt() + 1))
        phone.engine.send(phone.now.computers.single().id, listOf(big))
        phone.engine.send(phone.now.computers.single().id, "small things go")
        laptop.heard("small things go")
        val waiting = phone.until("the big one") { s -> s.computers.single().items.first { it.name == "big.bin" }.state == State.WAITING }
        phone.engine.force(waiting.computers.single().items.first { it.name == "big.bin" }.id)
        laptop.heard("big.bin")
    }

    @Test fun `a big file that was on its way asks before it goes on over mobile data`() = paired(wifi = false) { phone, laptop ->
        fun leaveWifi() {
            phone.until("moving") { it.computers.single().items.last { item -> item.unfinished }.moved > 500_000 }
            phone.engine.network(available = false, metered = false, moved = false)
            phone.engine.network(available = true, metered = true, moved = true)
            phone.until("mobile data") { it.computers.single().run { metered && link == Connection.INTERNET } }
            Thread.sleep(300)
        }
        val content = noise(METERED_LIMIT.toInt() + 5_000_000)
        laptop.say("file ${phone.outgoing("down.bin", content)}")
        leaveWifi()
        val waiting = phone.now.computers.single().items.single()
        assertEquals(State.WAITING, waiting.state)
        phone.engine.force(waiting.id)
        assertContentEquals(content, File(phone.event<Event.Received>().items.single().ref!!).readBytes())

        // The other way round, the laptop's user decides.
        phone.engine.network(available = true, metered = false, moved = false)
        phone.engine.send(phone.now.computers.single().id, listOf(phone.outgoing("up.bin", content)))
        leaveWifi()
        assertEquals(State.WAITING, phone.now.computers.single().items.first { it.name == "up.bin" }.state)
        laptop.say("force")
        laptop.heard("up.bin")
    }
}
