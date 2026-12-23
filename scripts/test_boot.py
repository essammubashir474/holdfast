"""After a restart of the phone or emulator: is everything back without anybody doing anything?

    python scripts/test_boot.py          the restart has just happened
    python scripts/test_boot.py reboot   restart it now
"""
import sys
import time

import fix_emulator17
from rig import PKG, Report, adb, hook, pid, sh, state, wait_for


def main():
    r = Report()
    if "reboot" in sys.argv[1:]:
        version = sh("getprop ro.build.version.release")
        adb("reboot")
        time.sleep(8)
        if version == "17":
            # These images need a repair after every restart.
            try:
                fix_emulator17.main()
            except SystemExit as nothing:
                print(nothing)
    ok, took = wait_for(lambda: sh("getprop sys.boot_completed") == "1", 200, step=2)
    r.check("started up", bool(ok), f"{took:.0f} s")
    sh("input keyevent WAKEUP; wm dismiss-keyguard")
    ok, took = wait_for(lambda: pid(PKG + ":guard"), 120, step=1)
    r.check("the guard started by itself", bool(ok), f"{took:.0f} s after start-up")
    time.sleep(3)

    def settled():
        s = state()
        return s if s["apps"] and all(a["alive"] == a["held"] == "true" for a in s["apps"].values()) else None

    s, took = wait_for(settled, 120, step=2)
    now = s or state()
    r.check("it kept its permissions", now["look"] == now["pin"] == now["watch"] == "true", now["raw"][:70])
    r.check("notification access is connected", now["listening"] == "true")
    r.check("every kept app runs and is held", bool(s), f"{len(now['apps'])} apps, after {took:.0f} s")
    if not s:
        print("   ", now["raw"].replace(" | ", "\n     "))
    print("journal:", hook("journal", limit=8).replace(" | ", "\n         "))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
