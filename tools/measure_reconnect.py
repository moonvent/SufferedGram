#!/usr/bin/env python3
"""Measure how fast the app reconnects when the network comes back: airplane mode on, a pause, airplane mode off.

Times are from the first network address of the phone to the first established connection of the app, read from the
phone's own socket list, so the screen may stay locked. The app must be running (its background connection is enough).
The official client is listed too, but Android freezes it in the background: its number counts only while it is open.

  tools/measure_reconnect.py SERIAL [--rounds 5] [--offline 8]
"""
import argparse
import re
import statistics
import subprocess

APPS = {"this": "com.murbenchik.sufferedgram", "official": "org.telegram.messenger"}
parser = argparse.ArgumentParser()
parser.add_argument("serial")
parser.add_argument("--rounds", type=int, default=5)
parser.add_argument("--offline", type=float, default=8)
args = parser.parse_args()


def sh(command):
    return subprocess.run(["adb", "-s", args.serial, "shell", command], capture_output=True, text=True, timeout=120).stdout


uids = {app: re.search(rf"package:{re.escape(name)} uid:(\d+)", sh(f"pm list packages -U {name}"))[1] for app, name in APPS.items()}
# One line per poll: time, network interfaces with an IPv4 address, uids with an established connection.
WATCH = (
    "for i in $(seq 1 150); do t=$EPOCHREALTIME; "
    "a=$(ip -4 -o addr show scope global 2>/dev/null | sed -E 's/^[0-9]+: ([^ ]+) .*/\\1/' | grep -v dummy | tr '\\n' ','); "
    "s=$(ss -tne 2>/dev/null | grep ESTAB | grep -oE 'uid:(" + "|".join(uids.values()) + ")' | sort -u | tr '\\n' ','); "
    "echo \"$t|$a|$s\"; done"
)
results = {app: [] for app in APPS}
try:
    for number in range(args.rounds):
        sh(f"cmd connectivity airplane-mode enable; sleep {args.offline}")
        text = sh("cmd connectivity airplane-mode disable; " + WATCH)
        rows = [line.split("|") for line in text.splitlines() if line.count("|") == 2]
        network = next((float(t) for t, interfaces, _ in rows if interfaces), None)
        if network is None:
            print(f"round {number + 1}: no network within {float(rows[-1][0]) - float(rows[0][0]):.0f} s")
            continue
        interface = next(i for _, i, _ in rows if i).strip(",")
        cells = []
        for app, uid in uids.items():
            moment = next((float(t) for t, _, s in rows if f"uid:{uid}" in s and float(t) >= network), None)
            if moment is not None:
                results[app].append((moment - network) * 1000)
            cells.append(f"{app} " + (f"{(moment - network) * 1000:.0f} ms" if moment else "none"))
        print(f"round {number + 1}: network after {network - float(rows[0][0]):.1f} s ({interface}), " + ", ".join(cells), flush=True)
finally:
    sh("cmd connectivity airplane-mode disable")
for app, values in results.items():
    if values:
        print(f"{app}: median {statistics.median(values):.0f} ms, {min(values):.0f}–{max(values):.0f}, n={len(values)}")
