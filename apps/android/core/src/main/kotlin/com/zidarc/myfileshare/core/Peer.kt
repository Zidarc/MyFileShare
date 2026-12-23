package com.zidarc.myfileshare.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.security.GeneralSecurityException
import java.util.UUID

/** Files offered ahead of the one that is moving, so a batch of small ones doesn't wait for a round trip each. */
private const val OFFERS = 4

/** On mobile data, bigger files wait for Wi-Fi unless the user says otherwise. */
const val METERED_LIMIT = 25_000_000L
private const val HISTORY = 100

/** An automatic copy that couldn't be delivered for this long is old news. */
private const val CLIP_LIFE = 10 * 60_000L

/**
 * One paired computer: decides what goes over which link and remembers every item until the other side has it. The same rules
 * as in the laptop's engine (apps/desktop/src-tauri/engine). Everything here runs on the engine's thread.
 */
internal class Peer(private val engine: Engine, val key: String, val hub: String, var name: String, var os: String, sealed: String? = null) : Owner {
    val id = lanId(key)

    /** The key as it is on the disk. */
    private val sealed = sealed ?: b64(engine.config.protect(key.toByteArray()))
    val slots = mutableListOf<Slot>()
    val relay = Relay(engine, hub, key, Kind.RELAY, this)
    var outdated = false
        private set

    /** When it was last connected. The most recent one is the one people mean. */
    var seen = 0L

    /** Where it was the last time, on its own network. */
    private var ips = emptyList<InetAddress>()
    private val links = mutableListOf<Link>()
    private var clip: Clip? = null
    private var lastClip: UUID? = null

    /** Batches that are arriving, and when to stop waiting for the rest. */
    private val batches = mutableMapOf<UUID, Long>()

    private class Clip(val text: String) {
        val id: UUID = UUID.randomUUID()
        val since = System.currentTimeMillis()
        var link: Link? = null
    }

    fun toJson(): JSONObject = JSONObject().put("key", sealed).put("hub", hub).put("name", name).put("os", os).put("seen", seen)
        .put("ips", JSONArray(ips.map { it.hostAddress }))
        .put("items", JSONArray(slots.filterNot { it.item.clip }.map { it.item.toJson() }))

    companion object {
        /** Null if the key can't be opened: this is a copy of another phone's data. */
        fun from(engine: Engine, o: JSONObject): Peer? {
            val sealed = o.getString("key")
            val key = unb64(sealed)?.let(engine.config.unprotect)?.decodeToString() ?: return null
            return Peer(engine, key, o.getString("hub"), o.getString("name"), o.optString("os"), sealed).apply {
                seen = o.optLong("seen")
                ips = o.optJSONArray("ips")?.let(::privateAddresses).orEmpty()
                val items = o.getJSONArray("items")
                for (i in 0 until items.length()) Item.from(items.getJSONObject(i))?.let { slots += Slot(it) }
            }
        }
    }

    // --- Links ---

    fun best(): Link? = links.filter { it.up }.minByOrNull { it.kind }
    val metered get() = best()?.let { it.kind == Kind.RELAY && (it.metered || engine.metered) } ?: false
    val busy get() = relay.busy || links.any { it.due != null }

    override fun opened(link: Link) {
        // Anybody on the Wi-Fi can open these. A real computer proves itself at once, so the oldest of too many isn't one.
        links.filter { it.kind == Kind.WIFI && !it.up }.let { if (it.size >= 8) close(it.first()) }
        links += link
        link.send(engine.info())
    }

    /** From the Wi-Fi, still sealed. */
    fun received(link: Link, frame: ByteArray) {
        if (link !in links) return
        heard(link, try { link.open(frame) ?: return } catch (_: GeneralSecurityException) { return close(link) })
    }

