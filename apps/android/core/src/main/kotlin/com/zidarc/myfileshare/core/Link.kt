package com.zidarc.myfileshare.core

internal enum class Kind(val chunk: Int, val window: Long, val patience: Long) {
    /** Straight to the computer over the same network. */
    WIFI(MAX_CHUNK, 4L shl 20, 10_000),

    /** Through the relay. Less on the way at once, so a clipboard copy doesn't queue behind a big file. */
    RELAY(64 * 1024, 1L shl 20, 20_000),

    /** Through the relay with the key from the QR code, only while pairing. */
    CODE(0, 0, 20_000),
}

/** One session with the computer. A connection that starts over gets a new one. Only used on the engine's thread. */
internal class Link(val kind: Kind, keys: Pair<Sealer, Opener>, private val out: (ByteArray) -> Unit, private val hangUp: () -> Unit) {
    private val sealer = keys.first
    private val opener = keys.second

    /** They proved they have the key: something they sealed opened. */
    var up = false

    /** They pay for their internet by the megabyte. */
    var metered = false

    /** Pings sent, and how many of them were answered. */
    var pings = 0
        private set
    var pongs = 0
        private set
    val pinged get() = pings > pongs

    /** If nothing at all arrives until then, the link counts as dead. */
    var due: Long? = null

    fun say(type: String, vararg fields: Pair<String, Any?>) = send(message(type, *fields))
    fun send(plain: ByteArray) = out(sealer.seal(plain))

    /** Null: the frame isn't from this session. Throws if the link can't be trusted any more. */
    fun open(frame: ByteArray) = opener.open(frame)

    /** Ends the connection after what is queued has been sent. */
    fun end() = hangUp()

    fun ping() {
        pings++
        say("ping")
    }

    fun pong() { pongs = minOf(pongs + 1, pings) }
}

/** Whoever a link belongs to: a paired computer, or the pairing that is going on. */
internal interface Owner {
    fun opened(link: Link)
    fun heard(link: Link, plain: ByteArray)
    fun closed(link: Link)

    /** The other app speaks another version of the protocol. */
    fun outdated()
}
