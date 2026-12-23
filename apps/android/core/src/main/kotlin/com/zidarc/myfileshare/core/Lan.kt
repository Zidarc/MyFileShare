package com.zidarc.myfileshare.core

import org.json.JSONArray
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread

private const val MAX_HELLO = 1024
private const val HELLO_WITHIN = 5_000L
private const val MAX_STRANGERS = 16
private val KNOCK = "MFS.".toByteArray()

/** Waits for the computer on the same Wi-Fi. It dials and we listen, because Windows blocks incoming connections. */
internal class Lan(private val engine: Engine, private val wanted: Int) : Closeable {
    private val tcp = try { ServerSocket(wanted) } catch (_: IOException) { ServerSocket(0) }
    private var udp: DatagramSocket? = null

    /** Connected, but haven't said yet which computer they are. */
    private val strangers = ArrayDeque<Socket>()
    val port = tcp.localPort

    init {
        thread(name = "wifi", isDaemon = true) {
            while (!tcp.isClosed) {
                val socket = try { tcp.accept() } catch (_: IOException) {
                    Thread.sleep(100) // closed, or too many open files
                    continue
                }
                // Anybody on the network can connect. A real computer says hello at once, so the oldest of too many isn't one.
                synchronized(strangers) {
                    strangers += socket
                    if (strangers.size > MAX_STRANGERS) strangers.removeFirst().close()
                }
                thread(name = "wifi in", isDaemon = true) { serve(socket) }
            }
        }
        listenForProbes()
    }

    /** Again whenever the phone joins or leaves a Wi-Fi, because this socket belongs to one network. */
    fun listenForProbes() {
        udp?.close()
        udp = try { DatagramSocket(wanted).also(engine.config.onWifi) } catch (_: IOException) { null } // without it, only the addresses the computer knows work
        udp?.let { thread(name = "wifi probe", isDaemon = true) { answerProbes(it) } }
    }

    override fun close() {
        tcp.close()
        udp?.close()
    }

    /**
     * Sends a packet to a computer that is about to look for us. Some phones and routers swallow broadcasts, and with them the
     * computer's question which hardware address belongs to our IP address. It learns that from us, whatever the packet says.
     */
    fun knock(addresses: List<InetAddress>) = addresses.forEach {
        try { udp?.send(DatagramPacket(KNOCK, KNOCK.size, it, 47530)) } catch (_: IOException) {} // not on our network
    }

    private fun serve(socket: Socket) {
        var end = {}
        val late = engine.later(HELLO_WITHIN / engine.config.hurry) { socket.close() } // for all of it: a time limit for each read could be stretched forever
        try {
            socket.tcpNoDelay = true
            val from = DataInputStream(socket.getInputStream())
            val hello = Hello.parse(read(from, MAX_HELLO)) ?: return
            late.cancel(false)
            val computer = engine.byLanId[hello.id] ?: return
            val nonce = random(16)
            val out = Out(socket)
            out.put(Hello.frame(nonce))
            if (hello.version != VERSION) {
                engine.step { computer.outdated() }
                return out.end()
            }
            val link = Link(Kind.WIFI, session(computer.key, Role.PHONE, nonce, hello.nonce), out::put, hangUp = {
                out.end()
                engine.later(2_000) { socket.close() } // in case it is stuck
            })
            end = { engine.step { computer.closed(link) } }
            engine.step { computer.opened(link) } // if they don't prove themselves soon, it closes the link
            synchronized(strangers) { strangers -= socket }
            while (true) {
                val frame = read(from, MAX_FRAME)
                engine.step { computer.received(link, frame) }
            }
        } catch (_: IOException) {
            // The normal way for a connection to end.
        } finally {
            late.cancel(false)
            synchronized(strangers) { strangers -= socket }
            socket.close()
            end()
        }
    }

    private fun read(from: DataInputStream, max: Int): ByteArray {
        val length = from.readInt()
        if (length !in 0..max) throw IOException("frame too long")
        return ByteArray(length).also(from::readFully)
    }

    /** Computers that don't know our address ask the whole network. Only our own get an answer. */
    private fun answerProbes(udp: DatagramSocket) {
        val packet = DatagramPacket(ByteArray(64), 64)
        while (!udp.isClosed) {
            try {
                packet.length = 64
                udp.receive(packet)
                val question = packet.data.copyOf(packet.length)
                for (computer in engine.byLanId.values) {
                    val nonce = checkProbeAsk(computer.key, question) ?: continue
                    val answer = probeAnswer(computer.key, nonce, port)
                    udp.send(DatagramPacket(answer, answer.size, packet.socketAddress))
                }
            } catch (_: IOException) {
                Thread.sleep(100) // closed, or the network just went away
            }
        }
    }
}

/** Our addresses that a computer on the same network could dial. */
fun localAddresses(): List<String> = try {
    NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }.take(8).toList()
} catch (_: SocketException) {
    emptyList()
}

/** Reads what a computer says about itself. Only addresses of a home network: nobody gets to point us at the rest of the internet. */
internal fun privateAddresses(ips: JSONArray): List<InetAddress> = List(minOf(ips.length(), 8), ips::optString)
    .filter(Regex("\\d{1,3}(\\.\\d{1,3}){3}")::matches) // no names, which would have to be looked up
    .mapNotNull { try { InetAddress.getByName(it) } catch (_: UnknownHostException) { null } }.filter { it.isSiteLocalAddress }

/** Writes frames in order on its own thread, so a slow network never holds up the engine. */
private class Out(private val socket: Socket) {
    private val queue = LinkedBlockingQueue<ByteArray>()

    init {
        thread(name = "wifi out", isDaemon = true) {
            try {
                val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
                while (true) {
                    val frame = queue.poll() ?: run { out.flush(); queue.take() }
                    if (frame === END) break
                    out.writeInt(frame.size)
                    out.write(frame)
                }
                out.flush()
            } catch (_: IOException) {
                // The reading side notices too and tells the engine.
            } finally {
                socket.close()
            }
        }
    }

    fun put(frame: ByteArray) { queue.add(frame) }
    fun end() { queue.add(END) }

    private companion object { val END = ByteArray(0) }
}