    override fun heard(link: Link, plain: ByteArray) {
        if (link !in links) return
        link.due = null // a sign of life
        if (!link.up) {
            link.up = true
            seen = System.currentTimeMillis()
            outdated = false
            // Only now does it replace an older one: the laptop may dial two of our addresses and drop the slower one.
            links.filter { it.kind == link.kind && it !== link }.forEach(::close)
            engine.log("${link.kind} link up")
            engine.dirty()
        }
        when (plain.firstOrNull()?.toInt()) {
            0 -> json(plain)?.let { onMessage(link, it) }
            1 -> if (plain.size >= Chunk.HEADER) onChunk(link, plain)
        }
    }

    override fun closed(link: Link) = close(link)

    override fun outdated() {
        outdated = true
        engine.changed()
    }

    /** Forgets a link and ends its connection. Whatever was on it waits for the next one. */
    private fun close(link: Link) {
        if (!links.remove(link)) return
        for (slot in slots.filter { it.link === link }) {
            slot.detach()
            if (slot.item.state == State.MOVING) slot.item = slot.item.copy(state = State.WAITING)
        }
        slots.filter { it.told?.first === link }.forEach { it.told = null } // who knows whether they heard it
        clip?.let { if (it.link === link) it.link = null }
        link.end()
        engine.log("${link.kind} link closed")
        engine.changed()
    }

    /** Are the connections still good? */
    fun check() {
        relay.check()
        links.filter { it.up }.forEach(Link::ping)
    }

    /** The phone is on another network. */
    fun moved() {
        relay.restart()
        links.filter { it.kind == Kind.WIFI && it.up }.forEach(Link::ping)
    }

    fun tellInfo() {
        links.filter { it.up }.forEach { it.send(engine.info()) }
        knock()
    }

    /** The computer looks for us now, so help it. */
    private fun knock() { if (best()?.kind != Kind.WIFI) engine.knock(ips) }

    /** `bye`: this phone's user removed the computer, so tell it. */
    fun end(bye: Boolean) {
        if (bye) links.forEach { it.say("bye") }
        relay.close()
        links.toList().forEach(::close)
        slots.forEach { drop(it, if (it.item.unfinished) State.STOPPED else it.item.state) }
    }

    // --- Messages ---

    private fun onMessage(link: Link, m: JSONObject) {
        when (m.optString("t")) {
            "ping" -> return link.say("pong")
            "pong" -> {
                link.pong()
                for (slot in slots.filter { slot -> slot.told?.let { (on, ping) -> on === link && ping <= link.pongs } == true }) {
                    slot.told = null
                    slot.item = slot.item.copy(offered = false) // they answer in order, so now they know
                    engine.dirty()
                }
                return
            }
            "bye" -> return engine.unpaired(this)
            "info" -> {
                link.metered = m.optBoolean("metered")
                val (newName, newOs) = m.optString("name", name) to m.optString("os", os)
                val newIps = m.optJSONArray("ips")?.let(::privateAddresses) ?: ips
                if (newName != name || newOs != os || newIps != ips) engine.dirty()
                name = newName
                os = newOs
                ips = newIps
                knock()
                return engine.changed()
            }
        }
        val id = m.uuid("id") ?: return
        when (m.optString("t")) {
            "clip" -> {
                link.say("done", "id" to id)
                if (id != lastClip) engine.emit(Event.Clip(m.optString("text")))
                lastClip = id
            }
            "text" -> {
                if (slots.none { it.item.id == id }) {
                    val item = Item(id, sent = false, text = m.optString("text"), state = State.DONE)
                    slots += Slot(item)
                    trim()
                    engine.save()
                    engine.emit(Event.Received(name, listOf(item)))
                }
                link.say("done", "id" to id)
            }
            "file" -> onOffer(link, id, m)
            "go" -> sending(link, id)?.let { slot ->
                val at = m.optLong("at", -1)
                if (at !in 0..slot.item.size) return fail(slot, "failed")
                slot.ready = true
                slot.next = at
                slot.item = slot.item.copy(moved = at)
                engine.changed()
            }
            "ack" -> sending(link, id)?.let { slot ->
                slot.item = slot.item.copy(moved = m.optLong("at").coerceIn(slot.item.moved, slot.next))
                engine.changed()
            }
            "done" -> {
                if (clip?.id == id) clip = null
                slots.find { it.item.id == id && it.item.sent && it.item.unfinished }?.let {
                    it.item = it.item.copy(moved = it.item.size)
                    drop(it, State.DONE)
                    trim()
                }
            }
            "want" -> if (slots.any { it.item.id == id && it.item.sent }) force(id)
            "stop" -> slots.find { it.item.id == id }?.let {
                it.item = it.item.copy(offered = false) // they know
                engine.dirty()
                if (it.item.unfinished) when (val why = m.optString("why")) {
                    "cancelled" -> drop(it, State.STOPPED)
                    "no space", "gone", "changed" -> fail(it, why)
                    else -> fail(it, "failed")
                }
            }
        }
    }

