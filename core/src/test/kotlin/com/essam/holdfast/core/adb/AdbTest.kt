package com.essam.holdfast.core.adb

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.AEADBadTagException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

class EdwardsTest {
    @Test
    fun publishedKeyPair() {
        // RFC 8032, section 7.1, test 1.
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val h = MessageDigest.getInstance("SHA-512").digest(seed).copyOf(32)
        h[0] = (h[0].toInt() and 248).toByte()
        h[31] = (h[31].toInt() and 127 or 64).toByte()
        val public = Edwards.BASE * fromLittleEndian(h)
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", public.encode().hex())
    }

    @Test
    fun theGroupClosesAfterItsOrder() {
        assertEquals(Edwards.ZERO.encode().hex(), (Edwards.BASE * Edwards.L).encode().hex())
    }

    @Test
    fun encodingGoesBothWays() {
        val p = Edwards.BASE * BigInteger("123456789012345678901234567890")
        assertEquals(p.encode().hex(), assertNotNull(Edwards.decode(p.encode())).encode().hex())
        assertEquals(Edwards.ZERO.encode().hex(), (p - p).encode().hex())
    }

    @Test
    fun notEveryNumberIsAPoint() {
        assertNull(Edwards.decode(ByteArray(32) { 2 }.also { it[31] = 0 }.let { b -> (0..255).map { i -> b.copyOf().also { it[0] = i.toByte() } }.first { Edwards.decode(it) == null } }))
        assertNull(Edwards.decode(ByteArray(31)))
    }
}

class PairingTest {
    private val code = "482915".toByteArray() + ByteArray(64) { it.toByte() }

    @Test
    fun theTwoMaskPointsAreTheOnesBoringSslUses() {
        // third_party/boringssl/crypto/curve25519/spake25519.c
        assertEquals("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e", PairingSecret.M.encode().hex())
        assertEquals("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778", PairingSecret.N.encode().hex())
    }

    private fun side(client: Boolean, password: ByteArray, salt: Int) =
        PairingSecret(client, password, ByteArray(64) { (it * 7 + salt).toByte() })

    @Test
    fun theSameCodeLeadsToTheSameKey() {
        val phone = side(false, code, 3)
        val us = side(true, code, 11)
        val ours = assertNotNull(us.finish(phone.message))
        val theirs = assertNotNull(phone.finish(us.message))
        assertContentEquals("hello".toByteArray(), theirs.decrypt(ours.encrypt("hello".toByteArray())))
        assertContentEquals("again".toByteArray(), theirs.decrypt(ours.encrypt("again".toByteArray())))
        assertContentEquals("back".toByteArray(), ours.decrypt(theirs.encrypt("back".toByteArray())))
    }

    @Test
    fun aWrongCodeIsNoticed() {
        val phone = side(false, code, 3)
        val us = side(true, "482916".toByteArray() + code.drop(6).toByteArray(), 11)
        val ours = assertNotNull(us.finish(phone.message))
        val theirs = assertNotNull(phone.finish(us.message))
        assertFailsWith<AEADBadTagException> { ours.decrypt(theirs.encrypt("x".toByteArray())) }
    }

    @Test
    fun hkdfWithoutSaltOrInfo() {
        // RFC 5869, test case 3, first 32 bytes.
        val okm = PairingCipher.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), 32)
        assertEquals("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d", okm.hex())
    }

    @Test
    fun framing() {
        val h = PairingWire.header(PairingWire.TYPE_PEER_INFO, 8208)
        assertEquals("010100002010", h.hex())
        assertEquals(8208, PairingWire.readHeader(h, PairingWire.TYPE_PEER_INFO))
        assertFailsWith<AdbException> { PairingWire.readHeader(h, PairingWire.TYPE_SPAKE2) }
        assertFailsWith<AdbException> { PairingWire.readHeader(hex("0100ffffffff"), PairingWire.TYPE_SPAKE2) }
        assertEquals(8192, PairingWire.peerInfo("key".toByteArray()).size)
    }
}

class AdbKeyTest {
    /** Made with `adb keygen` for this test and used nowhere else. */
    private fun resource(name: String) = javaClass.classLoader.getResource(name)!!.readText()

