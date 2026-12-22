package com.essam.holdfast

import android.app.Application
import com.essam.holdfast.sys.Sys

class HoldfastApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // The guard process uses system calls; the screen process does not need this.
        if (getProcessName().endsWith(":guard")) Sys.unlock()
    }
}
