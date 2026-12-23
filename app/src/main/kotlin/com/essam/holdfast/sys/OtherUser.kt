package com.essam.holdfast.sys

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.essam.holdfast.core.Uids

/**
 * Things Android lets an app do in the work profile next to its own user, given
 * INTERACT_ACROSS_USERS. The calls exist in every version, but not in the public API.
 */
object OtherUser {
    val MINE: Int = Process.myUid() / Uids.PER_USER

    fun handle(userId: Int): UserHandle = UserHandle.getUserHandleForUid(userId * Uids.PER_USER)

    /**
     * False while a work profile is switched off, or not yet unlocked after a restart. The first
     * release of Android 14 lets a profile go on running when it is switched off, so ask for both.
     */
    fun isUp(context: Context, userId: Int): Boolean = userId == MINE || runCatching {
        val users = context.getSystemService(UserManager::class.java)
        users.isUserUnlocked(handle(userId)) && !users.isQuietModeEnabled(handle(userId))
    }.getOrDefault(true)

    fun bindService(context: Context, intent: Intent, connection: ServiceConnection, flags: Int, userId: Int): Boolean =
        if (userId == MINE) {
            context.bindService(intent, connection, flags)
        } else {
            Context::class.java.getMethod(
                "bindServiceAsUser",
                Intent::class.java, ServiceConnection::class.java, Int::class.javaPrimitiveType, UserHandle::class.java,
            ).invoke(context, intent, connection, flags, handle(userId)) as Boolean
        }

    fun sendBroadcast(context: Context, intent: Intent, userId: Int) {
        if (userId == MINE) {
            context.sendBroadcast(intent)
        } else {
            Context::class.java.getMethod("sendBroadcastAsUser", Intent::class.java, UserHandle::class.java)
                .invoke(context, intent, handle(userId))
        }
    }
}
