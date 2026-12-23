// Protocol version 1 without any I/O: keys, sealed frames, messages. The contract is docs/PROTOCOL.md.
package com.zidarc.myfileshare.core

import org.json.JSONObject
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal const val VERSION = 1
private const val MAX_TEXT = 200_000
internal const val MAX_CHUNK = 256 * 1024

/** Largest frame we accept: a chunk or a text (up to 4 bytes a character, more if JSON escapes it) plus overhead. */
internal const val MAX_FRAME = 1024 * 1024

internal enum class Role { PHONE, LAPTOP }

/** Whether a text is short enough for one frame, and for Android's clipboard. */
fun textFits(text: String) = text.codePointCount(0, text.length) <= MAX_TEXT && JSONObject.quote(text).toByteArray().size < MAX_FRAME - 1024

// --- Keys ---

internal fun random(size: Int) = ByteArray(size).also { SecureRandom().nextBytes(it) }
internal fun b64(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
internal fun unb64(text: String): ByteArray? = try { Base64.getUrlDecoder().decode(text) } catch (_: IllegalArgumentException) { null }
internal fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
internal fun room(key: String) = hex(sha256("room:$key"))
internal fun lanId(key: String) = hex(sha256("lan:$key")).take(32)

private fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }

private fun hkdf(salt: ByteArray, secret: ByteArray, info: String, size: Int): ByteArray {
    val prk = hmac(salt, secret)
    var block = ByteArray(0)
    var out = ByteArray(0)
    for (n in 1..(size + 31) / 32) {
        block = hmac(prk, block, info.toByteArray(), byteArrayOf(n.toByte()))
        out += block
    }
    return out.copyOf(size)
}

/** One half of the key exchange that makes the permanent key, so that key never travels and the QR code is worthless afterwards. */
internal class Exchange {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val params = (pair.public as ECPublicKey).params

    /** What the other side needs from us. */
    val public = (pair.public as ECPublicKey).w.let { b64(byteArrayOf(4) + bytes32(it.affineX) + bytes32(it.affineY)) }

    /** The permanent key, or null if the other half makes no sense. */
    fun finish(qrKey: String, theirs: String): String? = try {
        val point = unb64(theirs)?.takeIf { it.size == 65 && it[0] == 4.toByte() } ?: return null
        val x = BigInteger(1, point.copyOfRange(1, 33))
        val y = BigInteger(1, point.copyOfRange(33, 65))
        val curve = params.curve
        val p = (curve.field as ECFieldFp).p
        // Not every Java checks that the point is on the curve.
        if (x >= p || y >= p || y.multiply(y).mod(p) != (x.pow(3) + curve.a * x + curve.b).mod(p)) return null
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(x, y), params))
        val shared = KeyAgreement.getInstance("ECDH").run { init(pair.private); doPhase(key, true); generateSecret() }
        permanentKey(qrKey, shared)
    } catch (_: GeneralSecurityException) {
        null
    }

    private fun bytes32(n: BigInteger) = n.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
}

internal fun permanentKey(qrKey: String, shared: ByteArray) = b64(hkdf(qrKey.toByteArray(), shared, "mfs1 pair", 32))

/** What the QR code says: which relay, and the key that is good for pairing once. */
data class Invitation(val hub: String, val key: String) {
    companion object {
        /** Reads `https://<hub>/pair#k=<key>`. */
        fun parse(link: String): Invitation? {
            val (hub, key) = link.trim().split("/pair#k=").takeIf { it.size == 2 } ?: return null
            return Invitation(hub, key).takeIf { it.valid }
        }
    }

    /** Only a plain web address and a key of the right size. `http` is for tests on one computer. */
    val valid get() = Regex("https://[A-Za-z0-9.-]+(:\\d+)?|http://127\\.0\\.0\\.1:\\d+").matches(hub) && unb64(key)?.size == 16
}

// --- Finding the phone on the Wi-Fi ---

private val ASK = "MFS?".toByteArray()
private val ANSWER = "MFS!".toByteArray()

private fun probeCode(key: String, vararg parts: ByteArray) = hmac(sha256("probe:$key"), *parts).copyOf(16)

internal fun probeAsk(key: String, nonce: ByteArray) = ASK + nonce + probeCode(key, "?".toByteArray(), nonce)

/** The nonce, if the question is for this pairing. */
internal fun checkProbeAsk(key: String, packet: ByteArray): ByteArray? {
    if (packet.size != 36) return null
    val nonce = packet.copyOfRange(4, 20)
    return nonce.takeIf { MessageDigest.isEqual(packet, probeAsk(key, nonce)) }
}

