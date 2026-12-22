package com.essam.holdfast.core.adb

import java.math.BigInteger

/**
 * Just enough of the curve edwards25519 for one pairing.
 *
 * Written for clarity, not for speed or against timing attacks: it runs once, on the phone itself,
 * with a code that is worthless a moment later.
 */
internal class Edwards private constructor(
    private val x: BigInteger, private val y: BigInteger, private val z: BigInteger, private val t: BigInteger,
) {
    operator fun plus(o: Edwards): Edwards {
        // Unified addition in extended coordinates; valid for doubling as well.
        val a = (x * o.x).mod(P)
        val b = (y * o.y).mod(P)
        val c = (t * D % P * o.t).mod(P)
        val e = ((x + y) * (o.x + o.y) - a - b).mod(P)
        val zz = (z * o.z).mod(P)
        val f = zz - c
        val g = zz + c
        val h = a + b
        return Edwards((e * f).mod(P), (g * h).mod(P), (f * g).mod(P), (e * h).mod(P))
    }

    operator fun minus(o: Edwards): Edwards = this + Edwards((P - o.x).mod(P), o.y, o.z, (P - o.t).mod(P))

    operator fun times(scalar: BigInteger): Edwards {
        var out = ZERO
        for (i in scalar.bitLength() - 1 downTo 0) {
            out += out
            if (scalar.testBit(i)) out += this
        }
        return out
    }

    /** 32 bytes: y, little-endian, with the lowest bit of x on top. */
    fun encode(): ByteArray {
        val inverse = z.modInverse(P)
        val ax = (x * inverse).mod(P)
        val ay = (y * inverse).mod(P)
        val out = ay.toLittleEndian(32)
        if (ax.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    companion object {
        val P: BigInteger = TWO.pow(255) - 19.toBigInteger()

        /** Order of the large subgroup. */
        val L: BigInteger = TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")

        private val D = (-121665).toBigInteger().mod(P) * 121666.toBigInteger().modInverse(P) % P
        private val ROOT_OF_MINUS_ONE = TWO.modPow((P - BigInteger.ONE) / 4.toBigInteger(), P)

        val ZERO = Edwards(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

        /** y = 4/5, x even. */
        val BASE: Edwards = decode((4.toBigInteger() * 5.toBigInteger().modInverse(P)).mod(P).toLittleEndian(32))!!

        /** Null when the bytes are not a point of the curve. */
        fun decode(bytes: ByteArray): Edwards? {
            if (bytes.size != 32) return null
            val wantOdd = bytes[31].toInt() and 0x80 != 0
            val copy = bytes.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
            val y = fromLittleEndian(copy)
            if (y >= P) return null
            val yy = (y * y).mod(P)
            // x² = (y² - 1) / (d·y² + 1)
            val xx = ((yy - BigInteger.ONE) * (D * yy + BigInteger.ONE).modInverse(P)).mod(P)
            var x = xx.modPow((P + 3.toBigInteger()) / 8.toBigInteger(), P)
            if ((x * x - xx).mod(P) != BigInteger.ZERO) x = (x * ROOT_OF_MINUS_ONE).mod(P)
            if ((x * x - xx).mod(P) != BigInteger.ZERO) return null
            if (x == BigInteger.ZERO && wantOdd) return null
            if (x.testBit(0) != wantOdd) x = P - x
            return Edwards(x, y, BigInteger.ONE, (x * y).mod(P))
        }
    }
}

/** BigInteger.TWO exists only from Android 13 on. */
internal val TWO: BigInteger = BigInteger.valueOf(2)

internal fun BigInteger.toLittleEndian(size: Int): ByteArray {
    val big = toByteArray()
    val out = ByteArray(size)
    for (i in big.indices) {
        val at = big.size - 1 - i
        if (at < size) out[at] = big[i]
    }
    return out
}

internal fun fromLittleEndian(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())
