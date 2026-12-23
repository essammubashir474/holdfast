"""The whole setup without a computer, the way its owner does it: through the phone's own settings.

    ANDROID_SERIAL=emulator-5596 python scripts/test_wireless.py <apk>

Needs an emulator with a working Wi-Fi (start it with "-feature -WiFiPacketStream").
Unlike test_pairing.py nothing is opened by hand here, so this also covers the network's service
directory, in which the phone announces its debugging ports.
"""
import re
import sys
import time

from rig import PKG, SHOTS, Report, adb, sh, wait_for
from shots import nodes, shot, tap
from test_busy import swipe_away
from test_pairing import FIRST, SECOND, answer, granted, on_screen, user_list


def find(pattern):
    """First text on the screen that matches, with its place."""
    for t, d, b in nodes():
        m = re.search(pattern, t) or re.search(pattern, d)
        if m:
            return m.group(0), b
    return None, None


def scroll_to(*texts, tries=14):
    for _ in range(tries):
        if on_screen(*texts):
            return True
        sh("input swipe 500 1700 500 900 300")
        time.sleep(0.8)
    return False


def in_settings(page=""):
    top = sh("dumpsys activity activities | grep -E 'topResumedActivity|mResumedActivity'")
    return "com.android.settings/" in top and page in top


def asks_for_code():
    return "Type the six digits here" in sh(f"dumpsys notification --noredact | grep -A60 'pkg={PKG}' | grep android.title")


def bring_out_developer_options():
    """Taps the build number seven times. It is the last line of its page, and it has to be found
    blindly: the uptime ticks there, so the page never holds still long enough to be read."""
    wide, high = map(int, re.search(r"(\d+)x(\d+)", sh("wm size")).groups())
    x, y = wide * 2 // 5, high * 91 // 100
    for _ in range(3):
        sh("for i in 1 2 3 4; do input swipe 500 1900 500 400 120; sleep 0.4; done; sleep 2")
        shot(SHOTS, "w0-build-number")
        sh(f"for i in 1 2 3 4 5 6 7; do input tap {x} {y}; done")
        if wait_for(lambda: sh("settings get global development_settings_enabled") == "1", 5, step=0.5)[0]:
            return True
        # Too early, while the page was still rolling: whatever that opened goes away again.
        sh("am start -W -a android.settings.DEVICE_INFO_SETTINGS -f 0x10008000")
    return False


def main():
    r = Report()
    r.check("the phone is on a Wi-Fi", "is connected to" in sh("cmd wifi status"))
    # Hidden again, as on a new phone.
    sh("settings put global adb_wifi_enabled 0; settings put global development_settings_enabled 0")
    adb("uninstall", PKG)
    for p in user_list():
        sh(f"cmd deviceidle whitelist -{p}")
    sh("rm -f /data/local/tmp/holdfast.changes")
    out = adb("install", sys.argv[1], timeout=180)
    r.check("install", "Success" in out, out.strip()[-40:])
    # An unread message, as on any phone. Chats come first on the shade.
    adb("emu", "sms", "send", "5551234", "Are you coming?")
    sh("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse; am force-stop com.android.settings")
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(3)
    tap("Choose apps")
    time.sleep(1.5)
    tap(FIRST)
    tap("Done")
    tap("Set it up")
    tap("Start")
    r.check("Holdfast asks for notifications only now", on_screen("Allow"))
    tap("Allow")
    time.sleep(3)
    shot(SHOTS, "w0-about")
    r.check("with the developer options hidden, it opens the page with the build number", in_settings("MyDeviceInfo"))
    r.check("tapped seven times, they come out", bring_out_developer_options())
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(2)
    tap("Start")
    time.sleep(3)
    shot(SHOTS, "w1-developer")
    r.check("then the developer options open", in_settings() and bool(find(r"(?i)developer options|wireless debugging|usb debugging")[0]))
    r.check("at the right place", scroll_to("Wireless debugging"))
    tap("Wireless debugging")
    time.sleep(1.5)
    shot(SHOTS, "w2-wireless")
    if not on_screen("Use wireless debugging"):
        # The row itself opens the page only on some versions; the switch beside it asks first.
        tap("Wireless debugging")
    tap("Use wireless debugging", wait=4)
    time.sleep(1.5)
    shot(SHOTS, "w3-allow")
    tap("Allow", wait=6)
    ok, took = wait_for(lambda: sh("settings get global adb_wifi_enabled") == "1", 15, step=1)
    r.check("wireless debugging is on", bool(ok))
    r.check("the page offers a pairing code", scroll_to("Pair device with pairing code", tries=3))
    tap("Pair device with pairing code")
    code, _ = wait_for(lambda: find(r"^\d{6}$")[0], 15, step=0.7)
    shot(SHOTS, "w4-code")
    if not r.check("the phone shows six digits", bool(code)):
        return r.finish()
    started = time.monotonic()
    asked, took = wait_for(asks_for_code, 30, step=1)
    r.check("Holdfast noticed it", bool(asked), f"after {took:.0f} s")
    swiped = swipe_away("Type the six digits here")
    asked, took = wait_for(asks_for_code, 5, step=0.5)
    r.check("swiped away by accident, the place for the code comes back", swiped and bool(asked), f"found on the shade: {swiped}")
    r.check("the code goes into the notification", answer(code), code)
    done, _ = wait_for(lambda: granted("SET_PROCESS_LIMIT") and granted("DUMP"), 40, step=1)
    r.check("everything is set up", bool(done), f"{time.monotonic() - started:.0f} s after the digits appeared")
    time.sleep(3)
    r.check("wireless debugging is switched off again", sh("settings get global adb_wifi_enabled") == "0")
    log = sh("logcat -d -s Holdfast:*")
    told = [l.split("Holdfast: ")[1] for l in log.splitlines() if "announces _adb-tls-pairing" in l]
    r.check("the phone itself announced where to pair", bool(told), told[0] if told else "found by trying ports")

    # One more app, a week or a minute later: one tap.
    first = user_list()
    sh(f"cmd statusbar collapse; am force-stop com.android.settings; am force-stop {PKG}; am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(3)
    tap("Add apps")
    time.sleep(1.5)
    tap(SECOND)
    tap("Done")
    tap("Finish")
    time.sleep(1)
    tap("Finish")
    # The phone asks once more, unless "Always allow on this network" was ticked.
    tap("Allow", wait=8)
    more, took = wait_for(lambda: len(user_list()) > len(first), 60, step=1)
    r.check("adding an app takes one tap, no code", bool(more), f"{took:.0f} s")
    time.sleep(3)
    r.check("and the door is closed again", sh("settings get global adb_wifi_enabled") == "0")
    print(sh("logcat -d -s Holdfast:* | grep -vE 'nudged|is back' | tail -30"))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