internal fun probeAnswer(key: String, nonce: ByteArray, port: Int): ByteArray {
    val bytes = byteArrayOf((port shr 8).toByte(), port.toByte())
    return ANSWER + bytes + probeCode(key, "!".toByteArray(), nonce, bytes)
}

// --- Session ---

internal class Hello(val version: Int, val nonce: ByteArray, val id: String?) {
    companion object {
        fun frame(nonce: ByteArray, id: String? = null) =
            byteArrayOf(0) + JSONObject().put("v", VERSION).put("n", b64(nonce)).put("id", id).toString().toByteArray()

        fun parse(frame: ByteArray): Hello? {
            if (frame.isEmpty() || frame[0] != 0.toByte()) return null
            val json = json(frame) ?: return null
            val nonce = unb64(json.optString("n"))?.takeIf { it.size == 16 } ?: return null
            return Hello(json.optInt("v"), nonce, json.optString("id"))
        }
    }
}

private const val TAG = 4
private const val HEADER = 1 + TAG

/** Fresh keys for one connection: one half seals what we send, the other opens what we get. */
internal fun session(key: String, role: Role, mine: ByteArray, theirs: ByteArray): Pair<Sealer, Opener> {
    val salt = if (role == Role.PHONE) mine + theirs else theirs + mine
    val out = hkdf(salt, key.toByteArray(), "mfs1", 32 + 32 + TAG)
    val (fromPhone, fromLaptop, tag) = listOf(out.copyOfRange(0, 32), out.copyOfRange(32, 64), out.copyOfRange(64, 68))
    return if (role == Role.PHONE) Sealer(fromPhone, tag) to Opener(fromLaptop, tag) else Sealer(fromLaptop, tag) to Opener(fromPhone, tag)
}

internal abstract class Half(key: ByteArray, protected val tag: ByteArray, private val mode: Int) {
    private val key = SecretKeySpec(key, "AES")
    private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    private var counter = 0L

    /** The nonce never repeats for a key: the counter only goes up and every session has its own keys. */
    protected fun next(): Cipher = cipher.apply { init(mode, key, GCMParameterSpec(128, ByteBuffer.allocate(12).putInt(0).putLong(counter++).array())) }
}

internal class Sealer(key: ByteArray, tag: ByteArray) : Half(key, tag, Cipher.ENCRYPT_MODE) {
    fun seal(plain: ByteArray): ByteArray {
        val frame = ByteArray(HEADER + plain.size + 16)
        frame[0] = 1
        tag.copyInto(frame, 1)
        next().doFinal(plain, 0, plain.size, frame, HEADER)
        return frame
    }
}

internal class Opener(key: ByteArray, tag: ByteArray) : Half(key, tag, Cipher.DECRYPT_MODE) {
    /** Null: the frame is left over from an older session. Throws if it carries our tag but doesn't open: the link can't be trusted. */
    fun open(frame: ByteArray): ByteArray? {
        if (frame.size < HEADER || frame[0] != 1.toByte() || (0 until TAG).any { frame[1 + it] != tag[it] }) return null
        return next().doFinal(frame, HEADER, frame.size - HEADER)
    }
}

// --- What travels inside a sealed frame ---

/** A message: 0 and JSON. Null values are left out. */
internal fun message(type: String, vararg fields: Pair<String, Any?>): ByteArray {
    val json = JSONObject().put("t", type)
    fields.forEach { (name, value) -> json.put(name, if (value is UUID) value.toString() else value) }
    return byteArrayOf(0) + json.toString().toByteArray()
}

/** The JSON after the first byte, or null if it isn't any. */
internal fun json(bytes: ByteArray): JSONObject? = try {
    JSONObject(String(bytes, 1, bytes.size - 1))
} catch (_: org.json.JSONException) {
    null
}

internal fun JSONObject.uuid(name: String): UUID? = try { UUID.fromString(optString(name)) } catch (_: IllegalArgumentException) { null }

/** A piece of a file: 1, the id, the offset, then the bytes. */
internal object Chunk {
    const val HEADER = 1 + 16 + 8

    /** Room for `size` bytes of data after the header. */
    fun make(id: UUID, offset: Long, size: Int): ByteArray =
        ByteBuffer.allocate(HEADER + size).put(1).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).putLong(offset).array()

    fun id(bytes: ByteArray) = ByteBuffer.wrap(bytes, 1, 16).let { UUID(it.getLong(), it.getLong()) }
    fun offset(bytes: ByteArray) = ByteBuffer.wrap(bytes, 17, 8).getLong()
}
