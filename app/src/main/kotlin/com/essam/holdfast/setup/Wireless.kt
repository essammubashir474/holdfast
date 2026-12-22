package com.essam.holdfast.setup

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import android.util.Log
import com.essam.holdfast.guard.Guard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException

/**
 * The setup without a computer: Holdfast talks to this phone's own debugging service, the one a
 * computer would talk to, after the owner has typed in the code the phone shows.
 */
class Wireless(private val context: Context) {
    sealed interface State {
        data object Off : State

        /** Looking for the pairing service. The owner still has to open "pair with a code". */
        data object Waiting : State

        /** The phone shows a code. */
        data object CodeWanted : State
        data object Working : State
        data object Done : State
        data class Failed(val why: Why) : State
    }

    enum class Why {
        /** The code did not match. */
        WRONG_CODE,

        /** Paired, but the phone did not open the connection. */
        NO_CONNECTION,

        /** Connected, but a step of the setup was refused. */
        REFUSED,
    }

    private val flow = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = flow

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val adb = LocalAdb(context)

    /** We switched wireless debugging on ourselves, and it is still on. */
    @Volatile
    private var openedByUs = false
    private val ports = DebugPorts(context, PortScan(adb))

    fun start() {
        flow.value = if (adb.isPaired) State.Working else State.Waiting
        ports.start()
        scope.launch {
            again()?.let {
                flow.value = it
                return@launch
            }
            flow.value = State.Waiting
            ports.pairing.collect { port ->
                val now = flow.value
                when {
                    port != 0 && (now == State.Waiting || now is State.Failed) -> flow.value = State.CodeWanted
                    port == 0 && now == State.CodeWanted -> flow.value = State.Waiting
                }
            }
        }
    }

    fun stop() {
        scope.cancel()
        ports.stop()
        // Opened for nothing: it must not stay open behind its owner's back.
        if (openedByUs) closeDoor()
    }

    /**
     * The setup once more, for apps chosen since. The phone knows our key by now, and we may switch
     * wireless debugging on ourselves, so nobody has to type anything. Null when it did not work
     * out: phones forget a key that was not used for a week.
     */
    private suspend fun again(): State? {
        if (!adb.isPaired) return null
        val wasOpen = Settings.Global.getInt(context.contentResolver, DOOR, 0) == 1
        runCatching { Settings.Global.putInt(context.contentResolver, DOOR, 1) }.onFailure { return null }
        openedByUs = !wasOpen
        // On a Wi-Fi it does not know yet the phone asks its owner first.
        val patience = if (isOnWifi()) ASK_MS else CONNECT_MS
        withTimeoutOrNull(patience) { ports.connect.first { it != 0 } } ?: return null
        val end = runSetup()
        if (end == State.Failed(Why.NO_CONNECTION)) {
            Log.i(Guard.TAG, "the phone does not know our key any more")
            adb.isPaired = false
            return null
        }
        return end
    }

    private fun isOnWifi(): Boolean {
        val networks = context.getSystemService(ConnectivityManager::class.java)
        return networks.getNetworkCapabilities(networks.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    fun onCode(text: String) {
        // Whatever digits the keyboard writes: ٤٨٢٩١٥ is as good as 482915.
        val code = text.filter(Char::isDigit).map { it.digitToInt() }.joinToString("")
        if (code.length != 6) {
            flow.value = State.Failed(Why.WRONG_CODE)
            return
        }
        flow.value = State.Working
        scope.launch {
            flow.value = try {
                pair(code)
                Log.i(Guard.TAG, "paired")
                runSetup()
            } catch (e: Exception) {
                Log.w(Guard.TAG, "pairing failed: ${e.javaClass.simpleName} ${e.message}")
                State.Failed(Why.WRONG_CODE)
            }
        }
    }

    /**
     * The code may belong to a page that was opened a moment ago, after an earlier one was closed.
     * Then the port we know is the old one, and the new one is about to be found.
     */
    private suspend fun pair(code: String) {
        for (attempt in 1..2) {
            val port = withTimeoutOrNull(PAIRING_MS) { ports.pairing.first { it != 0 } } ?: break
            try {
                return adb.pair(port, code)
            } catch (e: ConnectException) {
                ports.forget(port)
            }
        }
        throw ConnectException("no page with a code is open")
    }

    private suspend fun runSetup(): State {
        // The phone needs a moment before it accepts a key it has just learned.
        for (attempt in 1..5) {
            val port = withTimeoutOrNull(CONNECT_MS) { ports.connect.first { it != 0 } }
                ?: return State.Failed(Why.NO_CONNECTION)
            try {
                return setUp(port)
            } catch (e: Exception) {
                Log.w(Guard.TAG, "connection attempt $attempt failed: $e")
                if (e is ConnectException) ports.forget(port)
                delay(500L * attempt)
            }
        }
        return State.Failed(Why.NO_CONNECTION)
    }

    private fun setUp(port: Int): State {
        // Fresh from the app, in case somebody has tidied up in the meantime.
        SetupScript.write(context)
        val result = adb.run(port, SetupScript.LOCAL_COMMAND)
        Log.i(Guard.TAG, "setup ended with ${result.exitCode}:\n${result.output}")
        adb.isPaired = true
        // Wireless debugging was only needed for this, and an open door is no good on a shared Wi-Fi.
        // If we may not close it, adb itself may. The connection ends with that, which is fine.
        if (!closeDoor()) runCatching { adb.run(port, "settings put global $DOOR 0") }
        return if (result.exitCode == 0) State.Done else State.Failed(Why.REFUSED)
    }

    private fun closeDoor(): Boolean = runCatching {
        Settings.Global.putInt(context.contentResolver, DOOR, 0)
        openedByUs = false
    }.isSuccess

    private companion object {
        const val DOOR = "adb_wifi_enabled"
        const val ASK_MS = 40_000L
        const val PAIRING_MS = 15_000L
        const val CONNECT_MS = 25_000L
    }
}
