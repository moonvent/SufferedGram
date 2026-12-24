#!/usr/bin/env python3
"""Cold starts of the installed app, taken apart from system traces: main-thread frames and image work.

Needs `pip install perfetto` (use a venv) and an unlocked screen. Works on the emulator with the demo account too.
All numbers cover the first two seconds after the process starts. Prints medians and keeps the last trace.

  tools/measure_start.py SERIAL OUT_DIR [--starts 8]
"""
import argparse
import re
import statistics
import subprocess
import time
from pathlib import Path

from perfetto.trace_processor import TraceProcessor

PACKAGE = "com.murbenchik.sufferedgram"
TRACE = "/data/misc/perfetto-traces/start.pftrace"
CONFIG = f"""buffers {{ size_kb: 65536 fill_policy: RING_BUFFER }}
data_sources {{ config {{ name: "linux.ftrace" ftrace_config {{
  ftrace_events: "sched/sched_switch" ftrace_events: "task/task_newtask" ftrace_events: "task/task_rename"
  atrace_categories: "view" atrace_categories: "gfx" atrace_categories: "am"
  atrace_categories: "dalvik" atrace_apps: "{PACKAGE}" }} }} }}
data_sources {{ config {{ name: "linux.process_stats" process_stats_config {{ scan_all_processes_on_start: true proc_stats_poll_ms: 500 }} }} }}
duration_ms: 5000
"""
parser = argparse.ArgumentParser()
parser.add_argument("serial")
parser.add_argument("out", type=Path)
parser.add_argument("--starts", type=int, default=8)
args = parser.parse_args()
args.out.mkdir(parents=True, exist_ok=True)


def sh(command):
    return subprocess.run(["adb", "-s", args.serial, "shell", command], capture_output=True, text=True, timeout=60).stdout


runs = []
for number in range(args.starts):
    sh(f"input keyevent HOME; am force-stop {PACKAGE}; sleep 1")
    recorder = subprocess.Popen(["adb", "-s", args.serial, "shell", "perfetto", "--txt", "-c", "-", "-o", TRACE],
                                stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    recorder.stdin.write(CONFIG.encode())
    recorder.stdin.close()
    time.sleep(1)
    total = re.search(r"TotalTime: (\d+)", sh(f"am start -W -n {PACKAGE}/dev.tgclient.MainActivity"))
    recorder.wait(timeout=60)
    local = args.out / "start.pftrace"
    subprocess.run(["adb", "-s", args.serial, "pull", TRACE, str(local)], capture_output=True, check=True)
    trace = TraceProcessor(trace=str(local))
    slices = list(trace.query(f"""select s.name as name, s.ts as ts, s.dur / 1e6 as ms, t.is_main_thread as main
        from slice s join thread_track k on s.track_id = k.id join thread t using (utid) join process p using (upid)
        where p.name = '{PACKAGE}' and s.dur > 0 order by s.ts"""))
    trace.close()
    if not total or not slices:
        raise SystemExit("The app did not start. Is the screen unlocked?")
    begin = slices[0].ts
    slices = [s for s in slices if s.ts < begin + 2_000_000_000]
    frames = sorted((s.ms for s in slices if s.main and s.name.startswith("Choreographer#doFrame ")), reverse=True)
    listed = [(s.ts - begin) / 1e6 for s in slices if s.name == "tg:ChatList.firstDraw"]
    decodes = [s.ms for s in slices if s.name in ("ImageDecoder_nDecodeBitmap", "decodeBitmap")]
    uploads = [s.ms for s in slices if s.name == "uploadHardwareBitmap"]
    runs.append({
        "first frame, ms": int(total[1]),
        "chat list drawn, ms": listed[0] if listed else float("nan"),
        "longest main-thread frame, ms": frames[0],
        "second longest, ms": frames[1],
        "all main-thread frames, ms": sum(frames),
        "images decoded": len(decodes),
        "decoding, ms": sum(decodes),
        "bitmaps sent to the GPU": len(uploads),
        "uploading, ms": sum(uploads),
    })
for key in runs[0]:
    values = [run[key] for run in runs]
    print(f"{key:32} median {statistics.median(values):7.1f}   {min(values):.1f}–{max(values):.1f}")
