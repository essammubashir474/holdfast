package com.essam.holdfast.setup

import android.content.Context
import com.essam.holdfast.BuildConfig
import com.essam.holdfast.guard.AppKey
import java.io.File

/** The script that hands out the rights. The same file serves both ways of setting up. */
object SetupScript {
    private const val NAME = "setup.sh"
    private const val PATH = "/sdcard/Android/data/${BuildConfig.APPLICATION_ID}/files/$NAME"

    /** Run on the phone itself. */
    const val LOCAL_COMMAND = "sh $PATH"

    /** Run on a computer. */
    const val COMPUTER_COMMAND = "adb shell sh $PATH"
    const val UNDO_COMMAND = "adb shell sh $PATH undo"

    /** Puts the script where adb can read it. Done at every start, so it always fits this version. */
    fun write(context: Context) {
        runCatching {
            val text = context.assets.open(NAME).use { it.readBytes() }
            File(context.getExternalFilesDir(null), NAME).writeBytes(text)
        }
    }

    /** Which apps the script is to exempt from battery saving. */
    fun writeKept(context: Context, apps: List<AppKey>) {
        runCatching {
            File(context.getExternalFilesDir(null), "kept.txt")
                .writeText(apps.joinToString("") { "${it.pkg} ${it.userId}\n" })
        }
    }
}
