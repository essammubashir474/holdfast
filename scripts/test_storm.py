"""Rough treatment for the guard: many kills, "Clear all", deep sleep, a restart of the phone.

    python scripts/test_storm.py [storm] [recents] [doze] [reboot]

Run test_guard.py first; it installs the app and does the setup.
"""
import random
import re
import sys
import time

from rig import PKG, Report, adb, adj, hook, pid, sh, state, wait_for

PIGS = [
    "com.google.android.apps.messaging", "com.google.android.calendar", "com.google.android.youtube",
    "com.google.android.gm", "com.google.android.apps.photos",
]


def keep_all():
    for p in PIGS:
        hook("keep", key=p, grip=0)
    wait_for(lambda: all((adj(p) or 999) <= 250 for p in PIGS), 25, step=1)


def newest():
    """Number of the latest entry in the guard's journal."""
    m = re.search(r"#(\d+)", hook("journal", limit=1))
    return int(m.group(1)) if m else 0


def woken(since):
    """Times until return, from the guard's own journal, written after entry number [since]."""
    entries = re.findall(r"WOKEN \S+ (\d+)[^|]*#(\d+)", hook("journal", limit=1000))
    return [int(v) for v, n in entries if int(n) > since]


def all_back(r, name, seconds=25, since=None):
    """since: the latest entry in the journal before the kills, to print how long each took.

    The guard's own times are the honest ones: asking over adb takes seconds on a busy computer.
    """
    pids = " ".join(f"$(pidof {p})" for p in PIGS)
    ranks = f'for p in {pids}; do cat /proc/$p/oom_score_adj; done'

    def held():
        values = [int(v) for v in sh(ranks).split() if v.lstrip("-").isdigit()]
        return len(values) >= len(PIGS) and max(values) <= 250

    ok, took = wait_for(held, seconds, step=0.5)
    note = f"seen after {took:.1f} s"
    if since is not None:
        new = woken(since)
        note = "away for " + ", ".join(f"{t} ms" for t in new) if new else "never went away"
    if not ok:
        note += "; " + ", ".join(f"{p.split('.')[-1]}={adj(p)}" for p in PIGS)
    r.check(name, bool(ok), note)


def storm(r, kills=30):
    random.seed(7)
    before = newest()
    for i in range(kills):
        sh(f"am force-stop {random.choice(PIGS)}")
        time.sleep(random.uniform(0.2, 1.2))
    all_back(r, f"all apps back and held after {kills} kills", 60)
    new = sorted(woken(before))
    if r.check("the journal saw the returns", len(new) >= 5, f"{len(new)} returns"):
        print(f"      back after: median {new[len(new) // 2]} ms, slowest {new[-1]} ms")


def tap(text):
    xml = sh("uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml")
    m = re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(text), xml, re.I)
    if not m:
        return False
    x1, y1, x2, y2 = map(int, m.groups())
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    return True


def recents(r):
    for p in PIGS:
        sh(f"monkey -p {p} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
        time.sleep(1.5)
    sh("input keyevent HOME")
    time.sleep(1)
    before = newest()
    tasks = len(re.findall(r"\* Recent #", sh("dumpsys activity recents | grep '* Recent #'")))
    sh("input keyevent APP_SWITCH")
    time.sleep(2)
    done = False
    for _ in range(12):
        if tap("Clear all"):
            done = True
            break
        sh("input swipe 200 1200 1000 1200 120")
        time.sleep(0.8)
    left = len(re.findall(r"\* Recent #", sh("sleep 2; dumpsys activity recents | grep '* Recent #'")))
    r.check("pressed 'Clear all' in the recent-apps screen", done, f"{tasks} tasks before, {left} after")
    all_back(r, "all apps running and held after 'Clear all'", 40, before)
    r.check("the guard itself is running", bool(pid(PKG + ":guard")))


def doze(r):
    sh("dumpsys battery unplug; input keyevent SLEEP; dumpsys deviceidle force-idle")
    r.check("the phone is in deep sleep", "IDLE" in sh("dumpsys deviceidle get deep"))
    before = newest()
    for p in PIGS:
        sh(f"am force-stop {p}")
    all_back(r, "killed in deep sleep: all back and held", 40, before)
    r.check("still in deep sleep", "IDLE" in sh("dumpsys deviceidle get deep"))
    sh("dumpsys deviceidle unforce; dumpsys battery reset; input keyevent WAKEUP; wm dismiss-keyguard")


def reboot(r):
    adb("reboot")
    time.sleep(8)
    ok, took = wait_for(lambda: sh("getprop sys.boot_completed") == "1", 150, step=2)
    r.check("restarted", bool(ok), f"{took:.0f} s")
    sh("input keyevent WAKEUP; wm dismiss-keyguard")
    ok, took = wait_for(lambda: pid(PKG + ":guard"), 90, step=1)
    r.check("the guard started by itself", bool(ok), f"{took:.0f} s after start-up")
    time.sleep(5)
    s = state()
    r.check("it kept its permissions", s["look"] == s["pin"] == s["watch"] == "true", s["raw"][:90])
    all_back(r, "all apps running and held again", 90)


if __name__ == "__main__":
    wanted = sys.argv[1:] or ["storm", "recents", "doze", "reboot"]
    report = Report()
    keep_all()
    for name in wanted:
        print(f"-- {name}", flush=True)
        globals()[name](report)
    sys.exit(report.finish())
