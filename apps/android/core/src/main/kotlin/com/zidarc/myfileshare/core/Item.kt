package com.zidarc.myfileshare.core

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID

enum class State { WAITING, MOVING, DONE, STOPPED, FAILED }

/** A text or a file on its way, or one that was. The same list is the outbox, the inbox and the history. */
data class Item(
    val id: UUID,
    /** True if this phone sent it. */
    val sent: Boolean,
    val text: String? = null,
    val name: String = "",
    val size: Long = 0,
    /** Where the file is: the path of our own copy if we send it, otherwise whatever the inbox calls it. */
    val ref: String? = null,
    /** Files that were sent together. */
    val batch: UUID? = null,
    val count: Int? = null,
    val state: State = State.WAITING,
    /** Why it failed: "no space", "gone", "changed" or "failed". */
    val why: String? = null,
    /** Bytes the receiver has. */
    val moved: Long = 0,
    val time: Long = System.currentTimeMillis(),
    /** Send it over mobile data even though it is big. */
    val force: Boolean = false,
    /** An automatic copy of an image: never shown, never saved. */
    val clip: Boolean = false,
    /** The other side may already have a part of it. */
    internal val offered: Boolean = false,
    /** Taken off the list. We only remember it until they know that it is over. */
    internal val gone: Boolean = false,
) {
    val unfinished get() = state == State.WAITING || state == State.MOVING

    /** There is still something to send. */
    val again get() = sent && (state == State.FAILED || state == State.STOPPED) && (text != null || ref != null)

    /**
     * We gave up on it but they may not know yet. Keep it until we could tell them. If they are the ones sending, that is when they
     * offer it again: telling them earlier could cross with that offer, and it would look like a new file.
     */
    internal val untold get() = offered && !unfinished && state != State.DONE

    internal fun toJson(): JSONObject = JSONObject()
        .put("id", id.toString()).put("sent", sent).put("text", text).put("name", name).put("size", size).put("ref", ref)
        .put("batch", batch?.toString()).put("count", count).put("state", state.name).put("why", why).put("moved", moved).put("time", time)
        .put("force", force).put("offered", offered).put("gone", gone)

    internal companion object {
        fun from(o: JSONObject): Item? {
            fun text(name: String) = if (o.isNull(name)) null else o.getString(name)
            val state = State.entries.find { it.name == o.optString("state") } ?: return null
            return Item(
                id = o.uuid("id") ?: return null, sent = o.optBoolean("sent"), text = text("text"), name = o.optString("name"), size = o.optLong("size"),
                ref = text("ref"), batch = o.uuid("batch"), count = o.optInt("count").takeIf { it > 0 },
                state = if (state == State.MOVING) State.WAITING else state, why = text("why"), moved = o.optLong("moved"), time = o.optLong("time"),
                force = o.optBoolean("force"), offered = o.optBoolean("offered"), gone = o.optBoolean("gone"),
            )
        }
    }
}

/** An item with what only matters while it is moving. */
internal class Slot(var item: Item) {
    var link: Link? = null
    var source: RandomAccessFile? = null
    var part: Part? = null

    /** Sending: the other side said where to start. */
    var ready = false

    /** Sending: the next byte to send. */
    var next = 0L

    /** We said on this link that it is over, and then sent this ping. */
    var told: Pair<Link, Int>? = null

    fun detach() {
        source?.close()
        part?.close()
        source = null
        part = null
        link = null
    }
}

/** Where received files go. On the phone that is the Downloads folder. Called on the engine's thread. */
interface Inbox {
    /** Starts a file. Throws [NoSpace] if it can't fit. `clip`: only for the clipboard, so it doesn't belong in Downloads. */
    fun create(name: String, size: Long, clip: Boolean): Part

    /** Opens an unfinished file again to go on where it stopped, or null if it is gone. */
    fun reopen(ref: String): Part?
}

/** A file that is arriving. */
interface Part : Closeable {
    /** How to find it again after a restart. */
    val ref: String
    val length: Long
    fun append(bytes: ByteArray, from: Int)

    /** Everything is here: gives it its real name and tells where it is now. */
    fun finish(): String
    fun delete()
}

class NoSpace : IOException("no space")
