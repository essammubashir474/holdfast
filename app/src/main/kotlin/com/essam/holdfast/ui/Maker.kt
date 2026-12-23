package com.essam.holdfast.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.sys.Phone

/**
 * Phones whose maker decides on its own which apps may run. No permission reaches that switch, so
 * the owner has to be shown to it.
 */
class Maker(private val context: Context) {
    private val prefs = context.getSharedPreferences("maker", Context.MODE_PRIVATE)

    val isStrict: Boolean = Phone.isStrict || pretend

    /** Apps the owner says are taken out of the automatic management. */
    fun settled(): Set<String> = prefs.getStringSet("settled", null).orEmpty()

    fun settle(apps: Collection<String>) = prefs.edit().putStringSet("settled", settled() + apps).apply()

    /**
     * The action made for this, HSM_STARTUPAPP_MANAGER, belongs to two pages on MagicOS 11, and
     * Android would ask which one to open. So the page itself comes first, by its own link.
     */
    fun openAppLaunch() = open(
        link("appcontrol"),
        page("$HONOR.appcontrol.activity.StartupAppControlActivity"),
        page("$HONOR.startupmgr.ui.StartupNormalAppListActivity"),
        Intent("hihonor.intent.action.HSM_STARTUPAPP_MANAGER"),
        page("$HUAWEI.appcontrol.activity.StartupAppControlActivity", HUAWEI),
        page("$HUAWEI.startupmgr.ui.StartupNormalAppListActivity", HUAWEI),
        Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )

    /** "More battery settings", or at least the page it is on. Android's own battery page is another one. */
    fun openBattery() = open(
        page("$HONOR.power.ui.PowerSettingActivity"),
        link("power.ui.HwPowerManagerActivity"),
        Intent("hihonor.intent.action.POWER_MANAGER"),
        page("$HUAWEI.power.ui.PowerSettingActivity", HUAWEI),
        page("$HUAWEI.power.ui.HwPowerManagerActivity", HUAWEI),
        Intent(Intent.ACTION_POWER_USAGE_SUMMARY),
        Intent(Settings.ACTION_SETTINGS),
    )

    private fun page(activity: String, pkg: String = HONOR) = Intent().setComponent(ComponentName(pkg, activity))

    /** Honor's system manager offers its pages under addresses of their own. */
    private fun link(path: String) = Intent(Intent.ACTION_VIEW, Uri.parse("systemmanager://$HONOR/$path")).setPackage(HONOR)

    /** Opens the first page that exists on this phone. */
    private fun open(vararg pages: Intent) {
        pages.firstOrNull { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    companion object {
        private const val HONOR = "com.hihonor.systemmanager"
        private const val HUAWEI = "com.huawei.systemmanager"

        /** Lets a test build show these pages on any phone. */
        var pretend = false
            set(on) {
                field = on && BuildConfig.BUILD_TYPE != "release"
            }
    }
}
