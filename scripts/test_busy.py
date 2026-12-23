"""Situations that come up now and then on a phone in use, made to happen on demand.

    python scripts/test_busy.py [wakelock] [codes] [swiped] [archived]

Run test_guard.py first. Builds and installs a small helper app, and removes it again.
"""
import re
import sys
import time

from helper import HELPER, HOLLOW, build_hollow, install, tell
from rig import PKG, Report, adb, adj, hook, pid, sh, state, wait_for
from shots import nodes, tap

LOCK = "helper:busy"


def up_for(process):
    """Seconds since a process was started."""
    parts = [int(p) for p in re.split("[:-]", sh(f"ps -o ETIME= -p {pid(process)}").strip()) if p.isdigit()]
    return sum(n * f for n, f in zip(reversed(parts), (1, 60, 3600, 86400)))


def lock_line():
    return sh(f"dumpsys power | grep '{LOCK}' | grep PARTIAL_WAKE_LOCK | head -1")


def wakelock(r):
    """An app that keeps the processor awake, but has sunk so low that Android suspends that."""
    hook("drop", key=HELPER)
    sh(f"am force-stop {HELPER}")
    tell("hold")
    low, _ = wait_for(lambda: (adj(HELPER) or 0) >= 900, 30, step=1)
    # Android waits a minute before it calls an app idle. This is the same, at once.
    sh(f"am make-uid-idle {HELPER}")
    off, _ = wait_for(lambda: "DISABLED" in lock_line(), 20, step=1)
    r.check("an unprotected app's wake lock is suspended", bool(low and off), lock_line()[:90])
    sh("logcat -c")
    hook("keep", key=HELPER, grip=0)
    s = state()
    ok, took = wait_for(lambda: (adj(HELPER) or 999) <= 250, 10, step=0.3)
    r.check("kept, it is held", bool(ok), f"rank {adj(HELPER)} after {took:.1f} s")
    r.check("its wake lock counts again", lock_line() != "" and "DISABLED" not in lock_line(), lock_line()[:90])
    r.check("and Holdfast does not think that holding is impossible", s["pin"] == "true" and s["trouble"] == "[]", s["trouble"][:120])
    stumbled = [l.split("Holdfast: ")[1] for l in sh("logcat -d -s Holdfast:*").splitlines() if "stumbled" in l]
    print("      " + (stumbled[0] if stumbled else "Android did not stumble this time"))
    tell("letgo")
    hook("drop", key=HELPER)


def delays():
    return [int(v) for v in hook("delays", key=HELPER).split()]


# Recognises login codes. Google's own assistant on the emulators does not.
ASSISTANT = "com.google.android.ext.services/android.ext.services.notification.Assistant"


def codes(r):
    """How late a message was. Since Android 15, messages with a login code are blacked out for us."""
    before = re.search(r"Live notification assistants.*\n\s*ComponentInfo\{([^}]+)\}", sh("dumpsys notification"))
    sh(f"cmd notification allow_assistant {ASSISTANT}")
    try:
        measure(r)
    finally:
        if before:
            sh(f"cmd notification allow_assistant {before.group(1)}")


def measure(r):
    hook("keep", key=HELPER, grip=0)
    r.check("notification access is connected", bool(wait_for(lambda: state()["listening"] == "true", 30, step=1)[0]))
    # Messages from before the guard was there are not measured.
    wait_for(lambda: up_for(PKG + ":guard") > 60, 60, step=2)
    known = len(delays())
    for n, (name, age, text) in enumerate([
        ("an ordinary message", 40, "Shall we meet at the station?"),
        ("a message with a login code", 50, "Your verification code is 482915. Do not share it."),
    ]):
        tell("say", id=n + 1, age=age, text=text)
        ok, _ = wait_for(lambda: len(delays()) > known, 10, step=0.5)
        new = delays()[-1] if ok else None
        known = len(delays())
        r.check(f"{name}, {age} seconds late, is noted as late", new is not None and abs(new - age * 1000) < 5_000, f"{new} ms")
    tell("say", id=3, age=0, text="Now")
    time.sleep(3)
    r.check("a time that is only the moment of posting is no measurement", len(delays()) == known, str(delays()[-3:]))
    blank = sh("dumpsys notification --noredact").count("mSensitiveContent=true")
    print(f"      blacked out by Android: {blank}")
    hook("drop", key=HELPER)