    // --- Sending ---

    private fun sending(link: Link, id: UUID) = slots.find { it.item.id == id && it.item.sent && it.link === link }

    fun send(text: String) {
        slots += Slot(Item(UUID.randomUUID(), sent = true, text = text))
        engine.dirty()
        hurry()
    }

    /** The files are ours: each is deleted as soon as the computer has it. */
    fun send(files: List<File>) {
        val batch = if (files.size > 1) UUID.randomUUID() else null
        for (file in files) {
            slots += Slot(Item(UUID.randomUUID(), sent = true, name = file.name, size = file.length(), ref = file.path, batch = batch, count = files.size.takeIf { it > 1 }))
        }
        engine.dirty()
        hurry()
    }

    fun copy(text: String) {
        forgetCopy()
        clip = Clip(text)
        hurry()
    }

    fun copy(picture: File) {
        forgetCopy()
        slots += Slot(Item(UUID.randomUUID(), sent = true, name = picture.name, size = picture.length(), ref = picture.path, clip = true))
    }

    /** The user copied something else, so a copy that is still on its way is old news. */
    private fun forgetCopy() {
        clip = null
        dropCopies { it.sent }
    }

    private fun dropCopies(which: (Item) -> Boolean) = slots.filter { it.item.clip && it.item.unfinished && which(it.item) }.forEach { drop(it, State.STOPPED) }

    /** There is something to send: don't wait for the next planned attempt to connect. */
    private fun hurry() {
        if (best() == null) relay.check()
    }

    /** Hands as much to the best link as it can take. Called after everything that happens. */
    fun pump() {
        val link = best() ?: return
        clip?.let {
            if (it.link !== link) {
                it.link = link
                link.say("clip", "id" to it.id, "text" to it.text)
            }
        }
        // Tell them about files we stopped while there was no link.
        for (slot in slots.filter { it.item.sent && it.item.untold && it.told == null }) tell(link, slot)

        var offered = slots.count { it.item.sent && it.item.text == null && it.link === link }
        for (slot in slots.filter { it.item.sent && it.item.unfinished && it.link !== link }) {
            val item = slot.item
            if (item.clip && link.kind != Kind.WIFI) continue
            if (item.text != null) {
                slot.link = link
                link.say("text", "id" to item.id, "text" to item.text)
                continue
            }
            if (offered >= OFFERS || (metered && item.size > METERED_LIMIT && !item.force)) continue
            slot.detach()
            slot.source = try { RandomAccessFile(item.ref.orEmpty(), "r") } catch (_: IOException) {
                fail(slot, "gone")
                continue
            }
            slot.link = link
            slot.ready = !item.offered
            slot.next = if (item.offered) item.moved else 0
            slot.item = item.copy(state = State.MOVING, offered = true, moved = slot.next)
            link.say(
                "file", "id" to item.id, "name" to item.name, "size" to item.size, "resume" to true.takeIf { item.offered },
                "clip" to true.takeIf { item.clip }, "batch" to item.batch, "count" to item.count,
            )
            offered++
            engine.dirty()
        }

        while (slots.sumOf { if (it.item.sent && it.link === link) it.next - it.item.moved else 0L } < link.kind.window) {
            val slot = slots.find { it.item.sent && it.link === link && it.ready && it.next < it.item.size } ?: break
            val size = minOf(link.kind.chunk.toLong(), slot.item.size - slot.next).toInt()
            val bytes = Chunk.make(slot.item.id, slot.next, size)
            try {
                slot.source!!.seek(slot.next)
                slot.source!!.readFully(bytes, Chunk.HEADER, size)
            } catch (_: IOException) {
                fail(slot, "changed")
                continue
            }
            slot.next += size
            link.send(bytes)
        }
    }

