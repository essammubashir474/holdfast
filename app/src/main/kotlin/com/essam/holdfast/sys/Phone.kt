package com.essam.holdfast.sys

import android.os.Build

object Phone {
    /** Honor, and Huawei, whose system Honor's grew out of: they decide on their own which apps may run. */
    val isStrict: Boolean = Build.MANUFACTURER.uppercase() in setOf("HONOR", "HUAWEI")
}
