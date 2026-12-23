"""Apps in the work profile, and apps that nothing can wake.

    python scripts/test_profile.py

Run test_guard.py first. Creates a work profile on the emulator and removes it again.
"""
import re
import sys
import time

from helper import HELPER, HOLLOW, build_hollow, install, tell
from rig import PKG, Report, adb, hook, sh, state, wait_for

APP = "com.google.android.deskclock"


def pid_of(user):
    """Process of APP in one user space."""
    for line in sh("ps -A -o USER,PID,NAME").splitlines():
        words = line.split()
        if len(words) == 3 and words[2] == APP and words[0].startswith(f"u{user}_"):
            return words[1]
    return None


def adj(p):
    v = sh(f"cat /proc/{p}/oom_score_adj 2>/dev/null")
    return int(v) if v.lstrip("-").isdigit() else 9999


def profile(r):
    # Left behind by a run that was cut off.
    for old in re.findall(r"UserInfo\{(\d+):Work:", sh("pm list users")):
        sh(f"pm remove-user {old}")
    out = sh("pm create-user --profileOf 0 --managed Work")
    m = re.search(r"id (\d+)", out)
    if not r.check("a work profile exists", bool(m), out):
        return
    user = m.group(1)
    key = f"{APP}@{user}"
    try:
        sh(f"am start-user -w {user}; pm install-existing --user {user} {APP}")
        # Without the grant for the other user space none of this may work, and it says so.
        sh(f"am start --user {user} -n $(cmd package resolve-activity --user {user} --brief {APP} | tail -1); sleep 4; input keyevent HOME")
        hook("keep", key=key, grip=0)
        ok, took = wait_for(lambda: pid_of(user), 40, step=1)
        r.check("its copy of the app runs", bool(ok), f"after {took:.0f} s")
        ok, took = wait_for(lambda: adj(pid_of(user) or 0) <= 250, 30, step=1)
        r.check("and is held", bool(ok), f"after {took:.0f} s")
        mine = pid_of(0)
        old = pid_of(user)
        sh(f"am force-stop --user {user} {APP}")
        ok, took = wait_for(lambda: pid_of(user) not in (None, old), 45, step=1)
        r.check("force-stopped, it comes back", bool(ok), f"after {took:.0f} s, looked at every 20 s")
        r.check("the personal copy was not touched", pid_of(0) == mine)
        # Some apps are started again by somebody else before the guard has made its round.
        ok, took = wait_for(lambda: state()["apps"].get(key, {}).get("last") == "FORCE_STOP", 25, step=1)
        r.check("the guard knows why it had ended", bool(ok), f"after {took:.0f} s more, {state()['apps'].get(key, {})}")
        a_break(r, user, key)
    finally:
        hook("drop", key=key)
        sh(f"pm remove-user {user}")


def a_break(r, user, key):
    """The owner switches the work profile off for the evening, and on again in the morning."""
    install()
    out = tell("rest", user=int(user), on=1)
    r.check("the work profile is switched off", 'data="true"' in out, out[-60:])
    ok, took = wait_for(lambda: state()["apps"].get(key, {}).get("left") == "PROFILE_OFF", 60, step=2)
    # Told that the work profile closes, the app may be busy for a moment. Then it is on its own.
    loose, more = wait_for(lambda: adj(pid_of(user) or 0) > 250, 20, step=1)
    r.check("Holdfast respects that", bool(ok and loose), f"after {took:.0f} s, let go after {more:.0f} s more")
    tell("rest", user=int(user), on=0)
    ok, took = wait_for(lambda: pid_of(user) and adj(pid_of(user)) <= 250, 60, step=2)
    r.check("switched on again, the app is back and held", bool(ok), f"after {took:.0f} s")
    adb("uninstall", HELPER)


def unreachable(r):
    found = HOLLOW
    out = install(build_hollow)
    r.check("an app without any way in is installed", "Success" in out, out.strip()[-60:])
    hook("keep", key=found, grip=0)
    time.sleep(1)
    r.check("Holdfast sees that there is no way", state()["apps"].get(found, {}).get("routes") == "0")
    ok, took = wait_for(lambda: "stuck" in sh(f"dumpsys notification | grep -E 'NotificationRecord.*{PKG}' | grep -o 'channel=[a-z]*'"), 90, step=2)
    r.check("its owner is told", bool(ok), f"after {took:.0f} s")
    sh(f"monkey -p {found} -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3; input keyevent HOME")
    ok, took = wait_for(lambda: "stuck" not in sh(f"dumpsys notification | grep -E 'NotificationRecord.*{PKG}' | grep -o 'channel=[a-z]*'"), 20, step=1)
    r.check("and the notice goes away once it is opened", bool(ok), f"after {took:.0f} s")
    hook("drop", key=found)
    adb("uninstall", found)


if __name__ == "__main__":
    report = Report()
    for name in sys.argv[1:] or ["profile", "unreachable"]:
        print(f"-- {name}", flush=True)
        globals()[name](report)
    sys.exit(report.finish())
