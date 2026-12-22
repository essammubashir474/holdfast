"""An app with several processes loses only its main one. Android announces that to nobody.

    ANDROID_SERIAL=emulator-5594 python scripts/test_sides.py <apk>

Needs an emulator image that allows `adb root`, to end a single process from outside.
"""
import sys
import time

from rig import PKG, Report, adb, hook, sh, state, wait_for


def processes(p):
    """{name: pid} of all processes of an app."""
    out = {}
    for line in sh("ps -A -o PID,NAME").splitlines():
        words = line.split()
        if len(words) == 2 and (words[1] == p or words[1].startswith(p + ":")):
            out[words[1]] = words[0]
    return out


def main():
    r = Report()
    adb("root")
    adb("wait-for-device")
    adb("uninstall", PKG)
    out = adb("install", "-r", sys.argv[1], timeout=180)
    r.check("install", "Success" in out, out.strip()[-40:])
    sh(f"input keyevent WAKEUP; wm dismiss-keyguard; am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(2)
    adb("push", "app/src/main/assets/setup.sh", "/data/local/tmp/hf_setup.sh")
    r.check("setup", "Done." in sh("sh /data/local/tmp/hf_setup.sh"))
    sh("input keyevent HOME")

    # Any app here that really runs several processes at once.
    names = [l.split(":")[1] for l in sh("cmd package list packages").splitlines() if l.startswith("package:")]
    found = None
    for p in ["com.android.chrome", "com.google.android.apps.messaging", "com.google.android.googlequicksearchbox"]:
        if p not in names:
            continue
        sh(f"monkey -p {p} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 5; input keyevent HOME")
        hook("keep", key=p, grip=0)
        time.sleep(4)
        now = {n: i for n, i in processes(p).items() if "sandboxed" not in n}
        print("     ", p, now)
        if p in now and len(now) > 1:
            found = p
            break
        hook("drop", key=p)
    if not r.check("an app with several processes", bool(found)):
        return r.finish()
    old = processes(found)
    sh(f"kill -9 {old[found]}")
    ok, took = wait_for(lambda: processes(found).get(found) not in (None, old[found]), 60, step=0.5)
    r.check("its main process comes back", bool(ok), f"after {took:.1f} s")
    time.sleep(3)
    s = state()["apps"].get(found, {})
    r.check("and is held", s.get("held") == "true", str(s))
    print("     ", hook("journal", limit=5))
    return r.finish()


if __name__ == "__main__":
    sys.exit(main())
