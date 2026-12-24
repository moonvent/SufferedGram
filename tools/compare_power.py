#!/usr/bin/env python3
"""Compare the energy and network use of this app and the official client, from Android's own per-app accounting.

Works over a USB cable: the battery service is told that the charger is off for the run, so batterystats counts, and
is put back at the end. Energy is the system's estimate (mAh), without the screen. Counters are read before and after,
nothing is reset. The unlocked phone must have both apps signed in to the same account; the feed is Saved Messages.

  tools/compare_power.py SERIAL active [--rounds 2]     cold start, then the same scrolling in each app in turn
  tools/compare_power.py SERIAL idle [--minutes 10]     both apps in the background at once with the screen off
"""
import argparse
import json
import re
import statistics
import subprocess
import time
from collections import defaultdict

# Component, a point inside the Saved Messages row, a tap that selects the list of all chats.
APPS = {
    "this": ("com.murbenchik.sufferedgram", "com.murbenchik.sufferedgram/dev.tgclient.MainActivity", (540, 335), (110, 2510)),
    "official": ("org.telegram.messenger", "org.telegram.messenger/.DefaultIcon", (540, 650), None),
}
parser = argparse.ArgumentParser()
parser.add_argument("serial")
parser.add_argument("mode", choices=("active", "idle"))
parser.add_argument("--rounds", type=int, default=2)
parser.add_argument("--minutes", type=float, default=10)
args = parser.parse_args()


def sh(command):
    return subprocess.run(["adb", "-s", args.serial, "shell", command], capture_output=True, text=True, timeout=180).stdout


def uid_of(package):
    return int(re.search(rf"package:{re.escape(package)} uid:(\d+)", sh(f"pm list packages -U {package}"))[1])


UIDS = {app: uid_of(values[0]) for app, values in APPS.items()}


def counters():
    """Per app: mAh by component, bytes and packets by network, CPU time."""
    text = sh("dumpsys batterystats --charged")
    checkin = sh("dumpsys batterystats --charged --checkin")
    result = {}
    for app, uid in UIDS.items():
        values = defaultdict(float)
        lines = text.splitlines()
        for index, line in enumerate(lines):
            if re.match(rf"\s+UID u0a{uid - 10_000}: ", line):
                for name, amount in re.findall(r"(?<![a-z_:])([a-z_]+)=([\d.]+(?:E-\d+)?)", lines[index + 1]):
                    values["mAh " + name] += float(amount)
                break
        network = re.search(rf"^\d+,{uid},l,nt,(.+)$", checkin, re.M)
        if network:
            numbers = [int(n) for n in network[1].split(",")[:8]]
            values["received KB"] = (numbers[0] + numbers[2]) / 1024
            values["sent KB"] = (numbers[1] + numbers[3]) / 1024
            values["packets"] = sum(numbers[4:8])
        cpu = re.search(rf"^\d+,{uid},l,cpu,(\d+),(\d+)", checkin, re.M)
        if cpu:
            values["CPU ms"] = int(cpu[1]) + int(cpu[2])
        held = re.search(rf"^\d+,{uid},l,awl,(\d+)", checkin, re.M)
        values["wakelock ms"] = int(held[1]) if held else 0
        values["wakeup alarms"] = sum(int(n) for n in re.findall(rf"^\d+,{uid},l,wua,.*,(\d+)$", checkin, re.M))
        result[app] = values
    return result


def difference(before, after):
    change = {name: after[name] - before[name] for name in after}
    change["mAh without screen"] = sum(v for name, v in change.items() if name.startswith("mAh ") and name != "mAh screen")
    return change


def flings(up, count):
    start, end = (1900, 800) if up else (800, 1900)
    return f"input swipe 540 {start} 540 {end} 90; sleep 0.45; " * count


def launch(app):
    package, component, _, all_chats = APPS[app]
    sh(f"am start -n {component}; sleep 3")
    if all_chats:
        sh(f"input tap {all_chats[0]} {all_chats[1]}; sleep 1")


def show(phases):
    for phase, apps in phases.items():
        print(phase)
        names = sorted({name for runs in apps.values() for run in runs for name, value in run.items() if value})
        for name in names:
            cells = [statistics.mean(run.get(name, 0) for run in apps[app]) for app in APPS]
            print(f"  {name:26}" + "".join(f"{value:>14.3f}" for value in cells))
    print(json.dumps(phases))


print(f"{'':28}" + "".join(f"{app:>14}" for app in APPS))
phases = defaultdict(lambda: defaultdict(list))
sh("dumpsys battery unplug; sleep 2")
try:
    if args.mode == "active":
        for number in range(args.rounds):
            for app in list(APPS)[:: 1 if number % 2 else -1]:
                package, _, saved, _ = APPS[app]
                sh(f"am force-stop {package}; sleep 1")
                first = counters()
                launch(app)
                sh("sleep 6")
                second = counters()
                sh(flings(True, 5) + flings(False, 6))
                sh(f"input tap {saved[0]} {saved[1]}; sleep 2")
                sh(flings(False, 20) + flings(True, 20))
                third = counters()
                phases["cold start, 10 s"][app].append(difference(first[app], second[app]))
                phases["scrolling the list and a feed"][app].append(difference(second[app], third[app]))
                sh("input keyevent BACK; sleep 1; input keyevent HOME; sleep 2")
    else:
        for app in APPS:
            launch(app)
            sh("input keyevent HOME; sleep 5")
        sh("input keyevent SLEEP; sleep 30")
        before = counters()
        time.sleep(args.minutes * 60)
        after = counters()
        for app in APPS:
            phases[f"{args.minutes:g} min in the background, screen off"][app].append(difference(before[app], after[app]))
finally:
    sh("dumpsys battery reset")
show(phases)
