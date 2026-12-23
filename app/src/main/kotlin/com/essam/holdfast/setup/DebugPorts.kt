package com.essam.holdfast.setup

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.essam.holdfast.guard.Guard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The ports on which this phone's wireless debugging listens. They change every time, and the
 * phone announces them in the network's service directory; 0 while there is none.
 */
class DebugPorts(context: Context, private val scan: PortScan) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val knocker = Executors.newSingleThreadScheduledExecutor()
    private val main = Handler(Looper.getMainLooper())

    private val pairingPort = MutableStateFlow(0)
    private val connectPort = MutableStateFlow(0)

    /** Open only while the phone shows a pairing code. */
    val pairing: StateFlow<Int> = pairingPort

    /** Open while wireless debugging is on. */
    val connect: StateFlow<Int> = connectPort

    private val searches = listOf(Search("_adb-tls-pairing._tcp", pairingPort), Search("_adb-tls-connect._tcp", connectPort))

    fun start() {
        searches.forEach {
            runCatching { nsd.discoverServices(it.type, NsdManager.PROTOCOL_DNS_SD, it) }
                .onFailure { e -> Log.w(Guard.TAG, "cannot search for ${it.type}: $e") }
        }
        // The directory gets a head start.
        knocker.scheduleWithFixedDelay(::knock, 4, 4, TimeUnit.SECONDS)
    }

    fun stop() {
        knocker.shutdownNow()
        searches.forEach { runCatching { nsd.stopServiceDiscovery(it) } }
    }

    private fun knock() {
        val known = setOf(pairingPort.value, connectPort.value) - 0
        if (known.size == 2) return
        val found = scan.run(known)
        // The directory may have answered in the meantime. Its word counts.
        pairingPort.compareAndSet(0, found.pairing)
        connectPort.compareAndSet(0, found.connect)
    }

    /** Nobody answered there any more: look for a new one. */
    fun forget(port: Int) {
        pairingPort.compareAndSet(port, 0)
        connectPort.compareAndSet(port, 0)
    }

    private inner class Search(val type: String, val port: MutableStateFlow<Int>) : NsdManager.DiscoveryListener {
        private var ours = ""

        override fun onServiceFound(info: NsdServiceInfo) = resolve(info, tries = 5)

        override fun onServiceLost(info: NsdServiceInfo) {
            if (info.serviceName == ours) {
                ours = ""
                port.value = 0
            }
        }

        @Suppress("DEPRECATION") // Its successor exists only from Android 14 on; this one still works there.
        private fun resolve(info: NsdServiceInfo, tries: Int) {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onServiceResolved(found: NsdServiceInfo) {
                    if (!isThisPhone(found.host)) return
                    ours = found.serviceName
                    port.value = found.port
                    Log.i(Guard.TAG, "the phone announces $type on ${found.port}")
                }

                override fun onResolveFailed(failed: NsdServiceInfo, error: Int) {
                    // Older versions answer only one such question at a time.
                    if (tries > 1) main.postDelayed({ resolve(info, tries - 1) }, 300)
                }
            })
        }

        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) {
            Log.w(Guard.TAG, "search for $type refused: $error")
        }
    }

    /** Other phones on the same Wi-Fi may be pairing too. They are none of our business. */
    private fun isThisPhone(host: InetAddress?): Boolean = host != null && runCatching {
        host.isLoopbackAddress || NetworkInterface.getByInetAddress(host) != null
    }.getOrDefault(false)
}