    // --- Receiving ---

    private fun onOffer(link: Link, id: UUID, m: JSONObject) {
        val size = m.optLong("size", -1)
        val clip = m.optBoolean("clip")
        if (clip && id == lastClip) return link.say("done", "id" to id) // they didn't hear the first one
        val slot = slots.find { it.item.id == id } ?: Slot(
            Item(id, sent = false, name = safeName(m.optString("name")), size = size, batch = m.uuid("batch"), count = m.optInt("count").takeIf { it > 1 }, clip = clip, offered = !clip),
        ).also { slots += it }
        val item = slot.item
        if (size < 0 || item.sent || item.size != size) return link.say("stop", "id" to id, "why" to "failed")
        if (item.state == State.DONE) return link.say("done", "id" to id)
        if (!item.unfinished) return tell(link, slot)
        slot.detach()
        val resume = m.optBoolean("resume")
        val part = try {
            item.ref?.let(engine.inbox::reopen)?.let { old -> if (resume && old.length <= size) old else null.also { old.delete() } }
                ?: engine.inbox.create(item.name, size, item.clip)
        } catch (e: IOException) {
            return giveUp(link, slot, e)
        }
        slot.link = link
        slot.part = part
        slot.item = item.copy(state = State.MOVING, moved = part.length, ref = part.ref)
        engine.dirty()
        if (part.length == size) complete(link, slot) else if (resume) link.say("go", "id" to id, "at" to part.length)
    }

    private fun onChunk(link: Link, bytes: ByteArray) {
        val id = Chunk.id(bytes)
        val slot = slots.find { it.item.id == id && !it.item.sent && it.link === link } ?: return
        val end = Chunk.offset(bytes) + bytes.size - Chunk.HEADER
        if (Chunk.offset(bytes) != slot.item.moved || end > slot.item.size) return
        try {
            slot.part!!.append(bytes, Chunk.HEADER)
        } catch (e: IOException) {
            return giveUp(link, slot, e)
        }
        slot.item = slot.item.copy(moved = end)
        engine.changed()
        if (end == slot.item.size) complete(link, slot) else link.say("ack", "id" to id, "at" to end)
    }

    private fun giveUp(link: Link, slot: Slot, error: IOException) {
        engine.log("could not write: $error")
        val why = if (error is NoSpace || "ENOSPC" in error.message.orEmpty()) "no space" else "failed"
        fail(slot, why)
        tell(link, slot)
    }

    /** Tells them that it is over. The link may already be dead, so only their answer to the ping proves that they heard it. */
    private fun tell(link: Link, slot: Slot) {
        link.say("stop", "id" to slot.item.id, "why" to (slot.item.why ?: "cancelled"))
        link.ping()
        slot.told = link to link.pings
    }

    /** Every byte is here: give the file its real name. */
    private fun complete(link: Link, slot: Slot) {
        val ref = try { slot.part!!.finish() } catch (e: IOException) { return giveUp(link, slot, e) }
        slot.part = null
        slot.link = null
        slot.item = slot.item.copy(state = State.DONE, ref = ref, gone = slot.item.clip)
        val item = slot.item
        trim()
        engine.save() // first: they delete their copy when they hear "done"
        link.say("done", "id" to item.id)
        when {
            item.clip -> {
                lastClip = item.id
                engine.emit(Event.ClipImage(ref))
            }
            item.batch == null || item.count == null -> engine.emit(Event.Received(name, listOf(item)))
            slots.count { it.item.batch == item.batch && !it.item.unfinished } >= item.count -> batchReceived(item.batch)
            else -> batches[item.batch] = now() + 5_000
        }
    }

    private fun batchReceived(batch: UUID) {
        batches -= batch
        val items = slots.map { it.item }.filter { it.batch == batch && it.state == State.DONE }
        if (items.isNotEmpty()) engine.emit(Event.Received(name, items))
        trim()
    }