def ours():
    """Holdfast's own notifications that are out, by number."""
    text = sh(f"dumpsys notification | grep -E 'NotificationRecord\\(.*pkg={PKG} '")
    return set(re.findall(r" id=(\d+) ", text))


def swipe_away(pattern):
    """Swipes the first notification with this text off the shade, as a finger would."""
    sh("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar expand-notifications")
    time.sleep(1.5)
    for _ in range(4):
        for t, d, b in nodes():
            if re.search(pattern, t):
                y = (b[1] + b[3]) // 2
                sh(f"input swipe 200 {y} 1000 {y} 180")
                time.sleep(1.5)
                sh("cmd statusbar collapse")
                return True
        sh("input swipe 500 1500 500 900 200")
        time.sleep(0.8)
    sh("cmd statusbar collapse")
    return False


def swiped(r):
    """Since Android 14 the notification of a service can be swiped away."""
    if int(sh("getprop ro.build.version.sdk")) < 34:
        return print("      not possible on this version")
    r.check("the guard shows its notification", "1" in ours(), str(ours()))
    # On a busy computer the finger is slow, and the notification snaps back.
    for _ in range(4):
        found = swipe_away(r"^Holding \d+ app")
        ok, _ = wait_for(lambda: "1" not in ours(), 5, step=0.5)
        if ok:
            break
    r.check("it can be swiped away", found and bool(ok), f"found on the shade: {found}")
    sh(f"am broadcast -n {PKG}/.guard.StartReceiver -a {PKG}.SETUP_DONE")
    time.sleep(3)
    r.check("and does not come back with the next look", "1" not in ours(), str(ours()))
    service = sh(f"dumpsys activity services {PKG}/.guard.GuardService | grep -m1 isForeground")
    r.check("the guard goes on as before", "isForeground=true" in service, service.strip())
    kept = next(iter(state()["apps"]), None)
    if kept:
        old = pid(kept)
        sh(f"am force-stop {kept}")
        ok, took = wait_for(lambda: pid(kept) not in ("", old), 15)
        r.check("and still brings an app back", bool(ok), f"after {took:.1f} s")
        r.check("quietly", "1" not in ours(), str(ours()))


def offered(name):
    """Whether the list of apps to choose from has this one."""
    sh(f"cmd statusbar collapse; am force-stop {PKG}; am start -W -n {PKG}/.ui.MainActivity")
    time.sleep(3)
    tap("Add apps", "Choose apps")
    tap("Search")
    sh(f"input text {name}")
    # The first one is what was just typed.
    return bool(wait_for(lambda: [t for t, d, b in nodes()].count(name) > 1, 6, step=1)[0])


def archived(r):
    """Since Android 15 an app can be put away. Its icon stays, but there is nothing that could run."""
    if int(sh("getprop ro.build.version.sdk")) < 35:
        return print("      not possible on this version")
    install(build_hollow, "-i", HELPER)
    r.check("an installed app is offered", offered("Hollow"))
    out = sh(f"pm archive --user 0 {HOLLOW}")
    r.check("it can be archived", "Success" in out, out[-80:])
    r.check("then it is not offered any more", not offered("Hollow"))
    adb("uninstall", HOLLOW)
    sh("input keyevent HOME")


if __name__ == "__main__":
    wanted = sys.argv[1:] or ["wakelock", "codes", "swiped", "archived"]
    report = Report()
    if {"wakelock", "codes", "archived"} & set(wanted):
        out = install()
        report.check("the helper app is installed", "Success" in out, out.strip()[-80:])
    for name in wanted:
        print(f"-- {name}", flush=True)
        globals()[name](report)
    adb("uninstall", HELPER)
    sys.exit(report.finish())
