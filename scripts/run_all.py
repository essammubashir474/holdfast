"""Every test on several emulators at the same time, with a short result for each.

    python scripts/run_all.py <apk> emulator-5592 emulator-5594 [only=guard,storm] [logs=<folder>]

The parts for one emulator run one after the other, because each builds on the state of the phone;
the emulators do not wait for each other. The apk must be the debug or the rehearsal build.
"""
import os
import subprocess
import sys
import threading
import time

HERE = os.path.dirname(os.path.abspath(__file__))

# In this order: the first installs the app and sets it up, the last ones start from nothing.
PARTS = {
    "guard": ["test_guard.py", "<apk>"],
    "storm": ["test_storm.py", "storm", "recents", "doze"],
    "extras": ["test_extras.py", "silenced", "setup", "doze", "anchor", "sharing", "stopped"],
    "line": ["test_extras.py", "line"],
    "busy": ["test_busy.py"],
    "profile": ["test_profile.py"],
    "boot": ["test_boot.py", "reboot"],
    "sides": ["test_sides.py", "<apk>"],
    "wireless": ["test_wireless.py", "<apk>"],
    "pairing": ["test_pairing.py", "<apk>"],
}
# Seconds for one part. Most take one or two minutes, but not on a busy computer.
LIMIT = 900 * float(os.environ.get("SLOW", "1"))
say = threading.Lock()


def run(serial, apk, parts, logs, results):
    for part in parts:
        script, *words = PARTS[part]
        words = [apk if w == "<apk>" else w for w in words]
        log = os.path.join(logs, f"{serial}-{part}.txt")
        start = time.monotonic()
        with open(log, "w", encoding="utf-8") as f:
            try:
                subprocess.run([sys.executable, "-X", "utf8", os.path.join(HERE, script), *words],
                               stdout=f, stderr=subprocess.STDOUT, timeout=LIMIT,
                               env={**os.environ, "ANDROID_SERIAL": serial})
            except subprocess.TimeoutExpired:
                f.write(f"\nFAIL  not finished after {LIMIT:.0f} s\n")
        with open(log, encoding="utf-8", errors="replace") as f:
            text = f.read()
        lines = text.splitlines()
        total = next((l for l in reversed(lines) if l.endswith(" passed")), "ended early")
        bad = [l for l in lines if l.startswith("FAIL")]
        results.append((serial, part, not bad and total != "ended early"))
        with say:
            print(f"{serial} {part:9} {total}  ({time.monotonic() - start:.0f} s)", flush=True)
            for l in bad:
                print(f"    {l[:230]}", flush=True)
            if total == "ended early":
                print("    " + "\n    ".join(l[:200] for l in lines[-6:]), flush=True)


def main():
    apk = sys.argv[1]
    named = dict(w.split("=", 1) for w in sys.argv[2:] if "=" in w)
    serials = [w for w in sys.argv[2:] if "=" not in w]
    parts = named["only"].split(",") if "only" in named else list(PARTS)
    logs = named.get("logs", "test-logs")
    os.makedirs(logs, exist_ok=True)
    results = []
    threads = [threading.Thread(target=run, args=(s, apk, parts, logs, results)) for s in serials]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    bad = [f"{s} {p}" for s, p, ok in results if not ok]
    print(f"\n{len(results) - len(bad)} of {len(results)} parts passed" + (f"; not: {', '.join(bad)}" if bad else ""))
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
