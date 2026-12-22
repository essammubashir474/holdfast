"""End-to-end check of the guard on an emulator (debug build).

    python scripts/test_guard.py [apk]

Uses Google's own preinstalled apps as guinea pigs. Takes about a minute.
"""
import sys
import time

from rig import PKG, Report, adb, adj, end, hook, pid, sh, state, wait_for

# (package, what it stands for)
PIGS = ["com.google.android.apps.messaging", "com.google.android.calendar", "com.google.android.youtube"]


def main():
    r = Report()
    if len(sys.argv) > 1:
        out = adb("install", "-r", sys.argv[1], timeout=180)
        r.check("install", "Success" in out, out.strip()[-80:])
        sh(f"am start -W -n {PKG}/.ui.MainActivity")
        time.sleep(1)

    adb("push", "app/src/main/assets/setup.sh", "/data/local/tmp/hf_setup.sh")
    out = sh("sh /data/local/tmp/hf_setup.sh")
    r.check("setup script", "Done." in out, out.replace("\n", "; ")[-300:])

    sh("input keyevent HOME")
    for p in PIGS:
        hook("keep", key=p, grip=0)
    time.sleep(6)
    s = state()
    r.check("guard can look, pin and watch", s["look"] == s["pin"] == s["watch"] == "true", s["raw"][:140])
    r.check("notification access connected", s["listening"] == "true")
    for p in PIGS:
        a = s["apps"].get(p, {})
        r.check(f"{p}: up and held", a.get("alive") == "true" and a.get("held") == "true",
                f"adj={adj(p)} {a}")

    # A plain kill, the way a cleaner does it.
    for p in PIGS:
        old = pid(p)
        sh(f"am force-stop {p}")
        new, took = wait_for(lambda: (lambda n: n if n and n != old else None)(pid(p)), 12)
        r.check(f"{p}: back after a force-stop from outside", bool(new), f"{took:.1f} s")
        stopped = "stopped=true" in sh(f"dumpsys package {p} | grep -m1 stopped=")
        r.check(f"{p}: may receive messages again", not stopped)

    time.sleep(5)
    for p in PIGS:
        value = adj(p)
        r.check(f"{p}: held again", value is not None and value <= 250, f"adj={value}")

    # Dropped apps are none of our business any more.
    hook("drop", key=PIGS[2])
    time.sleep(1)
    sh(f"am force-stop {PIGS[2]}")
    time.sleep(5)
    r.check("a dropped app stays stopped", not pid(PIGS[2]))

    # The guard itself.
    old = pid(PKG + ":guard")
    end(PKG + ":guard")
    new, took = wait_for(lambda: (lambda n: n if n and n != old else None)(pid(PKG + ":guard")), 20)
    r.check("the guard comes back after being killed", bool(new), f"{took:.1f} s")
    held, took = wait_for(lambda: (adj(PIGS[0]) or 999) <= 250, 20, step=0.5)
    r.check("and holds the apps again", bool(held), f"after {took:.1f} s more")

    print("\njournal:", hook("journal", limit=12).replace(" | ", "\n         "))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
