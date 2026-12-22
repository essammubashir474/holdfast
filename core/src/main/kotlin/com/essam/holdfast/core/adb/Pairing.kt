package com.essam.holdfast.core.adb

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The exchange behind "Pair device with pairing code", as Android's own adb performs it
 * (packages/modules/adb/pairing_auth and pairing_connection): a SPAKE2 agreement on the code, then
 * AES-GCM under the agreed key. Both sides end up with a key only if both knew the code.
 */
class PairingSecret internal constructor(
    private val isClient: Boolean,
    password: ByteArray,
    ephemeral: ByteArray,
) {
    /** @param password the six digits, followed by the key material exported from the TLS connection */
    constructor(password: ByteArray) : this(true, password, ByteArray(64).also(SecureRandom()::nextBytes))

    private val passwordHash = sha512(password)

    /** The first implementation forgot to clear the cofactor; everybody since adds it this way. */
    private val passwordScalar: BigInteger = run {
        var s = fromLittleEndian(passwordHash).mod(Edwards.L)
        for (bit in 0..2) if (s.testBit(bit)) s += Edwards.L.shiftLeft(bit)
        s
    }

    private val secret: BigInteger = fromLittleEndian(ephemeral).mod(Edwards.L).shiftLeft(3)

    /** What to send to the other side. */
    val message: ByteArray =
        (Edwards.BASE * secret + (if (isClient) M else N) * passwordScalar).encode()

    /** Null when the answer is not a point of the curve, which an honest side never sends. */
    fun finish(theirs: ByteArray): PairingCipher? {
        val masked = Edwards.decode(theirs) ?: return null
        val shared = ((masked - (if (isClient) N else M) * passwordScalar) * secret).encode()
        val parts = if (isClient) {
            listOf(CLIENT, SERVER, message, theirs, shared, passwordHash)
        } else {
            listOf(CLIENT, SERVER, theirs, message, shared, passwordHash)
        }
        val digest = MessageDigest.getInstance("SHA-512")
        for (p in parts) {
            digest.update(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(p.size.toLong()).array())
            digest.update(p)
        }
        return PairingCipher(digest.digest())
    }

    internal companion object {
        // With the closing zero byte: adb takes sizeof() of a C string.
        private val CLIENT = "adb pair client\u0000".toByteArray()
        private val SERVER = "adb pair server\u0000".toByteArray()

        /** Two points nobody knows the logarithm of, found by hashing these words. */
        val M = pointFrom("edwards25519 point generation seed (M)")
        val N = pointFrom("edwards25519 point generation seed (N)")

        fun pointFrom(seed: String): Edwards {
            var v = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
            while (true) {
                Edwards.decode(v)?.let { return it }
                v = MessageDigest.getInstance("SHA-256").digest(v)
            }
        }

        fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)
    }
}

/** Encrypts what the two sides tell each other once they agree. Each direction counts for itself. */
class PairingCipher internal constructor(agreed: ByteArray) {
    private val key = SecretKeySpec(hkdf(agreed, "adb pairing_auth aes-128-gcm key".toByteArray(), 16), "AES")
    private var sent = 0L
    private var received = 0L

    fun encrypt(plain: ByteArray): ByteArray = run(Cipher.ENCRYPT_MODE, sent++, plain)

    /** Throws when the other side used a different code. */
    fun decrypt(sealed: ByteArray): ByteArray = run(Cipher.DECRYPT_MODE, received++, sealed)

    private fun run(mode: Int, count: Long, data: ByteArray): ByteArray {
        val nonce = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).putLong(count).array()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, key, GCMParameterSpec(128, nonce))
        return cipher.doFinal(data)
    }

    internal companion object {
        /** HKDF with SHA-256 and no salt; one block is enough for the sizes needed here. */
        fun hkdf(material: ByteArray, info: ByteArray, size: Int): ByteArray {
            require(size <= 32)
            val extracted = hmac(ByteArray(32), material)
            return hmac(extracted, info + 1).copyOf(size)
        }

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }
}

/** Framing of the pairing conversation. */
object PairingWire {
    const val TYPE_SPAKE2 = 0
    const val TYPE_PEER_INFO = 1
    const val HEADER_SIZE = 6
    private const val VERSION = 1
    private const val PEER_INFO_SIZE = 8192
    private const val MAX_PAYLOAD = 2 * PEER_INFO_SIZE

    fun header(type: Int, size: Int): ByteArray =
        ByteBuffer.allocate(HEADER_SIZE).put(VERSION.toByte()).put(type.toByte()).putInt(size).array()

    /** Returns the size of what follows; throws when it is not what was expected. */
    fun readHeader(bytes: ByteArray, type: Int): Int {
        val b = ByteBuffer.wrap(bytes)
        val version = b.get().toInt()
        val got = b.get().toInt()
        val size = b.getInt()
        if (version != VERSION || got != type || size !in 1..MAX_PAYLOAD) {
            throw AdbException("unexpected pairing message (version $version, type $got, size $size)")
        }
        return size
    }

    /** Our public key in the fixed-size box both sides exchange. */
    fun peerInfo(publicKey: ByteArray): ByteArray {
        require(publicKey.size < PEER_INFO_SIZE - 1)
        // Byte 0 = kind, 0 being "RSA public key"; the rest is padded with zeros.
        return ByteArray(PEER_INFO_SIZE).also { publicKey.copyInto(it, 1) }
    }
}

class AdbException(message: String, cause: Throwable? = null) : Exception(message, cause)
