#!/usr/bin/env python3
"""Drive the app on an emulator by its visible texts, for checks of the demo account.

Usage: tools/ui.py [-s SERIAL] STEP...
  tap:TEXT     tap the first element whose text or description is TEXT, scrolling down to find it
               (~TEXT: contains it, TEXT@last: the last match instead of the first)
  hold:TEXT    the same with a long press
  type:TEXT    type into the focused field
  key:NAME     back, enter, del ...
  shot:FILE    save a screenshot (PNG)
  wait:SECONDS
  scroll:up|down
  texts        print everything visible
The serial defaults to emulator-5554, so the user's phone is never touched by accident.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

args = sys.argv[1:]
serial = "emulator-5554"
if args[:1] == ["-s"]:
    serial, args = args[1], args[2:]


def adb(*command, binary=False):
    done = subprocess.run(["adb", "-s", serial, *command], capture_output=True, timeout=40)
    return done.stdout if binary else done.stdout.decode(errors="replace")


def nodes():
    for _ in range(4):
        adb("shell", "uiautomator dump /sdcard/ui.xml")
        text = adb("shell", "cat /sdcard/ui.xml")
        if text.startswith("<?xml"):
            break
    for node in ET.fromstring(text).iter("node"):
        box = list(map(int, re.findall(r"\d+", node.get("bounds"))))
        labels = [node.get("text"), node.get("content-desc")]
        yield [label for label in labels if label], box


def scroll(down=True):
    start, end = (1300, 700) if down else (700, 1300)
    adb("shell", f"input swipe 540 {start} 540 {end} 350")
    time.sleep(0.6)


def find(text):
    last, text = text.endswith("@last"), text.removesuffix("@last")
    seen = None
    for _ in range(14):
        current = list(nodes())
        if text.startswith("~"):
            matching = [box for labels, box in current if any(text[1:] in label for label in labels)]
        else:
            matching = [box for labels, box in current if text in labels]
        for box in reversed(matching) if last else matching:
            if box[3] > box[1]:
                return (box[0] + box[2]) // 2, (box[1] + box[3]) // 2
        shown = [labels for labels, _ in current]
        if shown == seen:
            break
        seen = shown
        scroll()
    sys.exit(f"not found: {text}; visible: {[l[0] for l in seen or [] if l]}")


for step in args:
    name, _, value = step.partition(":")
    if name in ("tap", "hold"):
        x, y = find(value)
        adb("shell", f"input swipe {x} {y} {x} {y} 700" if name == "hold" else f"input tap {x} {y}")
        time.sleep(0.7)
    elif name == "type":
        adb("shell", "input text '" + value.replace(" ", "%s") + "'")
        time.sleep(0.3)
    elif name == "key":
        adb("shell", "input keyevent KEYCODE_" + value.upper())
        time.sleep(0.6)
    elif name == "shot":
        open(value, "wb").write(adb("exec-out", "screencap", "-p", binary=True))
    elif name == "wait":
        time.sleep(float(value))
    elif name == "scroll":
        scroll(value != "up")
    elif name == "texts":
        print([label for labels, _ in nodes() for label in labels])
    else:
        sys.exit(f"unknown step: {step}")
