"""A small app for the tests, built on the spot. It does on demand what other apps do now and then:

    tell("hold")                       keeps the processor awake with a wake lock
    tell("letgo")                      gives it back
    tell("say", id=1, age=600, text="Hello")   shows a chat message that was sent ten minutes ago
    tell("rest", user=10, on=1)        gives the work profile a break, as its switch does

It counts as a store too, one that can bring back archived apps. build_hollow() makes an app without
any way in.
"""
import glob
import os
import subprocess
import tempfile
import zipfile

from rig import adb, sh

HELPER = "com.essam.holdfast.helper"
HOLLOW = "com.essam.holdfast.hollow"
SDK = os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk")
JAVA = os.environ.get("JAVA_HOME") or r"C:\Program Files\Android\Android Studio\jbr"

CODE = """
package com.essam.holdfast.helper;

import android.app.*;
import android.content.*;
import android.os.*;

public class Act extends BroadcastReceiver {
    static PowerManager.WakeLock lock;

    @Override public void onReceive(Context c, Intent i) {
        switch (i.getAction()) {
            case "hold":
                lock = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "helper:busy");
                lock.acquire();
                break;
            case "letgo":
                if (lock != null && lock.isHeld()) lock.release();
                break;
            case "say":
                long at = System.currentTimeMillis() - i.getIntExtra("age", 0) * 1000L;
                NotificationManager out = c.getSystemService(NotificationManager.class);
                out.createNotificationChannel(new NotificationChannel("m", "Messages", NotificationManager.IMPORTANCE_DEFAULT));
                Notification.MessagingStyle chat = new Notification.MessagingStyle(new Person.Builder().setName("Me").build());
                chat.addMessage(i.getStringExtra("text"), at, new Person.Builder().setName("Somebody").build());
                out.notify(i.getIntExtra("id", 1), new Notification.Builder(c, "m")
                    .setSmallIcon(android.R.drawable.ic_dialog_email).setWhen(at).setShowWhen(true).setStyle(chat).build());
                break;
            case "rest":
                UserHandle user = UserHandle.getUserHandleForUid(i.getIntExtra("user", 0) * 100000);
                setResultData("" + c.getSystemService(UserManager.class).requestQuietModeEnabled(i.getIntExtra("on", 1) == 1, user));
                return;
        }
        setResultData("ok");
    }
}
"""


def tool(name):
    return os.path.join(sorted(glob.glob(os.path.join(SDK, "build-tools", "*")))[-1], name)


def android_jar():
    return sorted(glob.glob(os.path.join(SDK, "platforms", "android-3*", "android.jar")))[-1]


def run(*words):
    done = subprocess.run(words, capture_output=True, text=True, env={**os.environ, "JAVA_HOME": JAVA})
    if done.returncode:
        raise RuntimeError(f"{os.path.basename(words[0])}: {done.stdout[-800:]}{done.stderr[-800:]}")


def pack(folder, manifest, dex=None):
    """An installable file from a manifest and, if there is any, code."""
    paths = {n: os.path.join(folder, n) for n in ("AndroidManifest.xml", "raw.apk", "app.apk")}
    with open(paths["AndroidManifest.xml"], "w", encoding="utf-8") as f:
        f.write(manifest)
    run(tool("aapt2.exe"), "link", "-o", paths["raw.apk"], "--manifest", paths["AndroidManifest.xml"], "-I", android_jar())
    if dex:
        with zipfile.ZipFile(paths["raw.apk"], "a") as z:
            z.write(dex, "classes.dex")
    run(tool("zipalign.exe"), "-f", "4", paths["raw.apk"], paths["app.apk"])
    key = os.path.join(os.path.expanduser("~"), ".android", "debug.keystore")
    run(tool("apksigner.bat"), "sign", "--ks", key, "--ks-pass", "pass:android", paths["app.apk"])
    return paths["app.apk"]


def build_hollow(folder):
    """An app that consists of one empty screen: no provider, no receiver, no service, no code."""
    return pack(folder, f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{HOLLOW}">
        <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="35"/>
        <application android:label="Hollow" android:hasCode="false">
          <activity android:name="android.app.Activity" android:exported="true"><intent-filter>
            <action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>
        </application></manifest>''')


def build_helper(folder):
    source = os.path.join(folder, "Act.java")
    with open(source, "w", encoding="utf-8") as f:
        f.write(CODE)
    classes = os.path.join(folder, "classes")
    run(os.path.join(JAVA, "bin", "javac.exe"), "-nowarn", "-source", "8", "-target", "8", "-cp", android_jar(), "-d", classes, source)
    run(tool("d8.bat"), "--lib", android_jar(), "--min-api", "30", "--output", folder,
        *glob.glob(os.path.join(classes, "**", "*.class"), recursive=True))
    # The empty screen makes it an app with an icon.
    return pack(folder, f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{HELPER}">
        <uses-sdk android:minSdkVersion="30" android:targetSdkVersion="35"/>
        <uses-permission android:name="android.permission.WAKE_LOCK"/>
        <uses-permission android:name="android.permission.POST_NOTIFICATIONS"/>
        <uses-permission android:name="android.permission.MODIFY_QUIET_MODE"/>
        <application android:label="Helper">
          <activity android:name="android.app.Activity" android:exported="true"><intent-filter>
            <action android:name="android.intent.action.MAIN"/>
            <category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity>
          <receiver android:name=".Act" android:exported="true"><intent-filter>
            <action android:name="android.intent.action.UNARCHIVE_PACKAGE"/></intent-filter></receiver>
        </application></manifest>''', dex=os.path.join(folder, "classes.dex"))


def install(build=build_helper, *words):
    with tempfile.TemporaryDirectory() as folder:
        out = adb("install", "-r", *words, build(folder), timeout=120)
    if build is build_helper:
        for p in ("POST_NOTIFICATIONS", "MODIFY_QUIET_MODE"):
            sh(f"pm grant {HELPER} android.permission.{p}")
    return out


def tell(action, **extras):
    words = [f"am broadcast -n {HELPER}/.Act -a {action} --include-stopped-packages"]
    for k, v in extras.items():
        words.append(f"--ei {k} {v}" if isinstance(v, int) else f"--es {k} '{v}'")
    return sh(" ".join(words))