    @Test
    fun publicKeyIsWrittenLikeAdbWritesIt() {
        val pem = resource("throwaway_adbkey").lines().filterNot { it.startsWith("-----") }.joinToString("")
        val key = AdbKey.of(Base64.getDecoder().decode(pem))
        val expected = resource("throwaway_adbkey.pub").trim().substringBefore(' ')
        assertEquals(expected, String(key.publicKey("me")).substringBefore(' '))
        assertEquals("me\u0000", String(key.publicKey("me")).substringAfter(' '))
    }

    @Test
    fun certificateIsWellFormedAndOurs() {
        val key = AdbKey.create()
        val cert = key.certificate
        cert.verify(cert.publicKey)
        cert.checkValidity()
        assertEquals("CN=Holdfast", cert.subjectX500Principal.name)
        assertEquals(3, cert.version)
        // The same key after a round trip through storage.
        assertContentEquals(key.publicKey("a"), AdbKey.of(key.encoded).publicKey("a"))
    }

    @Test
    fun derNumbersAndNames() {
        assertEquals("06092a864886f70d01010b", Der.oid("1.2.840.113549.1.1.11").hex())
        assertEquals("170d3230303130313030303030305a", Der.time(2020).hex())
        assertEquals("30820100", Der.sequence(ByteArray(256)).copyOf(4).hex())
    }
}

class AdbShellTest {
    @Test
    fun messagesSurviveTheWire() {
        val out = ByteArrayOutputStream()
        AdbMessage(AdbMessage.OPEN, 1, 2, "shell:ls".toByteArray()).writeTo(out)
        val back = AdbMessage.readFrom(ByteArrayInputStream(out.toByteArray()))
        assertEquals("OPEN(1, 2, 8 bytes)", back.toString())
        assertFailsWith<AdbException> { AdbMessage.readFrom(ByteArrayInputStream(ByteArray(24) { 1 })) }
    }

    @Test
    fun shellPacketsCutAnywhere() {
        val stream = hex("0103000000") + "ab\n".toByteArray() + hex("0202000000") + "e\n".toByteArray() + hex("030100000007")
        for (cut in 1 until stream.size) {
            val p = ShellPackets()
            stream.toList().chunked(cut).forEach { p.add(it.toByteArray()) }
            val result = assertNotNull(p.result(), "cut into $cut")
            assertEquals("ab\ne\n", result.output)
            assertEquals(7, result.exitCode)
        }
    }

    @Test
    fun aWholeConversation() {
        // What the phone says, prepared in advance: encryption, hello, okay, output, end.
        fun ByteArrayOutputStream.say(m: AdbMessage) = m.writeTo(this)
        val plain = ByteArrayOutputStream().apply { say(AdbMessage(AdbMessage.STLS, 0x01000000, 0)) }
        val sealed = ByteArrayOutputStream().apply {
            say(AdbMessage(AdbMessage.CNXN, 0x01000001, 4096, "device::".toByteArray()))
            say(AdbMessage(AdbMessage.OKAY, 9, 1))
            say(AdbMessage(AdbMessage.WRTE, 9, 1, hex("0102000000") + "hi".toByteArray()))
            say(AdbMessage(AdbMessage.WRTE, 9, 1, hex("030100000000")))
            say(AdbMessage(AdbMessage.CLSE, 9, 1))
        }
        val heard = ByteArrayOutputStream()
        val shell = AdbShell(ByteArrayInputStream(plain.toByteArray()), ByteArrayOutputStream())
        shell.connect { ByteArrayInputStream(sealed.toByteArray()) to heard }
        val result = shell.run("echo hi")
        assertEquals("hi", result.output)
        assertEquals(0, result.exitCode)

        val said = ByteArrayInputStream(heard.toByteArray())
        assertEquals("shell,v2,raw:echo hi\u0000", String(AdbMessage.readFrom(said).data))
        assertEquals(listOf(AdbMessage.OKAY, AdbMessage.OKAY, AdbMessage.CLSE), List(3) { AdbMessage.readFrom(said).command })
    }
}
