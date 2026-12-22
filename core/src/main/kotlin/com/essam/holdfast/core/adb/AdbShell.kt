package com.essam.holdfast.core.adb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One message of the adb protocol (packages/modules/adb/docs/dev/protocol.md). */
class AdbMessage(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray = ByteArray(0)) {
    fun writeTo(out: OutputStream) {
        val head = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size)
            // A checksum was dropped with protocol version 0x01000001; the last word is a plain check.
            .putInt(0).putInt(command.inv())
        out.write(head.array() + data)
        out.flush()
    }

    override fun toString() = "${name(command)}($arg0, $arg1, ${data.size} bytes)"

    companion object {
        private const val HEADER = 24
        private const val MAX_DATA = 1024 * 1024

        const val CNXN = 0x4e584e43
        const val STLS = 0x534c5453
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val CLSE = 0x45534c43

        fun readFrom(input: InputStream): AdbMessage {
            val stream = DataInputStream(input)
            val head = ByteArray(HEADER).also(stream::readFully)
            val b = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
            val command = b.getInt()
            val arg0 = b.getInt()
            val arg1 = b.getInt()
            val size = b.getInt()
            b.getInt()
            if (b.getInt() != command.inv() || size !in 0..MAX_DATA) throw AdbException("not an adb message")
            return AdbMessage(command, arg0, arg1, ByteArray(size).also(stream::readFully))
        }

        private fun name(command: Int) =
            String(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(command).array())
    }
}

class ShellResult(val exitCode: Int, val output: String)

/** Runs one command after another over an adb connection. The caller provides the encryption. */
class AdbShell(private var input: InputStream, private var output: OutputStream) {
    private var nextId = 1

    /**
     * @param toTls called when the phone asks for encryption, which it always does over Wi-Fi;
     *   returns the encrypted streams
     */
    fun connect(toTls: () -> Pair<InputStream, OutputStream>) {
        AdbMessage(AdbMessage.CNXN, VERSION, MAX_DATA, "host::features=shell_v2,cmd".toByteArray()).writeTo(output)
        val asked = AdbMessage.readFrom(input)
        if (asked.command != AdbMessage.STLS) throw AdbException("expected encryption, got $asked")
        AdbMessage(AdbMessage.STLS, TLS_VERSION, 0).writeTo(output)
        val (i, o) = toTls()
        input = i
        output = o
        val hello = AdbMessage.readFrom(input)
        if (hello.command != AdbMessage.CNXN) throw AdbException("the phone does not know this key: $hello")
    }

    fun run(command: String): ShellResult {
        val id = nextId++
        AdbMessage(AdbMessage.OPEN, id, 0, "shell,v2,raw:$command\u0000".toByteArray()).writeTo(output)
        val packets = ShellPackets()
        while (true) {
            val m = AdbMessage.readFrom(input)
            // Leftovers of an earlier command are answered and otherwise ignored.
            if (m.arg1 != id) continue
            when (m.command) {
                AdbMessage.OKAY -> Unit
                AdbMessage.WRTE -> {
                    packets.add(m.data)
                    AdbMessage(AdbMessage.OKAY, id, m.arg0).writeTo(output)
                }
                AdbMessage.CLSE -> {
                    if (m.arg0 != 0) AdbMessage(AdbMessage.CLSE, id, m.arg0).writeTo(output)
                    return packets.result() ?: throw AdbException("the phone refused the command")
                }
                else -> throw AdbException("unexpected $m")
            }
        }
    }

    private companion object {
        const val VERSION = 0x01000001
        const val TLS_VERSION = 0x01000000
        const val MAX_DATA = 256 * 1024
    }
}

/** Takes the "shell v2" stream apart: `kind, length, data`, cut anywhere. */
internal class ShellPackets {
    private val pending = ByteArrayOutputStream()
    private val text = ByteArrayOutputStream()
    private var exit: Int? = null

    fun add(data: ByteArray) {
        pending.write(data)
        val all = ByteBuffer.wrap(pending.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
        var used = 0
        while (all.remaining() >= 5) {
            val kind = all.get().toInt()
            val size = all.getInt()
            if (size < 0) throw AdbException("broken shell packet")
            if (all.remaining() < size) break
            val part = ByteArray(size).also(all::get)
            when (kind) {
                STDOUT, STDERR -> text.write(part)
                EXIT -> exit = part.firstOrNull()?.toInt()?.and(0xff) ?: 0
            }
            used = all.position()
        }
        val rest = pending.toByteArray().copyOfRange(used, pending.size())
        pending.reset()
        pending.write(rest)
    }

    fun result(): ShellResult? = exit?.let { ShellResult(it, text.toString(Charsets.UTF_8.name())) }

    private companion object {
        const val STDOUT = 1
        const val STDERR = 2
        const val EXIT = 3
    }
}
