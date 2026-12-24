#!/usr/bin/env python3
"""Compare this app with the official client on a phone: the same gestures, numbers from system traces.

Needs `pip install perfetto` (use a venv) and an unlocked phone with both apps signed in to the same account.
The feed that is scrolled and opened is Saved Messages, so nobody's messages are marked read. Rounds alternate the
order of the apps. Prints a table and writes the raw values as JSON.

  tools/compare_clients.py SERIAL OUT_DIR [--rounds 3] [--starts 10] [--only this|official]
"""
import argparse
import json
import re
import statistics
import subprocess
import time
from pathlib import Path

from perfetto.trace_processor import TraceProcessor

# Component, a point inside the Saved Messages row, a tap that selects the list of all chats.
APPS = {
    "this": ("com.murbenchik.sufferedgram", "com.murbenchik.sufferedgram/dev.tgclient.MainActivity", (540, 335), (110, 2510)),
    "official": ("org.telegram.messenger", "org.telegram.messenger/.DefaultIcon", (540, 650), None),
}
TRACE = "/data/misc/perfetto-traces/compare.pftrace"
CONFIG = """buffers { size_kb: 131072 fill_policy: RING_BUFFER }
data_sources { config { name: "linux.ftrace" ftrace_config {
  ftrace_events: "sched/sched_switch" atrace_categories: "view" atrace_categories: "gfx" atrace_categories: "am" } } }
data_sources { config { name: "linux.process_stats" process_stats_config { scan_all_processes_on_start: true } } }
data_sources { config { name: "android.surfaceflinger.frametimeline" } }
duration_ms: %d
"""
parser = argparse.ArgumentParser()
parser.add_argument("serial")
parser.add_argument("out", type=Path)
parser.add_argument("--rounds", type=int, default=3)
parser.add_argument("--starts", type=int, default=10)
parser.add_argument("--only", choices=APPS)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)


def sh(command):
    return subprocess.run(["adb", "-s", args.serial, "shell", command], capture_output=True, text=True, timeout=60).stdout


def flings(up, count):
    start, end = (1900, 800) if up else (800, 1900)
    return f"input swipe 540 {start} 540 {end} 90; sleep 0.45; " * count


