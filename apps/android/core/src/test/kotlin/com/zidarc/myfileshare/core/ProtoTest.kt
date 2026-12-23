package com.zidarc.myfileshare.core

import org.json.JSONObject
import java.io.File
import java.security.GeneralSecurityException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The same test data as the Rust engine uses, so the two can't drift apart. */
class ProtoTest {
    private val v = JSONObject(File("../../../docs/protocol-vectors.json").readText())
    private val key = v.getString("key")
    private fun unhex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun sessions() = unb64(v.getString("phoneNonce"))!!.let { phone ->
        val laptop = unb64(v.getString("laptopNonce"))!!
        session(key, Role.PHONE, phone, laptop) to session(key, Role.LAPTOP, laptop, phone)
    }

    @Test fun `keys match the vectors`() {
        assertEquals(v.getString("room"), room(key))
        assertEquals(v.getString("lanId"), lanId(key))
        val pairing = v.getJSONObject("pairing")
        assertEquals(pairing.getString("key"), permanentKey(key, unhex(pairing.getString("shared"))))
    }

    @Test fun `frames match the vectors`() {
        val (phone, laptop) = sessions()
        for (f in v.getJSONArray("frames").map { it as JSONObject }) {
            val (sealer, opener) = if (f.getString("from") == "phone") phone.first to laptop.second else laptop.first to phone.second
            val frame = sealer.seal(unhex(f.getString("plain")))
            assertEquals(f.getString("frame"), hex(frame))
            assertEquals(f.getString("plain"), hex(opener.open(frame)!!))
        }
    }

    @Test fun `chunks and probes match the vectors`() {
        val c = v.getJSONObject("chunk")
        val data = unhex(c.getString("data"))
        val bytes = Chunk.make(UUID.fromString(c.getString("id")), c.getLong("offset"), data.size)
        data.copyInto(bytes, Chunk.HEADER)
        assertEquals(c.getString("bytes"), hex(bytes))
        assertEquals(c.getString("id"), Chunk.id(bytes).toString())
        assertEquals(c.getLong("offset"), Chunk.offset(bytes))

        val p = v.getJSONObject("probe")
        val nonce = unhex(p.getString("nonce"))
        assertEquals(p.getString("ask"), hex(probeAsk(key, nonce)))
        assertEquals(p.getString("answer"), hex(probeAnswer(key, nonce, p.getInt("port"))))
        assertContentEquals(nonce, checkProbeAsk(key, unhex(p.getString("ask"))))
        assertNull(checkProbeAsk("another key", unhex(p.getString("ask"))))
        assertNull(checkProbeAsk(key, "MFS?".toByteArray()))
    }

    @Test fun `names match the vectors`() {
        for (pair in v.getJSONArray("names").map { it as org.json.JSONArray }) assertEquals(pair.getString(1), safeName(pair.getString(0)), "for ${pair[0]}")
    }

    @Test fun `changed replayed and foreign frames do not open`() {
        val (phone, laptop) = sessions()
        val first = phone.first.seal(message("ping"))
        assertNotNull(laptop.second.open(first))
        assertFailsWith<GeneralSecurityException>("replayed") { laptop.second.open(first) }

        val (sender, receiver) = sessions()
        val bent = sender.first.seal(message("ping")).also { it[it.size - 1] = (it.last() + 1).toByte() }
        assertFailsWith<GeneralSecurityException>("changed") { receiver.second.open(bent) }
        val older = session(key, Role.PHONE, random(16), random(16)).first
        assertNull(receiver.second.open(older.seal(message("ping"))), "from an older session")
        assertNull(receiver.second.open(byteArrayOf(1, 2)), "too short")
    }

    @Test fun `both sides work out the same permanent key`() {
        val (phone, laptop) = Exchange() to Exchange()
        val key = phone.finish("qr", laptop.public)
        assertEquals(43, key?.length)
        assertEquals(key, laptop.finish("qr", phone.public))
        assertNull(phone.finish("qr", "AAAA"))
        val offCurve = unb64(laptop.public)!!.also { it[64] = (it[64] + 1).toByte() }
        assertNull(phone.finish("qr", b64(offCurve)), "a point that isn't on the curve")
    }

    @Test fun `only real invitations are accepted`() {
        val key = b64(random(16))
        assertEquals(Invitation("https://hub.example", key), Invitation.parse("https://hub.example/pair#k=$key\n"))
        for (bad in listOf("https://hub.example/pair#k=short", "https://example.com", "http://hub.example/pair#k=$key", "https://a@b.c/pair#k=$key", "https://a.b/x/pair#k=$key")) {
            assertNull(Invitation.parse(bad), bad)
        }
    }

    @Test fun `long texts are refused before they are sent`() {
        assert(textFits("ا".repeat(200_000)))
        assert(!textFits("a".repeat(200_001)))
        assert(!textFits("\u0001".repeat(190_000))) { "JSON makes it six times longer" }
    }
}
