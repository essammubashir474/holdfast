package com.essam.holdfast.guard

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.essam.holdfast.sys.Sys

/** What the user has chosen besides the apps. Used only by the guard process. */
class Options(private val context: Context) {
    private val prefs = context.getSharedPreferences("options", Context.MODE_PRIVATE)

    /** Wake every app the phone silences, not only the kept ones. */
    var reach: Boolean
        get() = prefs.getBoolean("reach", true)
        set(on) = prefs.edit().putBoolean("reach", on).apply()

    /** See [Anchor]. */
    val anchor: Boolean get() = prefs.getBoolean("anchor", false)

    fun setAnchor(on: Boolean) {
        prefs.edit().putBoolean("anchor", on).apply()
        try {
            Anchor.set(context, on)
        } catch (e: Exception) {
            Log.w(Guard.TAG, "the anchor cannot be set: $e")
        }
    }

    /**
     * Kept apps their owner has force-stopped. They are left alone until somebody opens them, also
     * by the next guard and after the next restart of the phone.
     */
    fun isLeft(key: AppKey): Boolean = key.toString() in prefs.getStringSet("left", null).orEmpty()

    fun setLeft(key: AppKey, left: Boolean) {
        val before = prefs.getStringSet("left", null).orEmpty()
        val now = if (left) before + key.toString() else before - key.toString()
        if (now != before) prefs.edit().putStringSet("left", now).apply()
    }

    /** The same for the apps that are not kept: when their owner last stopped them by hand. */
    fun noteHandStop(pkg: String) = prefs.edit().putLong("stopped $pkg", System.currentTimeMillis()).apply()

    fun handStopOf(pkg: String): Long = prefs.getLong("stopped $pkg", 0)

    /**
     * Android holds back messages marked as less urgent (mail, mostly) for as long as the phone lies
     * still, for all apps alike. The only way to have them at once is to keep the phone out of
     * that state, through a setting made for tuning it.
     */
    val noDoze: Boolean get() = prefs.getBoolean("noDoze", false)

    /**
     * Android 12 to 14 do not look at that setting, until the second update of 14 brought it back.
     * What a maker has changed shows only once it was tried, see [dropNoDozeIfIgnored].
     */
    val canNoDoze: Boolean get() = DOZE_IS_READ && prefs.getString("dozeIgnored", null) != Build.FINGERPRINT

    fun setNoDoze(on: Boolean) {
        if (on == noDoze || (on && !canNoDoze)) return
        try {
            if (on) {
                // Without knowing what was there it could not be put back.
                val all = Sys.dump("settings") ?: return
                val before = valueIn(all, DOZE).takeUnless { it == NEVER_DOZE }
                Settings.Global.putString(context.contentResolver, DOZE, NEVER_DOZE)
                prefs.edit().putBoolean("noDoze", true).putString("dozeBefore", before).apply()
            } else {
                val before = prefs.getString("dozeBefore", null)
                if (before != null) {
                    Settings.Global.putString(context.contentResolver, DOZE, before)
                } else {
                    // Writing "nothing" would leave an empty entry behind.
                    context.contentResolver.delete(Settings.Global.getUriFor(DOZE), null, null)
                }
                prefs.edit().putBoolean("noDoze", false).remove("dozeBefore").apply()
            }
        } catch (e: Exception) {
            Log.w(Guard.TAG, "the sleep setting cannot be changed: $e")
        }
    }

    /** Takes the setting back if the phone does not follow it. Returns whether it had to. */
    fun dropNoDozeIfIgnored(): Boolean {
        val inForce = Sys.dump("deviceidle")?.lineSequence()?.firstOrNull { "light_after_inactive_to=" in it }
        // Thirty days, whichever way the phone writes that.
        if (!noDoze || inForce == null || "30d" in inForce || "2592000" in inForce) return false
        Log.w(Guard.TAG, "the phone ignores the sleep setting: ${inForce.trim()}")
        setNoDoze(false)
        prefs.edit().putString("dozeIgnored", Build.FINGERPRINT).apply()
        return true
    }

    /** Brings the switch and the phone's setting together again, if one of them was lost. */
    fun renew() {
        // A force-stop takes it out.
        if (anchor) runCatching { Anchor.set(context, true) }
        if (noDoze && !canNoDoze) {
            setNoDoze(false)
        } else if (noDoze) {
            // "undo" removes the setting, for example.
            runCatching { Settings.Global.putString(context.contentResolver, DOZE, NEVER_DOZE) }
        } else if (!prefs.contains("noDoze")) {
            // A fresh start, but the phone may still be set up by an earlier installation.
            val all = Sys.dump("settings") ?: return
            prefs.edit().putBoolean("noDoze", valueIn(all, DOZE) == NEVER_DOZE).apply()
        }
    }

    /** Apps may write such a setting, given the permission, but not read it. The readout tells. */
    private fun valueIn(settings: String, name: String): String? = settings
        .substringAfter("GLOBAL SETTINGS", "").substringBefore("SECURE SETTINGS")
        .lineSequence().firstOrNull { " name:$name " in it }
        ?.substringAfter(" value:", "")?.substringBefore(' ')
        ?.takeUnless { it.isEmpty() || it == "null" || it == "{null}" }

    companion object {
        private const val DOZE = "device_idle_constants"

        /** Where the system does not read it, its name is not in there either. */
        private val DOZE_IS_READ = runCatching {
            Sys.unlock()
            Settings.Global::class.java.getField("DEVICE_IDLE_CONSTANTS")
        }.isSuccess

        /** Thirty days without use before the phone may doze off: never. Also known to setup.sh. */
        private const val NEVER_DOZE =
            "light_after_inactive_to=2592000000,inactive_to=2592000000,quick_doze_delay_to=2592000000"
    }
}
