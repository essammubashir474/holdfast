package com.essam.holdfast.ui

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.essam.holdfast.guard.AppKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Collator
import java.util.concurrent.ConcurrentHashMap

class Listed(val key: AppKey, val name: String, val isMessenger: Boolean)

/** Names and icons of installed apps, for both the personal side and the work profile. */
class Catalog(private val context: Context) {
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val users = context.getSystemService(UserManager::class.java)
    private val names = ConcurrentHashMap<String, String>()
    private val icons = ConcurrentHashMap<String, ImageBitmap>()

    /** Every app with an icon in the launcher, sorted the way the user's language sorts. */
    fun all(): List<Listed> {
        val sorter = Collator.getInstance(context.resources.configuration.locales[0])
        return users.userProfiles.flatMap { user ->
            val userId = user.hashCode()
            runCatching { launcherApps.getActivityList(null, user) }.getOrDefault(emptyList())
                .filter { it.applicationInfo.packageName != context.packageName }
                // Only its icon is left of an archived app. There is nothing that could run.
                .filter { Build.VERSION.SDK_INT < 35 || !(it.activityInfo.isArchived || it.applicationInfo.isArchived) }
                .distinctBy { it.applicationInfo.packageName }
                .map {
                    val info = it.applicationInfo
                    val key = AppKey(info.packageName, userId)
                    val name = badged(info.loadLabel(context.packageManager).toString(), user)
                    names[key.toString()] = name
                    Listed(key, name, info.packageName in MESSENGERS || info.category == ApplicationInfo.CATEGORY_SOCIAL)
                }
        }.sortedWith { a, b -> sorter.compare(a.name, b.name) }
    }

    fun name(key: String): String = names[key] ?: run {
        val app = AppKey.parse(key)
        val user = users.userProfiles.firstOrNull { it.hashCode() == app.userId }
        val label = info(app)?.loadLabel(context.packageManager)?.toString()
        if (label == null || user == null) app.pkg else badged(label, user).also { names[key] = it }
    }

    fun cachedName(key: String): String = names[key].orEmpty()

    /** The phone's own way to tell the copy in the work profile, or a twin app, from the first one. */
    private fun badged(label: String, user: UserHandle): String =
        if (user == Process.myUserHandle()) label else context.packageManager.getUserBadgedLabel(label, user).toString()

    fun cachedIcon(key: String): ImageBitmap? = icons[key]

    fun icon(key: String): ImageBitmap? = icons[key] ?: runCatching {
        val app = AppKey.parse(key)
        val pm = context.packageManager
        val plain = info(app)!!.loadUnbadgedIcon(pm)
        val user = users.userProfiles.firstOrNull { it.hashCode() == app.userId }
        val shown = if (user != null) pm.getUserBadgedIcon(plain, user) else plain
        shown.toBitmap(ICON_PX, ICON_PX).asImageBitmap()
    }.getOrNull()?.also { icons[key] = it }

    private fun info(app: AppKey): ApplicationInfo? = runCatching {
        val user = users.userProfiles.first { it.hashCode() == app.userId }
        launcherApps.getApplicationInfo(app.pkg, 0, user)
    }.getOrNull()

    private companion object {
        const val ICON_PX = 144

        /** Apps people wait for messages from, which do not all call themselves "social". */
        val MESSENGERS = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web",
            "org.thunderdog.challegram", "org.thoughtcrime.securesms", "com.facebook.orca", "com.facebook.mlite",
            "com.instagram.android", "com.snapchat.android", "com.discord", "com.viber.voip", "com.imo.android.imoim",
            "com.skype.raider", "com.microsoft.teams", "com.Slack", "us.zoom.videomeetings", "com.tencent.mm",
            "com.tencent.mobileqq", "jp.naver.line.android", "com.kakao.talk", "com.google.android.gm",
            "com.google.android.apps.messaging", "com.google.android.apps.dynamite", "com.google.android.apps.tachyon",
            "com.microsoft.office.outlook", "com.yahoo.mobile.client.android.mail", "com.truecaller", "com.twitter.android",
            "com.linkedin.android", "im.thebot.messenger", "com.botim.app", "com.wire", "ch.threema.app", "im.vector.app",
            "com.tinder", "com.bumble.app", "com.hihonor.mms", "com.samsung.android.messaging", "com.zhiliaoapp.musically",
        )
    }
}

/** Loads an app's icon off the main thread. */
@Composable
fun rememberIcon(catalog: Catalog, key: String): ImageBitmap? {
    val icon by produceState(catalog.cachedIcon(key), key) {
        if (value == null) value = withContext(Dispatchers.IO) { catalog.icon(key) }
    }
    return icon
}

/** Loads an app's name off the main thread; empty for that instant, the first time. */
@Composable
fun rememberName(catalog: Catalog, key: String): String {
    val name by produceState(catalog.cachedName(key), key) { value = withContext(Dispatchers.IO) { catalog.name(key) } }
    return name
}
