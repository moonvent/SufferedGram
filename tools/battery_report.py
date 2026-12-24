#!/usr/bin/env python3
"""Battery use of this app next to the official Telegram app and Google Play services.

Reads `dumpsys batterystats --charged` (since the last full charge, or since `--reset`) from the phone over adb and
prints, per app: total mAh, the share that is only the screen being lit while the app was open, CPU split by state
(foreground / background service / background / cached), wakelocks and radios, plus background mAh per hour.

  tools/battery_report.py            # report
  tools/battery_report.py --reset    # zero the counters now (then use the phone normally and report later)
  tools/battery_report.py --file x   # parse a saved dump instead of asking the phone

Use ANDROID_SERIAL when several devices are attached. Official Telegram receives pushes through Google Play services
(FCM), so part of its background cost is booked to Play services, which also serves many other apps: read that row
as an upper bound, not as Telegram's share.
"""
import argparse
import os
import re
import subprocess
import sys

APPS = [
    ("this app", "com.murbenchik.sufferedgram"),
    ("Telegram", "org.telegram.messenger"),
    ("Telegram (web build)", "org.telegram.messenger.web"),
    ("Telegram X", "org.thunderdog.challegram"),
    ("Play services", "com.google.android.gms"),
]


def adb(*args):
    cmd = ["adb"] + (["-s", os.environ["ANDROID_SERIAL"]] if os.environ.get("ANDROID_SERIAL") else []) + list(args)
    return subprocess.run(cmd, check=True, capture_output=True, text=True).stdout


def uid_of(package):
    out = adb("shell", "pm", "list", "packages", "-U", package)
    for line in out.splitlines():
        m = re.match(r"package:(\S+) uid:(\d+)", line)
        if m and m.group(1) == package:
            return int(m.group(2))
    return None


def uid_label(uid):
    """batterystats names app uids u0aNNN (uid 10000 + NNN for user 0)."""
    return f"u0a{uid - 10000}" if 10000 <= uid < 20000 else str(uid)


def duration_hours(text):
    total = 0.0
    for value, unit in re.findall(r"(\d+)(h|ms|m|s)\b", text):
        total += int(value) * {"h": 3600, "m": 60, "s": 1, "ms": 0.001}[unit]
    return total / 3600


def parse(dump, label):
    """Returns the app's summary line and its all-states component line, or None."""
    lines = dump.splitlines()
    for i, line in enumerate(lines):
        if re.match(rf"\s+UID {re.escape(label)}: ", line):
            return line.strip(), lines[i + 1].strip() if i + 1 < len(lines) else ""
    return None


def components(line):
    return {k: float(v) for k, v in re.findall(r"([a-z_:]+)=([\d.]+)", line)}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--reset", action="store_true")
    ap.add_argument("--file")
    args = ap.parse_args()
    if args.reset:
        adb("shell", "dumpsys", "batterystats", "--reset")
        print("Battery counters reset. Use the phone on battery, then run this again without --reset.")
        return
    dump = open(args.file).read() if args.file else adb("shell", "dumpsys", "batterystats", "--charged")

    m = re.search(r"Time on battery: (.+?) \(", dump)
    on_battery = duration_hours(m.group(1)) if m else 0
    m = re.search(r"Time on battery screen off: (.+?) \(", dump)
    screen_off = duration_hours(m.group(1)) if m else 0
    m = re.search(r"Capacity: (\d+), Computed drain: ([\d.]+)", dump)
    print(f"On battery {on_battery:.1f} h (screen off {screen_off:.1f} h)"
          + (f", battery {m.group(1)} mAh, drained {m.group(2)} mAh" if m else ""))
    print()
    header = f"{'app':22} {'total':>7} {'screen':>7} {'cpu fg':>7} {'cpu svc':>7} {'cpu bg':>7} {'cached':>7} " \
             f"{'wake':>6} {'radio':>6} {'bg/h':>6}"
    print(header)
    print("-" * len(header))
    for name, package in APPS:
        uid = None if args.file else uid_of(package)
        if uid is None and not args.file:
            continue
        found = parse(dump, uid_label(uid)) if uid else None
        if not found:
            print(f"{name:22} {'no use recorded':>7}")
            continue
        summary, detail = found
        total = float(re.search(r": ([\d.]+)", summary).group(1))
        c = components(detail)
        radio = c.get("wifi", 0) + c.get("mobile_radio", 0)
        background = total - c.get("screen", 0) - c.get("cpu:fg", 0) - c.get("camera:fg", 0)
        per_hour = background / on_battery if on_battery else 0
        print(f"{name:22} {total:7.1f} {c.get('screen', 0):7.1f} {c.get('cpu:fg', 0):7.1f} "
              f"{c.get('cpu:fgs', 0):7.1f} {c.get('cpu:bg', 0):7.1f} {c.get('cpu:cached', 0):7.1f} "
              f"{c.get('wakelock', 0):6.2f} {radio:6.2f} {per_hour:6.2f}")
        times = dict(re.findall(r"(fg|bg|fgs|cached): [\d.]+ \(([^)]+)\)", summary))
        if times:
            print(" " * 23 + "  ".join(f"{k} {duration_hours(v) * 60:.0f} min" for k, v in times.items()))
    print()
    print("mAh. screen: display lit while the app was on top. cpu svc: our foreground service (background")
    print("connection). bg/h: everything except screen and foreground use, per hour on battery.")


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as e:
        sys.exit(f"adb failed: {e.stderr.strip() or e}")
