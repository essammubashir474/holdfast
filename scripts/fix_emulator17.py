"""Makes the Android 17 emulator images usable on a PC where they restart for ever.

    ANDROID_SERIAL=emulator-5596 python scripts/fix_emulator17.py

Seen with emulator 37.3.10 on Windows and the images android-37.0 (google_apis) and android-37.2
(google_apis_ps16k): the screen compositor, and later the whole system, aborts with

    Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma

as soon as something reads a screen buffer back: the gesture bar, the previews for the recent-apps
screen, a screenshot. The image insists on a feature that the emulator has but does not announce.

This takes the check out of a copy of the image's graphics library, lays the copy over the original,
and restarts the system. The image itself is not changed, so it is needed after every start of the
emulator. It needs an image that allows `adb root`, that is one without the Play Store.

A Wi-Fi that apps can use (for wireless debugging, for example) comes with this start option:

    emulator -avd <name> -port 5596 -no-snapshot -feature -WiFiPacketStream
"""
import os
import re
import struct
import sys
import tempfile
import time

from rig import adb, sh, wait_for

LIBRARY = "/vendor/lib64/hw/mapper.ranchu.so"
COPY = "/data/local/tmp/mapper.so"
WORDS = b"!rcEnc->featureInfo()->hasReadColorBufferDma\0"


def without_check(code):
    """Finds the one jump that leads to the abort with these words, and removes it."""
    code = bytearray(code)
    words = code.find(WORDS)
    if words < 0:
        return None
    found = []
    for m in re.finditer(rb"\x0f\x84(....)", bytes(code), re.S):  # je <far>
        target = m.start() + 6 + struct.unpack("<i", m.group(1))[0]
        if not 0 < target < len(code) - 7 or code[target:target + 3] != b"\x48\x8d\x3d":  # lea rdi, [...]
            continue
        if target + 7 + struct.unpack("<i", code[target + 3:target + 7])[0] == words:
            found.append(m.start())
    if len(found) != 1:
        sys.exit(f"the check looks different in this image: {found}")
    code[found[0]:found[0] + 6] = b"\x90" * 6
    return bytes(code)


def main():
    wait_for(lambda: adb("get-state").strip() == "device", 120, step=2)

    def is_admin():
        # Whenever something restarts in there, the connection is gone for a moment.
        if sh("id -u") == "0":
            return True
        adb("root")
        return False

    if not wait_for(is_admin, 150, step=4)[0]:
        sys.exit("this image does not allow admin access")
    with tempfile.TemporaryDirectory() as folder:
        here, there = os.path.join(folder, "original.so"), os.path.join(folder, "patched.so")
        if not wait_for(lambda: "1 file pulled" in adb("pull", LIBRARY, here), 90, step=4)[0]:
            sys.exit("the library cannot be read")
        with open(here, "rb") as f:
            patched = without_check(f.read())
        if patched is None:
            sys.exit("nothing to do: this image has no such check")
        with open(there, "wb") as f:
            f.write(patched)
        if not wait_for(lambda: "1 file pushed" in adb("push", there, COPY), 90, step=4)[0]:
            sys.exit("the repaired library cannot be written")
    print(sh(
        f"stop; chown root:root {COPY}; chmod 644 {COPY}; chcon u:object_r:same_process_hal_file:s0 {COPY}; "
        f"nsenter -t 1 -m -- mount --bind {COPY} {LIBRARY}; ls -Z {LIBRARY}; "
        "setprop ctl.restart surfaceflinger; sleep 2; start"))
    time.sleep(15)
    up, took = wait_for(lambda: sh("getprop sys.boot_completed") == "1", 900, step=5)
    print("Android", sh("getprop ro.build.version.release"), "is up" if up else "did not come up", f"after {took + 15:.0f} s")
    return 0 if up else 1


if __name__ == "__main__":
    sys.exit(main())
