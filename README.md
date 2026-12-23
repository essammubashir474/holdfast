# Holdfast

Keeps the apps you choose running on phones that close everything, and keeps their messages coming.

Some phones, Honor's above all, end background apps whenever they like, force-stop them when you
press "close all", and cut Google's message line while the screen is off. Notifications then arrive
late or not at all. Holdfast works against that **without root, without Shizuku, and without a
helper process that has to be started again after every restart**. You allow it once, on the phone
itself or from a computer.

<p>
  <img src="docs/home.png" width="24%" alt="Home screen: all apps are running, with a time line of the last 24 hours">
  <img src="docs/app.png" width="24%" alt="One app: how often it was closed, how fast it was back, and why">
  <img src="docs/others.png" width="24%" alt="Every other app: silenced apps are woken">
  <img src="docs/home-dark.png" width="24%" alt="Home screen in the dark, in Arabic">
</p>

## What it does

* **Holds apps.** The processes of the apps you choose are marked as important, so Android neither
  freezes them nor drops them to free memory. Where an app offers an account service, Holdfast stays
  connected to it as well, which gives a second, independent grip.
* **Brings them back.** When something ends one of them anyway, it is started again out of sight,
  usually within a second. It also comes back after "close all". The app's own screen never pops up.
* **Leaves you in charge.** An app that *you* force-stop in the settings stays stopped until you
  open it. An app that keeps crashing, or never lasts, is retried more and more slowly.
* **Looks after Google's message line.** Nearly all notifications arrive over one connection. Holdfast
  has it checked when the screen comes on, when the network changes, and regularly in between.
* **Wakes silenced apps.** A force-stopped app gets no messages at all until it is opened by hand.
  Holdfast lifts that state for every app you used in the last 30 days, without keeping them running.
* **Tells you what happened.** Every closing, its reason in the system's own words, and how long
  the app was gone. It also measures how late notifications arrive.

The work profile is covered too. English and Arabic.

## Honest limits

* **Not yet measured on a real Honor phone.** Holdfast passes its tests on emulators with Android 14,
  15, 16 and 17. What MagicOS does on top is known from its framework files, from logs, and from other
  people's reports. One good sign: in half an hour of one MagicOS 11 phone's log, all 117 processes
  its memory manager ended had a rank of 500 or worse. Holdfast holds apps at 200. Measurements on
  such a phone come next, and until then this is a pre-release.
* **No app can overrule everything.** In a real memory emergency the phone may end anything. Holdfast
  brings the app back, it cannot prevent that.
* When an app is force-stopped, Android also removes the notifications it was showing. Those do not
  come back with the app.
* On Honor phones, two settings are out of any app's reach: *App launch* and *Stay connected while
  asleep*. Holdfast shows you where they are. They matter a lot.
* Some phones may refuse every quiet way of starting an app. Holdfast then tells you, and one tap
  opens it.
* Google removes the call behind the first grip in later builds of Android 17 (17.0 still has it).
  Holdfast notices, says so, and goes on with the rest.
* *Mail at once, too* needs Android 11, or 14 with its second update, or newer. The versions between
  do not read the setting behind it, and Holdfast says so.

## Install

From a computer, with USB debugging switched on:

```
adb install Holdfast-0.9.2.apk
```

Installing the file directly on the phone works too. Your phone may warn about apps from outside
the store.

Then open Holdfast, choose your apps, and do the one-time setup:

* **On the phone:** needs Wi-Fi. Holdfast walks you through *Wireless debugging* and asks for the
  six-digit code in a notification. It talks to this phone only, and switches wireless debugging off
  again afterwards.
* **With a computer:**

  ```
  adb shell sh /sdcard/Android/data/com.essam.holdfast/files/setup.sh
  ```

The rights stay after a restart. After adding more apps, run the setup once more so that they are
exempt from battery saving as well.

## What the setup changes, and how to take it back

It gives Holdfast these permissions, which Android reserves for the owner of the phone:

| Permission | For |
|---|---|
| `SET_PROCESS_LIMIT` | holding a process |
| `DUMP`, `PACKAGE_USAGE_STATS` | seeing which apps run and why they ended |
| `INTERACT_ACROSS_USERS` | the same for the work profile |
| `WRITE_SECURE_SETTINGS` | running the setup again without a code, and the two optional switches |
| notification access | measuring delays, and coming back after being closed |

It also exempts Holdfast, the apps you chose, and Google's message service from battery saving and
data saver. Every change to another app is written down on the phone. This returns all of it to what
it was:

```
adb shell sh /sdcard/Android/data/com.essam.holdfast/files/setup.sh undo
```

Run it *before* you uninstall Holdfast, and restart the phone once afterwards.

## Privacy

Holdfast has no server, no analytics and no ads. The internet permission is used for one thing only:
talking to this phone's own debugging service at `127.0.0.1` during the setup. Of your notifications
it looks at the time, never at the text.

*Settings > Share a report* writes a text file about what your phone did to the apps you hold: when
they ended, why, and at which rank. It names those apps, counts all others without names, and goes
only where you send it. Such a report from a phone that closes a lot is the best help there is.

## How it works

One small process watches, holds and wakes. It uses Android's own events instead of polling, so it
costs next to nothing while nothing happens (0.07 % of one processor core and 13 MB in a test with
five apps).

* `core/` is plain Kotlin without Android: reading the process list and exit reasons, deciding when
  to bring an app back, and a complete small adb client (pairing with SPAKE2, TLS, shell).
* `app/…/guard/` is the guard itself. `Guard.kt` is a good place to start reading.
* `app/…/setup/` is the setup on the phone, `app/src/main/assets/setup.sh` the script behind both ways.
* `app/…/ui/` are the screens.

An app is woken by asking the system for the data type of one of its content providers. Any app may
ask that. To find the answer, the system starts the other app itself.

## Build and test

```
./gradlew :core:test :app:assembleDebug
```

Without `signing/signing.properties` (storeFile, storePassword, keyAlias, keyPassword) the debug
build uses the usual debug key, and the release build comes out unsigned.

The scripts in `scripts/` drive the app on emulators. They end apps in every way they can think of,
press "Clear all", put the phone into deep sleep, restart it, do the whole setup through the phone's
own settings, and check that everything is back. All of them, on two emulators side by side:

```
python scripts/run_all.py app/build/outputs/apk/debug/app-debug.apk emulator-5554 emulator-5556
```

An emulator needs a Wi-Fi for the setup part: start it with `-feature -WiFiPacketStream`. On a slow or
busy computer, set `SLOW=3` to stretch every waiting time, and run one emulator at a time.

## Support

Holdfast is free. If it helps you: [Ko-fi](https://ko-fi.com/essam474) ·
[Liberapay](https://liberapay.com/essam474)

## Licence

[GPL-3.0](LICENSE). Not affiliated with Honor or Google.
