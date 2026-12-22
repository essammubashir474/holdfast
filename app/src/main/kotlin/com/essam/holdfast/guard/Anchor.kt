package com.essam.holdfast.guard

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * An optional, firmer footing for the guard, and with it for every app it is connected to.
 *
 * Android ranks a process higher while the system itself is connected to an accessibility service
 * in it, and phones that end apps by rank stop short of that one. That is all this service is
 * for: it asks for no events, may not read the screen, and does nothing.
 */
class Anchor : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit
    override fun onInterrupt() = Unit

    companion object {
        /** Adds this service to the ones that are switched on, or takes it out. The others stay as they are. */
        fun set(context: Context, on: Boolean) {
            val me = ComponentName(context, Anchor::class.java)
            val resolver = context.contentResolver
            val before = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').filter { it.isNotEmpty() }
            val others = before.filter { ComponentName.unflattenFromString(it) != me }
            val now = if (on) others + me.flattenToString() else others
            if (now == before) return
            Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, now.joinToString(":"))
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, if (now.isEmpty()) 0 else 1)
        }
    }
}
