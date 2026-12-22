"""Collects what we need to know about how a phone treats background apps. Read-only.

    ANDROID_SERIAL=<serial> python scripts/phone_probe.py [facts] [code]

facts  system state as text files        -> research/phone/<model>/facts
code   the ROM's own process managers    -> research/phone/<model>/code

The output holds private things (installed apps, settings) and other people's code.
research/ is in .gitignore: it stays on this computer.
"""
import os
import sys
import time
from concurrent.futures import ThreadPoolExecutor

from rig import adb, sh

FACTS = {
    "getprop": "getprop",
    "services": "service list",
    "cmd_list": "cmd -l",
    "lru": "dumpsys activity lru",
    "processes": "dumpsys activity processes",
    "oom": "dumpsys activity oom",
    "am_settings": "dumpsys activity settings",
    "exit_info": "dumpsys activity exit-info",
    "recents": "dumpsys activity recents",
    "restrictions": "dumpsys activity restrictions",
    "deviceidle": "dumpsys deviceidle",
    "standby": "dumpsys usagestats appstandby",
    "appops": "cmd appops query-op RUN_ANY_IN_BACKGROUND ignore; echo; cmd appops query-op RUN_IN_BACKGROUND ignore",
    "power": "dumpsys power",
    "netpolicy": "dumpsys netpolicy",
    "alarm": "dumpsys alarm",
    "jobs": "dumpsys jobscheduler",
    "settings_global": "settings list global",
    "settings_secure": "settings list secure",
    "settings_system": "settings list system",
    "dc_am": "device_config list activity_manager",
    "dc_am_native": "device_config list activity_manager_native_boot",
    "dc_idle": "device_config list device_idle",
    "packages": "pm list packages -f -U --show-versioncode",
    "meminfo": "cat /proc/meminfo",
    "gcm": "dumpsys activity service com.google.android.gms/.gcm.GcmService",
    "listeners": "cmd notification list_listeners 2>/dev/null; settings get secure enabled_notification_listeners",
    "a11y": "settings get secure enabled_accessibility_services",
    "ps": "ps -A -o USER,PID,PPID,NAME,ARGS",
    # Honor's own services, by the names found in its framework.
    "h_sysres": "dumpsys hwsysresmanager",
    "h_multitask": "dumpsys multi_task",
    "h_powergenius": "dumpsys powergenius",
    "h_pgservice": "dumpsys pgservice",
    "h_files": "ls -laR /system/framework /system_ext/framework /product/framework 2>/dev/null; "
               "ls -la /system/app/HAware /system/app/HnIAware /system/priv-app/HnSystemServer 2>/dev/null",
    "h_config": "ls -laR /data/system/iaware /system/emui /system/etc/xml /product/etc /hw_product /preload "
                "2>/dev/null | head -3000",
}

CODE = [
    "/system/framework/services.jar", "/system/framework/hwServices.jar", "/system/framework/hnServices.jar",
    "/system/framework/hnextServices.jar", "/system/framework/services-magic.jar",
    "/system/app/HAware/HAware.apk", "/system/app/HnIAware/HnIAware.apk",
]


def folder(kind):
    model = sh("getprop ro.product.model").replace(" ", "_") or "unknown"
    path = os.path.join("research", "phone", model, kind)
    os.makedirs(path, exist_ok=True)
    return path


def facts():
    out = folder("facts")

    def one(item):
        name, command = item
        start = time.monotonic()
        try:
            text = sh(command, timeout=50)
        except Exception as e:  # noqa: BLE001 - a silent service must not stop the others
            text = f"!! {e}"
        with open(os.path.join(out, name + ".txt"), "w", encoding="utf-8") as f:
            f.write(text)
        return f"{len(text):>10,}  {time.monotonic() - start:4.1f} s  {name}"

    with ThreadPoolExecutor(4) as pool:
        for line in pool.map(one, FACTS.items()):
            print(line, flush=True)


def code():
    out = folder("code")
    wanted = [p for p in CODE if sh(f"ls {p} 2>/dev/null")]
    # Whatever this build calls its server parts.
    for p in sh("ls /system/framework/*.jar /system_ext/framework/*.jar 2>/dev/null").split():
        name = p.rsplit("/", 1)[1].lower()
        if any(w in name for w in ("service", "iaware", "powergenie", "hnext")) and p not in wanted:
            wanted.append(p)
    for pkg in ("com.hihonor.systemmanager", "com.hihonor.powergenie", "com.hihonor.iaware",
                "com.hihonor.android.launcher", "com.hihonor.systemserver"):
        for line in sh(f"pm path {pkg}").splitlines():
            p = line.removeprefix("package:").strip()
            if p.startswith("/") and p not in wanted:
                wanted.append(p)

    def pull(p):
        parts = [x for x in p.strip("/").split("/") if not x.startswith("~~")]
        target = os.path.join(out, "_".join(parts[-3:]))
        return p, adb("pull", p, target, timeout=300).strip().splitlines()[-1:]

    with ThreadPoolExecutor(3) as pool:
        for p, note in pool.map(pull, wanted):
            print(p, "->", *note, flush=True)


if __name__ == "__main__":
    for part in sys.argv[1:] or ["facts", "code"]:
        {"facts": facts, "code": code}[part]()
