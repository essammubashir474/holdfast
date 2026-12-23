"""The setup without a computer, against Android's real debugging service.

    ANDROID_SERIAL=emulator-5592 python scripts/test_pairing.py app/build/outputs/apk/debug/app-debug.apk

Needs an emulator image that allows `adb root`: emulators have no Wi-Fi that wireless debugging
would accept, so the script switches the service on by hand. Everything after that is the real
thing: the phone's own pairing server, the code, the encrypted connection, the setup script.
"""
import sys
import time

from rig import PKG, SHOTS, Report, adb, sh, wait_for
from shots import nodes, shot, tap

FIRST, SECOND = "Messages", "Calendar"


def on_screen(*texts):
    return any(t in texts or d in texts for t, d, _ in nodes())


def open_pairing(code):
    """Opens the phone's pairing server.

    enablePairingByQrCode instead of enablePairingByPairingCode: the same server and the same
    conversation, but the code is ours to choose, so the test knows it.
    """
    sh("service call adb 11")
    time.sleep(1)
    sh(f"service call adb 9 s16 holdfast-test-{code} s16 {code}")


def answer(code):
    """Types into the notification, as a person would."""
    sh("cmd statusbar expand-notifications")
    time.sleep(1.5)
    shot(SHOTS, "shade")
    if not tap("Enter code"):
        return False
    time.sleep(1)
    sh(f"input text {code}")
    time.sleep(0.5)
    for t, d, b in nodes():
        if d in ("Send", "Enter code") or t == "Send":
            sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}")
            return True
    sh("input keyevent ENTER")
    return True


def user_list():
    return [l.split(",")[1] for l in sh("cmd deviceidle whitelist").splitlines() if l.startswith("user,")]


def granted(permission):
    return "granted=true" in sh(f"dumpsys package {PKG} | grep 'permission.{permission}: granted' | head -1")


def main():
    r = Report()
    adb("root")
    adb("wait-for-device")
    time.sleep(1)
    r.check("admin access", sh("id -u") == "0")
    adb("uninstall", PKG)
    # An earlier run may have left other apps exempt.
    for p in user_list():
        sh(f"cmd deviceidle whitelist -{p}")
    sh("rm -f /data/local/tmp/holdfast.changes")
    out = adb("install", sys.argv[1], timeout=180)
    r.check("install", "Success" in out, out.strip()[-60:])
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")

    sh("setprop persist.adb.tls_server.enable 1")
    port, _ = wait_for(lambda: sh("getprop service.adb.tls.port"), 10, step=0.5)
    r.check("the debugging service listens for encrypted connections", bool(port), f"port {port}")

    # An earlier run may have left the shade open, and it would be read instead of the app.
    sh("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse")
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(2)
    r.check("no special rights yet", not granted("SET_PROCESS_LIMIT") and not granted("DUMP"))
    # The apps come first, so that one setup covers them.
    tap("Choose apps")
    time.sleep(1.5)
    r.check("an app can be chosen", tap(FIRST))
    tap("Done")
    r.check("then Holdfast asks for the setup", on_screen("One step to go"))
    tap("Set it up")
    tap("Start")
    time.sleep(2)

    open_pairing("482915")
    sh("cmd statusbar expand-notifications")
    asked, took = wait_for(lambda: on_screen("Type the six digits here"), 30, step=1)
    r.check("Holdfast noticed it and asks for the code", bool(asked), f"{took:.0f} s")
    sh("cmd statusbar collapse")

    answer("482916")
    said, _ = wait_for(lambda: on_screen("That did not work"), 15, step=1)
    r.check("a wrong code is refused, and said so", bool(said))
    r.check("and gives no rights", not granted("SET_PROCESS_LIMIT"))
    sh("cmd statusbar collapse")

    open_pairing("730164")
    # At once, as an impatient person would: the port is new and not yet known.
    answer("730164")
    done, took = wait_for(lambda: granted("SET_PROCESS_LIMIT") and granted("DUMP"), 30, step=1)
    r.check("the right code sets everything up", bool(done), f"{took:.0f} s")
    time.sleep(2)
    shot(SHOTS, "pairing-done")
    r.check("wireless debugging is switched off again", sh("settings get global adb_wifi_enabled") == "0")
    first = user_list()
    r.check("the chosen app is exempt from battery saving", len(first) >= 2, ", ".join(first))
    sh("cmd statusbar collapse")

    # One more app. The phone knows Holdfast by now: no code, no developer options.
    sh(f"am force-stop {PKG}; am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(3)
    tap("Add apps")
    time.sleep(1.5)
    tap(SECOND)
    tap("Done")
    r.check("Holdfast says that the new app is not fully set up", on_screen("One app is not fully set up"))
    tap("Finish")
    time.sleep(1)
    shot(SHOTS, "setup-again")
    tap("Finish")
    # Holdfast has just asked for wireless debugging. Without a Wi-Fi the emulator says no, so once
    # more by hand.
    time.sleep(2)
    sh("setprop persist.adb.tls_server.enable 0; sleep 1; setprop persist.adb.tls_server.enable 1")
    more, took = wait_for(lambda: len(user_list()) > len(first), 45, step=1)
    r.check("one tap finishes it, without a code", bool(more), f"{took:.0f} s, " + ", ".join(user_list()))
    if on_screen("Allow"):
        # An emulator that does have a Wi-Fi asks about it, on top of the page.
        tap("Allow")
    done, took = wait_for(lambda: on_screen("Everything is in place"), 15, step=1)
    r.check("and the page says so", bool(done))
    shot(SHOTS, "setup-again-done")
    print(sh("logcat -d -s Holdfast:* | tail -40"))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
