"""The parts around the guard: silenced apps, the message line, exemptions and their undo, Doze,
and Holdfast itself being force-stopped.

    python scripts/test_extras.py [silenced] [line] [setup] [doze] [anchor] [sharing] [stopped]

Run test_guard.py first; it installs the app and does the setup.
"""
import re
import sys
import time

from rig import PKG, Report, adb, adj, hook, pid, sh, state, wait_for

KEPT = ["com.google.android.apps.messaging", "com.google.android.calendar"]
OTHER = "com.google.android.deskclock"
SCRIPT = f"/sdcard/Android/data/{PKG}/files/setup.sh"


def is_stopped(p):
    return " stopped=true" in sh(f"dumpsys package {p} | grep -m1 ' stopped='")


def open_and_leave(p):
    sh(f"monkey -p {p} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3; input keyevent HOME; sleep 1")


def silence(p):
    """The way a cleaner leaves an app: first its process ends, then it is marked as stopped."""
    open_and_leave(p)
    wait_for(lambda: not (sh(f"am kill {p}") or pid(p)), 15, step=0.5)
    # Asked in the same breath: Holdfast may be faster than the next question.
    return " stopped=true" in sh(f"am force-stop {p}; dumpsys package {p} | grep -m1 ' stopped='")


def silenced(r):
    hook("drop", key=OTHER)
    hook("reach", on=1)
    r.check("the app is silenced", silence(OTHER))
    ok, took = wait_for(lambda: not is_stopped(OTHER), 20)
    r.check("Holdfast makes it reachable again", bool(ok), f"after {took:.1f} s")
    time.sleep(2)
    freed = [e for e in hook("journal", limit=20).split(" | ") if e.startswith("FREED")]
    r.check("and writes it down", bool(freed) and OTHER in freed[0], freed[0] if freed else "")

    # Stopped while it ran, unsigned: that is what the button on the Settings page looks like.
    open_and_leave(OTHER)
    sh(f"am force-stop {OTHER}")
    time.sleep(12)
    r.check("an app stopped by hand stays stopped", is_stopped(OTHER))

    hook("reach", on=0)
    silence(OTHER)
    time.sleep(10)
    r.check("switched off, it leaves the others alone", is_stopped(OTHER))
    hook("reach", on=1)
    ok, took = wait_for(lambda: not is_stopped(OTHER), 25)
    r.check("switched on again, it finds what was silenced meanwhile", bool(ok), f"after {took:.1f} s")


def beats():
    text = sh("dumpsys activity service com.google.android.gms/.gcm.GcmService | grep -E 'Sent Client HB|Received Client HB Ack'")
    return text.splitlines()


def line(r):
    service = sh("dumpsys activity services com.google.android.gms/.gcm.PushMessagingRegistrarProxy")
    r.check("connected to the service where apps register for messages", PKG in service)
    before = len(beats())
    # More than a minute after the last request, or Play services ignores it.
    time.sleep(66)
    sh("input keyevent SLEEP; sleep 1; input keyevent WAKEUP; wm dismiss-keyguard")
    time.sleep(4)
    now = beats()
    r.check("the message line is checked when the screen comes on", len(now) > before, now[-1].strip() if now else "")


def idle_list():
    return sh("cmd deviceidle whitelist")


def data_list():
    return sh("cmd netpolicy list restrict-background-whitelist")


def setup(r):
    # A second app that its owner had restricted.
    sh(f"cmd appops set --user 0 {KEPT[1]} RUN_ANY_IN_BACKGROUND ignore")
    sh(f"sh {SCRIPT} undo")
    time.sleep(2)
    idle, data = idle_list(), data_list()
    out = sh(f"sh {SCRIPT}")
    r.check("the setup runs from where Holdfast puts it", "Done." in out, out.splitlines()[-2] if out else "")
    listed = idle_list()
    r.check("the kept apps are exempt from battery saving", all(f"user,{p}," in listed for p in KEPT + [PKG]))
    # Back at its usual value, it is not in the list any more on some versions.
    r.check("a ban on background work is lifted", "RUN_ANY_IN_BACKGROUND: ignore" not in sh(f"cmd appops get {KEPT[1]}"))
    time.sleep(3)
    s = state()
    r.check("and Holdfast knows", all(s["apps"].get(p, {}).get("exempt") == "true" for p in KEPT), s["raw"][:60])
    r.check("running it twice changes nothing more", "Done." in sh(f"sh {SCRIPT}"))
    changes = sh("cat /data/local/tmp/holdfast.changes")
    r.check("every change is on record once", len(changes.splitlines()) == len(set(changes.splitlines())), changes.replace("\n", "; "))

    sh(f"sh {SCRIPT} undo")
    r.check("undo: the battery list is what it was", idle_list() == idle)
    r.check("undo: the data saver list too", data_list() == data, data_list())
    r.check("undo: the ban is back", "RUN_ANY_IN_BACKGROUND: ignore" in sh(f"cmd appops get {KEPT[1]}"))
    gone = sh(f"dumpsys package {PKG} | grep -E 'SET_PROCESS_LIMIT: granted|DUMP: granted' | sort -u")
    r.check("undo: Holdfast has no special rights", "granted=true" not in gone, gone.replace("\n", "; "))
    sh(f"cmd appops set --user 0 {KEPT[1]} RUN_ANY_IN_BACKGROUND allow")
    r.check("set up again", "Done." in sh(f"sh {SCRIPT}"))
    ok, took = wait_for(lambda: (lambda s: s["pin"] == s["watch"] == "true")(state()), 20, step=1)
    r.check("and at work again", bool(ok), f"after {took:.0f} s")