    // --- The end of an item ---

    private fun fail(slot: Slot, why: String) {
        drop(slot, State.FAILED, why)
        engine.log("${if (slot.item.sent) "sending" else "receiving"} failed: $why")
        if (!slot.item.clip) engine.emit(Event.Failed(slot.item)) // nobody asked for an automatic copy, so don't bother them
    }

    /** Ends an item's life on the links and on the disk. */
    private fun drop(slot: Slot, state: State, why: String? = slot.item.why) {
        slot.detach()
        val item = slot.item
        val keep = if (item.sent) state == State.FAILED && !item.clip else state == State.DONE // to try again, or because it's the user's file now
        if (!keep) item.ref?.let { if (item.sent) File(it).delete() else engine.inbox.reopen(it)?.delete() }
        slot.item = item.copy(state = state, why = why, ref = item.ref.takeIf { keep }, gone = item.gone || item.clip)
        engine.dirty()
    }

    private fun remove(slot: Slot) {
        if (slot.item.sent) slot.item.ref?.let { File(it).delete() }
        slots -= slot
    }

    /** Keeps the list short: the newest ones plus everything unfinished. */
    private fun trim() {
        engine.dirty()
        if (batches.isEmpty()) slots.filterNot { it.item.unfinished || it.item.untold }.take(maxOf(0, slots.size - HISTORY)).forEach(::remove)
    }

    // --- What the user can do ---

    fun cancel(id: UUID) {
        val slot = slots.find { it.item.id == id && it.item.unfinished } ?: return
        if (!slot.item.sent) slot.link?.let { tell(it, slot) }
        drop(slot, State.STOPPED) // the pump tells them if we were sending
    }

    fun retry(id: UUID) {
        val slot = slots.find { it.item.id == id && it.item.again } ?: return
        val old = slot.item
        slot.item = old.copy(ref = null, gone = true) // the file belongs to the new one now
        slots += Slot(Item(UUID.randomUUID(), sent = true, text = old.text, name = old.name, size = old.size, ref = old.ref))
        engine.dirty()
        hurry()
    }

    /** Over mobile data too. If they are the ones sending, ask them. */
    fun force(id: UUID) {
        val slot = slots.find { it.item.id == id && it.item.unfinished } ?: return
        if (!slot.item.sent) return best()?.say("want", "id" to id) ?: Unit
        slot.item = slot.item.copy(force = true)
        engine.dirty()
    }

    fun clear() {
        slots.filterNot { it.item.unfinished }.forEach { it.item = it.item.copy(gone = true) }
        engine.dirty()
    }

    // --- Time ---

    fun onTime() {
        val now = now()
        for (link in links.filter { link -> link.due.let { it != null && it <= now } }) {
            if (link.up && !link.pinged && !owed(link)) {
                // They were sending us something and went quiet. That may be fine, so ask.
                link.ping()
                link.due = null
            } else {
                engine.log("no answer, giving up on this link")
                close(link)
            }
        }
        for (batch in batches.filterValues { it <= now }.keys.toList()) {
            if (slots.any { it.item.batch == batch && it.item.state == State.MOVING }) batches[batch] = now + 5_000 else batchReceived(batch)
        }
        val tooOld = System.currentTimeMillis() - CLIP_LIFE
        clip?.let { if (it.since < tooOld) clip = null }
        dropCopies { it.time < tooOld }
        slots.filter { it.item.gone && !it.item.untold }.forEach(::remove)
    }

    /** Whether an answer from them is due on this link. */
    private fun owed(link: Link) = !link.up || link.pinged || clip?.link === link || slots.any { it.item.sent && it.link === link }

    /** Notes how long to wait for a sign of life, and tells when to come back. */
    fun nextWake(): Long? {
        for (link in links) {
            if (!owed(link) && slots.none { it.link === link }) link.due = null
            else if (link.due == null) link.due = now() + link.kind.patience / engine.config.hurry
        }
        return (links.mapNotNull { it.due } + batches.values).minOrNull()
    }
}
