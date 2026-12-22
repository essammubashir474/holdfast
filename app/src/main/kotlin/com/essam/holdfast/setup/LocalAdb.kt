package com.essam.holdfast.setup

import android.annotation.SuppressLint
import android.content.Context
import com.essam.holdfast.core.adb.AdbException
import com.essam.holdfast.core.adb.AdbKey
import com.essam.holdfast.core.adb.AdbShell
import com.essam.holdfast.core.adb.PairingSecret
import com.essam.holdfast.core.adb.PairingWire
import com.essam.holdfast.core.adb.ShellResult
import com.essam.holdfast.sys.Sys
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.X509Certificate
import javax.crypto.AEADBadTagException
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

/**
 * A client for the debugging service of the phone it runs on, and of no other: it can only ever
 * reach 127.0.0.1.
 */
class LocalAdb(context: Context) {
    private val keyFile = File(context.filesDir, "adb.key")
    private val pairedMark = File(context.filesDir, "adb.paired")

    /** The phone has accepted our key before. It may have forgotten it since. */
    var isPaired: Boolean
        get() = pairedMark.exists()
        set(yes) {
            if (yes) pairedMark.createNewFile() else pairedMark.delete()
        }

    /** Made once. The phone lists it under Wireless debugging, where it can be removed. */
    private val key: AdbKey by lazy {
        runCatching { AdbKey.of(keyFile.readBytes()) }.getOrElse {
            AdbKey.create().also { fresh -> keyFile.writeBytes(fresh.encoded) }
        }
    }

    class WrongCode : Exception()

    /** Makes the phone trust our key. Throws [WrongCode] when the six digits were not the right ones. */
    fun pair(port: Int, code: String) {
        open(port).use { plain ->
            val tls = secure(plain, port)
            // The code is tied to this very connection, so nobody can sit in the middle.
            val secret = PairingSecret(code.toByteArray() + exportKey(tls))
            val out = tls.outputStream
            val input = DataInputStream(tls.inputStream)

            out.write(PairingWire.header(PairingWire.TYPE_SPAKE2, secret.message.size) + secret.message)
            out.flush()
            val theirs = input.packet(PairingWire.TYPE_SPAKE2)
            val cipher = secret.finish(theirs) ?: throw AdbException("the phone sent nonsense")

            val info = cipher.encrypt(PairingWire.peerInfo(key.publicKey(NAME)))
            out.write(PairingWire.header(PairingWire.TYPE_PEER_INFO, info.size) + info)
            out.flush()
            try {
                cipher.decrypt(input.packet(PairingWire.TYPE_PEER_INFO))
            } catch (e: AEADBadTagException) {
                throw WrongCode()
            } catch (e: java.io.EOFException) {
                // The phone hangs up without a word when it cannot read our side.
                throw WrongCode()
            }
        }
    }

    /** The pairing server is recognised by the certificate it makes up for itself. */
    fun isPairingServer(port: Int): Boolean = runCatching {
        open(port, timeoutMs = 1_500).use { plain ->
            val shown = secure(plain, port).session.peerCertificates.firstOrNull() as X509Certificate?
            val name = shown?.subjectX500Principal?.name.orEmpty()
            "CN=Adb" in name && "O=Android" in name
        }
    }.getOrDefault(false)

    /** Runs a command as the adb shell user. The phone has to know our key already. */
    fun run(port: Int, command: String): ShellResult = open(port).use { plain ->
        val shell = AdbShell(plain.inputStream.buffered(0x10000), plain.outputStream)
        shell.connect {
            val tls = secure(plain, port)
            tls.inputStream.buffered(0x10000) to tls.outputStream
        }
        shell.run(command)
    }

    private fun DataInputStream.packet(type: Int): ByteArray {
        val header = ByteArray(PairingWire.HEADER_SIZE).also(::readFully)
        return ByteArray(PairingWire.readHeader(header, type)).also(::readFully)
    }

    private fun open(port: Int, timeoutMs: Int = 60_000) = Socket().apply {
        tcpNoDelay = true
        soTimeout = timeoutMs
        connect(InetSocketAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port), 5_000)
    }

    private fun secure(plain: Socket, port: Int): SSLSocket {
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(Identity()), arrayOf(Anyone), null)
        val tls = context.socketFactory.createSocket(plain, "127.0.0.1", port, true) as SSLSocket
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.startHandshake()
        return tls
    }

    private fun exportKey(tls: SSLSocket): ByteArray {
        Sys.unlock()
        // Android's TLS library has had this since version 10, but not in the public API.
        val export = Class.forName("com.android.org.conscrypt.Conscrypt").getMethod(
            "exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType,
        )
        // The label carries its closing zero byte: adb takes sizeof() of a C string.
        return export.invoke(null, tls, "adb-label\u0000", null, 64) as ByteArray?
            ?: throw AdbException("no key material from the TLS connection")
    }

    private inner class Identity : X509ExtendedKeyManager() {
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = NAME
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = NAME
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(key.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = key.privateKey
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String> = arrayOf(NAME)
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
    }

    /**
     * The debugging service shows a certificate it has just made up, so there is nothing to check.
     * What proves the other side is the code when pairing, and 127.0.0.1 always.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object Anyone : X509ExtendedTrustManager() {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = Unit
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, socket: Socket?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?, engine: SSLEngine?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private companion object {
        const val NAME = "Holdfast"
    }
}