def doze(r):
    def after():
        m = re.search(r"light_after_inactive_to=(\S+)", sh("dumpsys deviceidle | grep -m1 light_after_inactive_to"))
        return m and m.group(1)

    # A run that was cut off may have left it on.
    hook("nodoze", on=0)
    time.sleep(1)
    normal = after()
    hook("nodoze", on=1)
    time.sleep(3)
    on = after()
    if state()["candoze"] == "false":
        # Android 12 to 14 do not look at the setting, until the second update of 14.
        r.check("this version cannot be told, and Holdfast says so", on == normal and state()["nodoze"] == "false", f"{normal} -> {on}")
        value = sh("settings get global device_idle_constants")
        r.check("nothing is left behind", value in ("null", ""), value)
        return
    r.check("the phone never dozes off", on != normal and "30d" in (on or ""), f"{normal} -> {on}")
    r.check("and Holdfast knows", state()["nodoze"] == "true")
    hook("nodoze", on=0)
    time.sleep(2)
    r.check("switched back", after() == normal, after())
    value = sh("settings get global device_idle_constants")
    r.check("nothing is left behind", value in ("null", ""), value)


def anchor(r):
    """The firmer hold: a better rank for the guard, and through the connection for the app too."""
    tied = "com.google.android.gm"
    setting = "settings get secure enabled_accessibility_services"
    # A real one: Android clears services that do not exist out of the list.
    found = [l.strip() for l in sh("cmd package query-services --brief -a android.accessibilityservice.AccessibilityService").splitlines()
             if "/" in l and PKG not in l]
    other = next((f for f in found if "switchaccess" not in f.lower() and "talkback.TalkBack" not in f), "")
    was_kept = tied in state()["apps"]
    hook("keep", key=tied, grip=0)
    wait_for(lambda: state()["apps"].get(tied, {}).get("tied") == "true", 20, step=1)
    sh(f"settings put secure enabled_accessibility_services {other}")
    r.check("the usual rank is 200", adj(PKG + ":guard") == adj(tied) == 200, f"{adj(PKG + ':guard')}, {adj(tied)}")
    hook("anchor", on=1)
    ok, took = wait_for(lambda: adj(PKG + ":guard") == adj(tied) == 100, 15, step=0.5)
    r.check("with the firmer hold it is 100", bool(ok), f"{adj(PKG + ':guard')}, {adj(tied)} after {took:.0f} s")
    name = other.split("/")[-1]
    r.check("the owner's other services stay on", bool(other) and name in sh(setting), other)
    hook("anchor", on=0)
    time.sleep(2)
    r.check("switched off again, only ours is gone", name in sh(setting) and PKG not in sh(setting), sh(setting))
    r.check("and the rank is the usual one", adj(PKG + ":guard") == 200)
    sh("settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0")
    if not was_kept:
        hook("drop", key=tied)


def sharing(r):
    """The file its owner may share. Other apps are counted in it, but not named."""
    text = hook("report")
    parts = dict(re.findall(r"== ([^\n]+)\n(.*?)(?=\n== |\Z)", text, re.S))
    r.check("the report is written", {"guard", "kept apps", "how all apps ended, counted"} <= set(parts), ", ".join(parts))
    r.check("it names the kept apps", KEPT[0] in parts.get("kept apps", ""))
    counted = parts.get("how all apps ended, counted", "")
    r.check("and no others", " x " in counted and not re.search(r"\bcom\.\w+", counted), counted[:80].replace("\n", "; "))


def stopped(r):
    """Not by Holdfast's own choice: some cleaners force-stop everything in reach."""
    old = pid(PKG + ":guard")
    sh(f"am force-stop {PKG}")
    ok, took = wait_for(lambda: (lambda n: n if n and n != old else None)(pid(PKG + ":guard")), 90, step=1)
    r.check("force-stopped, the guard comes back by itself", bool(ok), f"after {took:.0f} s")
    if ok:
        ok, more = wait_for(lambda: all((adj(p) or 999) <= 250 for p in KEPT), 30, step=1)
        r.check("and holds the apps", bool(ok), f"after {more:.0f} s more")
        ok, more = wait_for(lambda: state()["listening"] == "true", 30, step=2)
        r.check("notification access is connected", bool(ok), f"after {more:.0f} s more")


if __name__ == "__main__":
    wanted = sys.argv[1:] or ["silenced", "line", "setup", "doze", "anchor", "sharing", "stopped"]
    report = Report()
    for app in KEPT:
        hook("keep", key=app, grip=0)
    time.sleep(4)
    for name in wanted:
        print(f"-- {name}", flush=True)
        globals()[name](report)
    sys.exit(report.finish())
