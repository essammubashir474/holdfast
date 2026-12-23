"""Helpers for driving Holdfast on a phone or emulator from the test scripts."""
import os
import re
import subprocess
import time

ADB = os.environ.get("ADB") or os.path.join(
    os.environ["LOCALAPPDATA"], "Android", "Sdk", "platform-tools", "adb.exe")
SERIAL = os.environ.get("ANDROID_SERIAL", "emulator-5590")

# For a server that these scripts have to start. Several emulators with a Wi-Fi announce the same
# names, and that crashes the network discovery of adb 36 together with the whole server. The second
# one lets it find emulators by itself above port 5585.
os.environ.setdefault("ADB_MDNS", "0")
os.environ.setdefault("ADB_LOCAL_TRANSPORT_MAX_PORT", "5600")
PKG = "com.essam.holdfast"
HOOK = PKG + "/.debug.TestReceiver"

# Several emulators may be at it at the same time. Not part of the repository.
SHOTS = os.path.join("research", "shots", SERIAL)
os.makedirs(SHOTS, exist_ok=True)


# How many times slower than usual this computer is. All waiting times grow with it.
SLOW = float(os.environ.get("SLOW", "1"))


def adb(*args, timeout=60):
    r = subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, timeout=timeout * SLOW)
    return (r.stdout + r.stderr).decode("utf-8", "replace").replace("\r", "")


def sh(command, timeout=60):
    return adb("shell", command, timeout=timeout).strip()


def hook(action, **extras):
    """Calls the debug build's test receiver and returns its answer."""
    words = [f"am broadcast -n {HOOK} -a {action} --include-stopped-packages"]
    for k, v in extras.items():
        words.append(f"--ei {k} {v}" if isinstance(v, int) else f"--es {k} '{v}'")
    out = sh(" ".join(words))
    m = re.search(r'data="(.*)"', out, re.S)
    return m.group(1) if m else out


def state():
    """The guard's own view, as {'pin': 'true', ..., 'apps': {key: {...}}}."""
    text = hook("state")
    head, *apps = text.split(" | ")
    out = dict(re.findall(r"(\w+)=(\[[^\]]*\]|\S*)", head))
    out["apps"] = {}
    for a in apps:
        key, rest = a.split(" ", 1)
        out["apps"][key] = dict(re.findall(r"(\w+)=(\S*)", rest))
    out["raw"] = text
    return out


def pid(process):
    return sh(f"pidof {process}").split(" ")[0]


def end(process):
    """Ends one of Holdfast's own processes from outside."""
    p = pid(process)
    # Only a debuggable build lets us in. The other way out is a crash on demand.
    if "not debuggable" in sh(f"run-as {PKG} kill -9 {p}"):
        sh(f"am crash {p}")


def adj(process):
    p = pid(process)
    return int(sh(f"cat /proc/{p}/oom_score_adj") or 9999) if p else None


def wait_for(check, seconds, step=0.15):
    """Polls until check() is truthy; returns (value, seconds waited) or (None, seconds)."""
    start = time.monotonic()
    while True:
        value = check()
        waited = time.monotonic() - start
        if value:
            return value, waited
        if waited > seconds * SLOW:
            return None, waited
        time.sleep(step)


class Report:
    def __init__(self):
        self.failed = []
        self.count = 0

    def check(self, name, ok, note=""):
        self.count += 1
        if not ok:
            self.failed.append(name)
        print(f"{'PASS' if ok else 'FAIL'}  {name}" + (f"  ({note})" if note else ""), flush=True)
        return ok

    def finish(self):
        print(f"\n{self.count - len(self.failed)} of {self.count} passed", flush=True)
        for f in self.failed:
            print("  failed:", f)
        return 1 if self.failed else 0