def traced(name, seconds, action):
    """Runs a shell action on the phone during a trace and returns the opened trace."""
    recorder = subprocess.Popen(["adb", "-s", args.serial, "shell", "perfetto", "--txt", "-c", "-", "-o", TRACE],
                                stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    recorder.stdin.write((CONFIG % (seconds * 1000)).encode())
    recorder.stdin.close()
    time.sleep(1)
    sh(action)
    recorder.wait(timeout=60)
    local = args.out / f"{name}.pftrace"
    subprocess.run(["adb", "-s", args.serial, "pull", TRACE, str(local)], capture_output=True, check=True)
    return TraceProcessor(trace=str(local))


def percentile(values, share):
    ordered = sorted(values)
    return ordered[min(len(ordered) - 1, int(len(ordered) * share))] if ordered else float("nan")


def frames(trace, package):
    """CPU time of each frame (start of doFrame to the end of its draw on RenderThread), lateness and frame rate."""
    rows = list(trace.query(f"""
        select a.ts, a.dur, a.jank_type as jank, e.dur as budget, a.ts + a.dur - e.ts - e.dur as late,
               cast(a.name as int) as vsync
        from actual_frame_timeline_slice a join expected_frame_timeline_slice e using (upid, surface_frame_token)
        join process p using (upid) where p.name = '{package}' and a.dur > 0 group by a.surface_frame_token"""))
    drawn = {}
    for row in trace.query(f"""
        select s.name as name, s.ts as ts, s.ts + s.dur as finish from slice s join thread_track tt on s.track_id = tt.id
        join thread t using (utid) join process p using (upid) where p.name = '{package}' and s.dur > 0 and
        (s.name glob 'Choreographer#doFrame [0-9]*' or s.name glob 'DrawFrame*[0-9]*')"""):
        token = re.findall(r"\d+", row.name)[-1]
        begin, finish = drawn.get(token, (row.ts, row.finish))
        drawn[token] = min(begin, row.ts), max(finish, row.finish)
    cpu = [(finish - begin) / 1e6 for token, (begin, finish) in drawn.items() if token in {str(r.vsync) for r in rows}]
    return {
        "cpu": cpu,
        "late": [r.late / 1e6 for r in rows],
        "app_jank": sum("App Deadline Missed" in r.jank for r in rows),
        "frames": len(rows),
        "budget": statistics.median([r.budget / 1e6 for r in rows]) if rows else float("nan"),
        "stamps": [r.ts for r in rows],
    }


def cpu_ms(trace, package):
    row = next(iter(trace.query(f"""select sum(sc.dur) / 1e6 as total from sched sc join thread using (utid)
        join process p using (upid) where p.name = '{package}'""")))
    return row.total or 0.0


def memory(package):
    dump = sh(f"dumpsys meminfo {package}")
    pick = lambda label: int(re.search(label + r":\s+(\d+)", dump)[1]) / 1024
    return {"pss": pick("TOTAL PSS"), "java": pick("Java Heap"), "native": pick("Native Heap"), "graphics": pick("Graphics")}


def resident(package):
    """Resident and swapped memory. Works for a process the system has frozen, unlike dumpsys meminfo."""
    status = sh(f"cat /proc/$(pidof {package})/status")
    pick = lambda label: int((re.search(label + r":\s+(\d+)", status) or [0, 0])[1]) / 1024
    return {"rss": pick("VmRSS"), "swap": pick("VmSwap")}


def launch(app):
    package, component, _, all_chats = APPS[app]
    sh(f"am start -n {component}")
    time.sleep(2.5)
    if all_chats:
        sh(f"input tap {all_chats[0]} {all_chats[1]}")
        time.sleep(1)


def one_round(app, number, results):
    package, component, saved, _ = APPS[app]
    out = results[app]
    sh(f"am force-stop {package}; sleep 1")
    launch(app)
    time.sleep(3)
    trace = traced(f"{app}_list_{number}", 9, flings(True, 5) + flings(False, 6))
    out["list"].append(frames(trace, package))
    out["list_cpu"].append(cpu_ms(trace, package))
    trace.close()
    sh("sleep 1")
    # Opening a chat: from the tap to the end of the last frame of the burst that follows it.
    for attempt in range(3):
        trace = traced(f"{app}_open_{number}_{attempt}", 4, f"input tap {saved[0]} {saved[1]}; sleep 2")
        values = frames(trace, package)
        stamps = sorted(values["stamps"])
        burst = [s for s, following in zip(stamps, stamps[1:]) if following - s > 150_000_000]
        end = burst[0] if burst else stamps[-1]
        out["open"].append((end - stamps[0]) / 1e6)
        out["open_worst"].append(max(values["cpu"]))
        trace.close()
        if attempt < 2:
            sh("input keyevent BACK; sleep 1")
    trace = traced(f"{app}_feed_{number}", 12, flings(False, 8) + flings(True, 8))
    out["feed"].append(frames(trace, package))
    out["feed_cpu"].append(cpu_ms(trace, package))
    trace.close()
    out["memory"].append(memory(package))
    sh("input keyevent BACK; sleep 1; input keyevent HOME; sleep 20")
    out["memory_background"].append(resident(package))
    trace = traced(f"{app}_idle_{number}", 20, "sleep 18")
    out["idle_cpu"].append(cpu_ms(trace, package) / 20)
    trace.close()
    (args.out / "results.json").write_text(json.dumps(results))


def starts(chosen, results):
    for number in range(args.starts):
        for app in chosen if number % 2 else chosen[::-1]:
            package, component, *_ = APPS[app]
            text = sh(f"input keyevent HOME; am force-stop {package}; sleep 1.5; am start -W -n {component}; sleep 2.5")
            found = re.search(r"TotalTime: (\d+)", text)
            if found:
                results[app]["start"].append(int(found[1]))


chosen = [args.only] if args.only else list(APPS)
kinds = "start list list_cpu open open_worst feed feed_cpu memory memory_background idle_cpu".split()
results = {app: {kind: [] for kind in kinds} for app in chosen}
starts(chosen, results)
for number in range(args.rounds):
    for app in chosen if number % 2 else chosen[::-1]:
        one_round(app, number, results)

table = {}
for app, out in results.items():
    column = table[app] = {}
    column["cold start, first frame, median ms"] = statistics.median(out["start"])
    column["cold start, min-max ms"] = f"{min(out['start'])}-{max(out['start'])}"
    for kind in ("list", "feed"):
        cpu = [v for run in out[kind] for v in run["cpu"]]
        late = [v for run in out[kind] for v in run["late"]]
        total = sum(run["frames"] for run in out[kind])
        column[f"{kind}: frames, budget ms"] = f"{total}, {out[kind][0]['budget']:.1f}"
        for share in (0.5, 0.9, 0.99):
            column[f"{kind}: frame CPU P{share * 100:.0f} ms"] = percentile(cpu, share)
        column[f"{kind}: frames late >1 ms, %"] = 100 * sum(v > 1 for v in late) / max(1, total)
        column[f"{kind}: app missed deadline, %"] = 100 * sum(run["app_jank"] for run in out[kind]) / max(1, total)
        column[f"{kind}: process CPU ms"] = statistics.median(out[f"{kind}_cpu"])
    column["open chat: until frames settle, median ms"] = statistics.median(out["open"])
    column["open chat: worst frame, median ms"] = statistics.median(out["open_worst"])
    for kind in ("memory", "memory_background"):
        for part in out[kind][0]:
            column[f"{kind}: {part} MB"] = statistics.median(run[part] for run in out[kind])
    column["idle in background: CPU ms per s"] = statistics.median(out["idle_cpu"])
show = lambda value: f"{value:.1f}" if isinstance(value, float) else str(value)
print(f"{'':46}" + "".join(f"{app:>16}" for app in table))
for name in table[chosen[0]]:
    print(f"{name:46}" + "".join(f"{show(table[app][name]):>16}" for app in table))
