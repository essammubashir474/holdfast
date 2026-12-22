package com.essam.holdfast.sys

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import java.lang.reflect.Proxy

/**
 * Receives the system's per-app process events.
 *
 * The system interface gained methods over the years, so instead of compiling against one version
 * of it, this answers on the binder level and looks up the call numbers of the running Android.
 */
class UidEvents(private val onEvent: (uid: Int, what: What) -> Unit) {
    enum class What { GONE, ACTIVE, IDLE, CACHED, UNCACHED, STATE }

    private val binder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code == IBinder.INTERFACE_TRANSACTION) {
                reply?.writeString(DESCRIPTOR)
                return true
            }
            val what = codes[code] ?: return super.onTransact(code, data, reply, flags)
            data.enforceInterface(DESCRIPTOR)
            val uid = data.readInt()
            when (what) {
                What.CACHED -> onEvent(uid, if (data.readInt() != 0) What.CACHED else What.UNCACHED)
                else -> onEvent(uid, what)
            }
            return true
        }
    }

    private val face: Any by lazy {
        val type = Class.forName(DESCRIPTOR)
        Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
            when (method.name) {
                "asBinder" -> binder
                "toString" -> "Holdfast.UidEvents"
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.get(0)
                else -> null
            }
        }.also { binder.attachInterface(it as IInterface, DESCRIPTOR) }
    }

    fun asInterface(): Any = face

    companion object {
        private const val DESCRIPTOR = "android.app.IUidObserver"

        // ActivityManager.UID_OBSERVER_*
        private const val PROCSTATE = 1
        private const val GONE = 1 shl 1
        private const val IDLE = 1 shl 2
        private const val ACTIVE = 1 shl 3
        private const val CACHED = 1 shl 4
        const val WANTED = PROCSTATE or GONE or IDLE or ACTIVE or CACHED

        private val codes: Map<Int, What> by lazy {
            fun code(method: String, fallback: Int): Int = runCatching {
                Class.forName("$DESCRIPTOR\$Stub").getDeclaredField("TRANSACTION_$method")
                    .apply { isAccessible = true }.getInt(null)
            }.getOrDefault(fallback)
            mapOf(
                code("onUidGone", 1) to What.GONE,
                code("onUidActive", 2) to What.ACTIVE,
                code("onUidIdle", 3) to What.IDLE,
                code("onUidStateChanged", 4) to What.STATE,
                code("onUidCachedChanged", 6) to What.CACHED,
            )
        }
    }
}
