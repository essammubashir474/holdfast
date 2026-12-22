package com.essam.holdfast.setup

import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.essam.holdfast.core.adb.AdbMessage
import com.essam.holdfast.guard.Guard
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Finds this phone's debugging ports by knocking on its own doors, for when the network's service
 * directory has nothing to say. Never leaves 127.0.0.1, where a closed port answers in microseconds.
 */
class PortScan(private val adb: LocalAdb) {
    class Found(val pairing: Int, val connect: Int)

    private var round = 0

    /**
     * Looks in the likely places, and every third time everywhere.
     *
     * @param known ports to leave alone: the pairing server gives up after twenty odd visitors
     */
    fun run(known: Set<Int>): Found {
        var pairing = 0
        var connect = 0
        val began = SystemClock.elapsedRealtime()
        val places = if (round++ % 3 == 2) FIRST..LAST else LIKELY
        val taken = places.filter { it !in known && isTaken(it) }
        for (port in taken) {
            if (pairing != 0 && connect != 0) break
            when {
                connect == 0 && speaksAdb(port) -> connect = port
                pairing == 0 && adb.isPairingServer(port) -> pairing = port
            }
        }
        val took = SystemClock.elapsedRealtime() - began
        Log.i(Guard.TAG, "${taken.size} ports in use, $took ms, pairing on $pairing, debugging on $connect")
        return Found(pairing, connect)
    }

    /**
     * Whether somebody uses this port, found out by trying to take it for a moment. Connecting to
     * all of them would be the obvious way, but Android sends every connect() through its network
     * daemon first, which turned a second into a quarter of a minute.
     */
    private fun isTaken(port: Int): Boolean {
        val fd = Os.socket(OsConstants.AF_INET, OsConstants.SOCK_STREAM, 0)
        return try {
            Os.bind(fd, LOOPBACK, port)
            false
        } catch (e: ErrnoException) {
            e.errno == OsConstants.EADDRINUSE
        } finally {
            Os.close(fd)
        }
    }

    /** The debugging service answers a greeting by asking for encryption. */
    private fun speaksAdb(port: Int): Boolean = runCatching {
        Socket().use {
            it.soTimeout = 400
            it.connect(InetSocketAddress(LOOPBACK, port), 400)
            AdbMessage(AdbMessage.CNXN, 0x01000001, 4096, "host::".toByteArray()).writeTo(it.getOutputStream())
            AdbMessage.readFrom(it.getInputStream()).command == AdbMessage.STLS
        }
    }.getOrDefault(false)

    private companion object {
        const val FIRST = 32_768
        const val LAST = 60_999

        /** Where Linux begins to look when a server asks for "any port": odd, in the lower half. */
        val LIKELY = (FIRST + 1)..(FIRST + LAST) / 2 step 2
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
