package com.essam.holdfast.core.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.Calendar
import java.util.TimeZone

/** Who we are towards the phone's debugging service: an RSA key and a certificate made from it. */
class AdbKey private constructor(val privateKey: PrivateKey, private val modulus: BigInteger, private val exponent: BigInteger) {

    /** The form in which the key can be stored. */
    val encoded: ByteArray get() = privateKey.encoded

    /** The public key as adb writes it into its list of trusted computers: `base64 name`. */
    fun publicKey(name: String): ByteArray {
        val words = MODULUS_BYTES / 4
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = (r32 - modulus.mod(r32).modInverse(r32)).mod(r32)
        val rr = BigInteger.ONE.shiftLeft(MODULUS_BYTES * 8 * 2).mod(modulus)
        val struct = ByteBuffer.allocate(4 + 4 + 2 * MODULUS_BYTES + 4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(words)
            .putInt(n0inv.toInt())
            .put(modulus.toLittleEndian(MODULUS_BYTES))
            .put(rr.toLittleEndian(MODULUS_BYTES))
            .putInt(exponent.toInt())
        return Base64.getEncoder().encode(struct.array()) + " $name\u0000".toByteArray()
    }

    /** Self-signed; the phone looks only at the key inside. */
    val certificate: X509Certificate by lazy {
        val algorithm = Der.sequence(Der.oid(SHA256_WITH_RSA), Der.NULL)
        val name = Der.sequence(Der.set(Der.sequence(Der.oid(COMMON_NAME), Der.text("Holdfast"))))
        val keyInfo = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent)).encoded
        val body = Der.sequence(
            Der.tagged(0, Der.number(TWO)),
            Der.number(BigInteger.ONE),
            algorithm,
            name,
            Der.sequence(Der.time(2020), Der.time(2049)),
            name,
            keyInfo,
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(privateKey)
            update(body)
            sign()
        }
        val whole = Der.sequence(body, algorithm, Der.bits(signature))
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(whole)) as X509Certificate
    }

    companion object {
        private const val MODULUS_BYTES = 256
        private const val SHA256_WITH_RSA = "1.2.840.113549.1.1.11"
        private const val COMMON_NAME = "2.5.4.3"

        fun create(): AdbKey {
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(MODULUS_BYTES * 8) }.generateKeyPair()
            return of(pair.private.encoded)
        }

        fun of(encoded: ByteArray): AdbKey {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(encoded)) as RSAPrivateCrtKey
            return AdbKey(key, key.modulus, key.publicExponent)
        }
    }
}

/** The handful of DER shapes a certificate needs. */
internal object Der {
    val NULL = byteArrayOf(5, 0)

    fun sequence(vararg parts: ByteArray) = wrap(0x30, parts)
    fun set(vararg parts: ByteArray) = wrap(0x31, parts)
    fun tagged(number: Int, part: ByteArray) = wrap(0xA0 or number, arrayOf(part))
    fun number(value: BigInteger) = wrap(0x02, arrayOf(value.toByteArray()))
    fun text(value: String) = wrap(0x0C, arrayOf(value.toByteArray()))
    fun bits(value: ByteArray) = wrap(0x03, arrayOf(byteArrayOf(0), value))

    /** 1 January of that year. Two-digit years mean 1950 to 2049. */
    fun time(year: Int): ByteArray {
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { clear(); set(year, Calendar.JANUARY, 1) }
        val text = "%02d%02d%02d000000Z".format(
            java.util.Locale.ROOT, c.get(Calendar.YEAR) % 100, c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
        )
        return wrap(0x17, arrayOf(text.toByteArray()))
    }

    fun oid(dotted: String): ByteArray {
        val n = dotted.split('.').map { it.toInt() }
        val out = ByteArrayOutputStream()
        out.write(n[0] * 40 + n[1])
        for (v in n.drop(2)) {
            val groups = generateSequence(v) { if (it >= 128) it / 128 else null }.map { it % 128 }.toList().asReversed()
            groups.forEachIndexed { i, g -> out.write(if (i < groups.size - 1) g or 0x80 else g) }
        }
        return wrap(0x06, arrayOf(out.toByteArray()))
    }

    private fun wrap(tag: Int, parts: Array<out ByteArray>): ByteArray {
        val size = parts.sumOf { it.size }
        val out = ByteArrayOutputStream()
        out.write(tag)
        if (size < 128) {
            out.write(size)
        } else {
            val length = BigInteger.valueOf(size.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            out.write(0x80 or length.size)
            out.write(length.toByteArray())
        }
        parts.forEach(out::write)
        return out.toByteArray()
    }
}
