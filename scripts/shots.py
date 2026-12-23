"""Screenshots of every screen, for looking at the design.

    python scripts/shots.py <folder> [light|dark] [locale]
    python scripts/shots.py <folder> light en-US <apk>        the first run, on a fresh installation
"""
import os
import re
import subprocess
import sys
import time

from rig import ADB, PKG, SERIAL, SLOW, sh


def shot(folder, name):
    png = subprocess.run([ADB, "-s", SERIAL, "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    path = os.path.join(folder, name + ".png")
    with open(path, "wb") as f:
        f.write(png)
    print(path, len(png))


def nodes():
    xml = sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml")
    out = []
    for m in re.finditer(r'<node [^>]*>', xml):
        n = m.group(0)
        a = dict(re.findall(r'([\w-]+)="([^"]*)"', n))
        b = list(map(int, re.findall(r"\d+", a.get("bounds", "[0,0][0,0]"))))
        out.append((a.get("text", ""), a.get("content-desc", ""), b))
    return out


def tap(*texts, wait=12):
    """Taps the first of these texts, waiting for it to appear."""
    end = time.monotonic() + wait * SLOW
    while True:
        for t, d, b in nodes():
            if t in texts or d in texts:
                sh(f"input tap {(b[0] + b[2]) // 2} {(b[1] + b[3]) // 2}")
                time.sleep(1.2)
                return True
        if time.monotonic() > end:
            print("not on screen:", texts)
            return False
        time.sleep(0.7)


def back():
    sh("input keyevent BACK")
    time.sleep(0.8)


def start(*extras):
    sh(f"am force-stop {PKG}; am start -W -n {PKG}/.ui.MainActivity {' '.join(extras)}")
    time.sleep(4)


def scroll():
    sh("input swipe 500 1800 500 700 250")
    time.sleep(1)


def first_run(folder, tag, apk):
    """What a new owner sees, up to the setup. Wipes Holdfast on this emulator."""
    subprocess.run([ADB, "-s", SERIAL, "uninstall", PKG], capture_output=True, timeout=60)
    subprocess.run([ADB, "-s", SERIAL, "install", apk], capture_output=True, timeout=180)
    if "ar" in tag:
        sh(f"cmd locale set-app-locales {PKG} --locales ar")
    sh("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse")
    start()
    shot(folder, f"{tag}-a-first")
    # Android's own question about notifications covers the page. Refused, as some will do.
    tap("Don’t allow", "Don't allow", "عدم السماح", wait=4)
    shot(folder, f"{tag}-b-first")
    tap("Choose apps", "اختر التطبيقات")
    time.sleep(1.5)
    tap("Messages", "Gmail", "الرسائل")
    tap("Done", "تم")
    shot(folder, f"{tag}-c-chosen")
    tap("Set it up", "ابدأ التجهيز")
    shot(folder, f"{tag}-d-setup")
    scroll()
    shot(folder, f"{tag}-e-setup-below")


def main():
    folder = sys.argv[1]
    mode = sys.argv[2] if len(sys.argv) > 2 else "light"
    locale = sys.argv[3] if len(sys.argv) > 3 else "en-US"
    os.makedirs(folder, exist_ok=True)
    tag = f"{mode}-{locale[:2]}"
    if len(sys.argv) > 4:
        return first_run(folder, tag, sys.argv[4])
    sh(f"cmd uimode night {'yes' if mode == 'dark' else 'no'}")
    sh(f"cmd locale set-app-locales {PKG} --locales {locale}")
    sh("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse")
    start()
    shot(folder, f"{tag}-1-home")
    tap("Settings", "الإعدادات")
    shot(folder, f"{tag}-2-settings")
    tap("Setup", "التجهيز")
    shot(folder, f"{tag}-3-setup")
    scroll()
    shot(folder, f"{tag}-3-setup-below")
    back()
    tap("Add apps", "إضافة تطبيقات")
    time.sleep(1.5)
    shot(folder, f"{tag}-4-choose")
    back()
    tap("Calendar", "التقويم")
    shot(folder, f"{tag}-5-app")
    scroll()
    shot(folder, f"{tag}-6-app-below")
    back()
    tap("Every other app", "بقية التطبيقات")
    shot(folder, f"{tag}-7-others")
    # As it looks on an Honor phone.
    start("--ez strict true")
    shot(folder, f"{tag}-8-home-honor")
    tap("Show me how", "أرني كيف")
    shot(folder, f"{tag}-9-honor")
    scroll()
    shot(folder, f"{tag}-9-honor-below")


if __name__ == "__main__":
    main()
