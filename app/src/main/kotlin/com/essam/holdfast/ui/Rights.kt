package com.essam.holdfast.ui

import android.Manifest
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.Process
import com.essam.holdfast.guard.NotificationWatch
import com.essam.holdfast.setup.PairingService

/** What the owner of the phone has allowed so far. */
data class Rights(
    /** Hold a process. */
    val pin: Boolean,
    /** See which processes run, and reach the maintenance receivers. */
    val look: Boolean,
    /** Be told at once when one ends. */
    val watch: Boolean,
    /** Notification access. */
    val listen: Boolean,
    /** Not put to sleep with the phone. */
    val battery: Boolean,
    /** Change a few of the phone's own settings. Useful, not needed. */
    val canWriteSettings: Boolean,
    /** Ask for the pairing code, which only a notification can do. */
    val canNotify: Boolean,
) {
    /** Enough to notice closings and undo them. The system shows its list only to those with both. */
    val canWork: Boolean get() = look && watch
    val complete: Boolean get() = pin && look && watch && listen && battery

    /** The setup has been run, with or without success. */
    val any: Boolean get() = pin || look || listen || battery

    companion object {
        fun read(context: Context): Rights {
            fun has(permission: String) =
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            return Rights(
                pin = has("android.permission.SET_PROCESS_LIMIT"),
                look = has(Manifest.permission.DUMP),
                watch = has(Manifest.permission.PACKAGE_USAGE_STATS) && usageAccess(context),
                listen = context.getSystemService(NotificationManager::class.java)
                    .isNotificationListenerAccessGranted(ComponentName(context, NotificationWatch::class.java)),
                battery = context.getSystemService(PowerManager::class.java)
                    .isIgnoringBatteryOptimizations(context.packageName),
                canWriteSettings = has(Manifest.permission.WRITE_SECURE_SETTINGS),
                canNotify = canNotify(context.getSystemService(NotificationManager::class.java)),
            )
        }

        /** The channel exists only after it was used for the first time. */
        private fun canNotify(manager: NotificationManager): Boolean = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(PairingService.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

        /** A switch in the phone's settings, on top of the permission. */
        private fun usageAccess(context: Context): Boolean {
            val mode = context.getSystemService(AppOpsManager::class.java)
                .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
            return mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
        }
    }
}
