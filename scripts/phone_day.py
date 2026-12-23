"""Measurements on a real phone. One step at a time, each one says what it found.

    ANDROID_SERIAL=<serial> python scripts/phone_day.py before
    ANDROID_SERIAL=<serial> python scripts/phone_day.py install <apk>
    ANDROID_SERIAL=<serial> python scripts/phone_day.py ranks
    ANDROID_SERIAL=<serial> python scripts/phone_day.py wake <package>
    ANDROID_SERIAL=<serial> python scripts/phone_day.py watch <seconds>
    ANDROID_SERIAL=<serial> python scripts/phone_day.py frost
    ANDROID_SERIAL=<serial> python scripts/phone_day.py after

before, ranks, watch, frost and after only read. install puts Holdfast on the phone and runs its setup
(undo: setup.sh undo). wake force-stops one app that Holdfast keeps, once, to see whether and how
it comes back: pick one whose notifications do not matter.

Output goes to research/phone/<model>/, which is private and not in the repository.
"""
import collections
import os
import re
import sys
import time

from rig import PKG, adb, adj, hook, pid, sh, state, wait_for

SCRIPT = f"/sdcard/Android/data/{PKG}/files/setup.sh"


def keep(name, text):
    model = sh("getprop ro.product.model").replace(" ", "_") or "unknown"
    folder = os.path.join("research", "phone", model)
    os.makedirs(folder, exist_ok=True)
    path = os.path.join(folder, f"{time.strftime('%m%d-%H%M%S')}-{name}.txt")
    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print("   saved:", path)
    return text


def kills():
    """What the phone's own managers ended, by rank, from the event log it still has."""
    ranks = collections.Counter()
    best = []
    for line in sh("logcat -d -b events -s am_kill", timeout=120).splitlines():
        m = re.search(r"am_kill *: *\[(\d+),(\d+),([^,]+),(-?\d+),(.*?)(?:,\d+)?\]$", line)
        if not m or "iaware" not in m.group(5).lower() and "powergenie" not in m.group(5).lower():
            continue
        rank = int(m.group(4))
        ranks["250 or better" if rank <= 250 else "251-499" if rank < 500 else "500-899" if rank < 900 else "900 or worse"] += 1
        best.append((rank, line[6:18], m.group(3), m.group(5)))
    print("   ended by the phone, by rank:", dict(ranks))
    for b in sorted(best)[:8]:
        print("     ", *b)


def before():
    print("== the phone")
    for name in ("ro.product.model", "ro.build.version.release", "ro.build.display.id", "ro.config.hw_optb",
                 "persist.sys.iaware_google_conn", "persist.sys.iaware.mngenhance"):
        print(f"   {name} = {sh('getprop ' + name)}")
    lines = sh("dumpsys package packages | grep 'User 0:'", timeout=90).splitlines()
    opened = [l for l in lines if "notLaunched=false" in l and "installed=true" in l]
    print(f"   opened apps: {len(opened)}, silenced now: {sum(' stopped=true' in l for l in opened)}, "
          f"by iAware: {sum('iAwareStopped=true' in l for l in opened)}")
    kills()
    ends = keep("exit-info", sh("dumpsys activity exit-info", timeout=120))
    types = collections.Counter(re.findall(r"iAware[A-Z]\[\w+\][^(\n]*\(([\w-]+)\)", ends))
    print("   kinds of processes iAware ended:", dict(types))
    print("   the two that matter to us:", {k: types.get(k, 0) for k in ("service", "force-imp")})
    line = keep("gcm", sh("dumpsys activity service com.google.android.gms/.gcm.GcmService", timeout=60))
    for l in line.splitlines():
        if re.search(r"Is client connected|connects=|connectTime|^\s*\d\d-\d\d \d\d:00 \|", l):
            print("  ", l.strip())
    print("   Google exempt from battery saving:", sh("cmd deviceidle whitelist | grep -c google"))
    keep("logcat", sh("logcat -d -b all", timeout=180))


def install(apk):
    print(adb("install", "-r", "--user", "0", apk, timeout=300).strip()[-200:])
    sh(f"am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(3)
    print(keep("setup", sh(f"sh {SCRIPT}", timeout=120)))


def ranks():
    s = state()
    print("  ", s["raw"].split(" | ")[0])
    for key, a in s["apps"].items():
        name = key.split("@")[0]
        print(f"   {key}: rank {adj(name)}, held={a['held']} tied={a['tied']} exempt={a['exempt']} gone={a['gone']} woken={a['woken']}")
    print(f"   guard: rank {adj(PKG + ':guard')};  message line: rank {adj('com.google.android.gms.persistent')}")


def wake(package):
    old = pid(package)
    print(f"   {package}: process {old}, rank {adj(package)}")
    sh("input keyevent HOME; logcat -c")
    start = time.monotonic()
    sh(f"am force-stop {package}")
    new, _ = wait_for(lambda: (lambda n: n if n and n != old else None)(pid(package)), 60)
    print(f"   back after {time.monotonic() - start:.1f} s" if new else "   did not come back within a minute")
    time.sleep(3)
    log = keep("wake-" + package, sh("logcat -d -b all", timeout=120))
    for l in log.splitlines():
        if "Holdfast" in l or re.search(r"(?i)prevent|trustsbase|not allowed to start|appstart", l) and package in l:
            print("     ", l[6:200])
    print("   silenced:", " stopped=true" in sh(f"dumpsys package {package} | grep -m1 ' stopped='"), " rank:", adj(package))


def watch(seconds="60"):
    """Press "close all" (or lock the phone) during this time. Prints every change."""
    s = state()
    names = [k.split("@")[0] for k in s["apps"]] + [PKG + ":guard", "com.google.android.gms.persistent"]
    seen = {n: pid(n) for n in names}
    print("   now:", seen)
    end = time.monotonic() + float(seconds)
    while time.monotonic() < end:
        time.sleep(0.4)
        for n in names:
            p = pid(n)
            if p != seen[n]:
                print(f"   {time.strftime('%H:%M:%S')} {n}: {seen[n] or 'gone'} -> {p or 'GONE'}", flush=True)
                seen[n] = p
    print("   journal:\n     ", hook("journal", limit=25).replace(" | ", "\n      "))
    kills()


def frost():
    """Which of them does the phone hold frozen right now? The kernel's word, not Android's list."""
    names = [k.split("@")[0] for k in state()["apps"]] + [PKG + ":guard", "com.google.android.gms.persistent"]
    for n in names:
        p = pid(n)
        print(f"   {n}: process {p or '-'}, frozen: {sh(f'cmd activity isfrozen {p}') if p else '-'}")
    log = [l for l in sh("logcat -d -s HnFreezerController:*", timeout=60).splitlines() if " freeze " in l and "result=0" in l]
    print(f"   freezes in the log: {len(log)}")
    for l in log[-6:]:
        print("     ", l[6:180])


def after():
    print(keep("report", hook("report"))[:3_000])
    kills()
    keep("logcat", sh("logcat -d -b all", timeout=180))


if __name__ == "__main__":
    step, *words = sys.argv[1:] or ["before"]
    print("==", step)
    {"before": before, "install": install, "ranks": ranks, "wake": wake, "watch": watch, "frost": frost, "after": after}[step](*words)
