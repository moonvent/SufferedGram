#!/usr/bin/env python3
"""Record and assemble the Google Play promo video from the offline demo account.

  tools/promo_video.py record <work dir>    drive the emulator (ANDROID_SERIAL) and record scenes
  tools/promo_video.py compose <work dir> <play icon 512.png> <out.mp4>

Record expects the app open in the demo account on the chat list, with the display at 1080x1920
(`adb shell wm size 1080x1920`) and Hide demo badge on. It sets the demo status bar itself.
Compose builds a 1920x1080 video: the phone recording on the right, a caption per scene on the
left, and a closing card.
"""
import html
import re
import subprocess
import sys
import time
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

FONTS = "/usr/share/fonts/rsms-inter-fonts/"
TOP, BOTTOM = (14, 63, 56), (23, 105, 93)
MINT = (200, 233, 224)
W, H = 1920, 1080
PACKAGE = "com.murbenchik.sufferedgram"
SCREEN_W, SCREEN_H, RADIUS, BEZEL = 540, 960, 44, 14
SCREEN_X, SCREEN_Y = 1180, (H - 960) // 2
FPS = 30
HOLD = 1.3  # seconds the last frame stays: screenrecord stops writing once the screen is still

SCENES = [
    ("chats", "Your chats, without the lag", "Opens in about a quarter of a second"),
    ("video", "Round videos, under control", "Skip, rewind, speed up or go full screen right from the bottom bar"),
    ("archive", "Nothing gets lost", "Deleted messages and every edit stay on your phone"),
    ("photos", "Channels that scroll smoothly",
     "Media always finishes loading and never lags (unless Telegram's servers lag 😁)"),
    ("search", "Boosted search", "Finds any part of a word, newest chats first, grouped by chat type"),
]
SLOGAN = [
    ("I suffered with the official client, so I built this one with AI and finally became happy.", 58, "white"),
    ("(I use it every day, and it's faster and better.)", 38, MINT),
    ("(And yes, if something doesn't work on your chinaphone 2001, I don't care: "
     "on my chinaphone 2020 everything works.)", 38, MINT),
]
EMOJI_FONT = "/usr/share/fonts/google-noto-emoji-fonts/NotoEmoji-Regular.ttf"


def adb(*args, check=True):
    return subprocess.run(["adb", *args], capture_output=True, text=True, check=check).stdout


def nodes():
    xml = adb("exec-out", "uiautomator", "dump", "/dev/tty")
    for match in re.finditer(r"<node [^>]*>", xml):
        node = match.group(0)
        label = html.unescape(re.search(r'text="([^"]*)"', node).group(1) or re.search(r'content-desc="([^"]*)"', node).group(1))
        x1, y1, x2, y2 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
        yield label, (x1 + x2) // 2, (y1 + y2) // 2


def find(label, exact=False):
    for text, x, y in nodes():
        if (text == label) if exact else (label in text):
            return x, y
    raise SystemExit(f"not on screen: {label}")


def tap(label, exact=False):
    x, y = find(label, exact)
    adb("shell", "input", "tap", str(x), str(y))


def swipe(x1, y1, x2, y2, ms):
    adb("shell", "input", "swipe", str(x1), str(y1), str(x2), str(y2), str(ms))


def back():
    adb("shell", "input", "keyevent", "BACK")


class Recording:
    def __init__(self, work, name):
        self.local = work / f"{name}.mp4"
        self.remote = f"/sdcard/promo_{name}.mp4"

    def __enter__(self):
        self.process = subprocess.Popen(["adb", "shell", "screenrecord", "--bit-rate", "16000000", self.remote])
        time.sleep(1.2)
        return self

    def __exit__(self, *exc):
        time.sleep(0.6)
        adb("shell", "pkill", "-INT", "screenrecord", check=False)
        self.process.wait(timeout=10)
        time.sleep(1.0)
        adb("pull", self.remote, str(self.local))
        adb("shell", "rm", self.remote)


def open_chat(name):
    """Open a chat at its latest message; a fresh demo opens chats at the first unread one."""
    tap(name)
    time.sleep(2.5)
    if any(text.startswith("Jump to latest") for text, _, _ in nodes()):
        tap("Jump to latest")
        time.sleep(2.0)


def to_chat_list():
    """Press Back until the chat list shows (a full-screen video may or may not still be open)."""
    for _ in range(4):
        time.sleep(1.2)
        if any(text == "Personal" for text, _, _ in nodes()):
            return
        back()
    raise SystemExit("could not get back to the chat list")


def demo_status_bar():
    demo = ["shell", "am", "broadcast", "-a", "com.android.systemui.demo", "-e", "command"]
    adb("shell", "settings", "put", "global", "sysui_demo_allowed", "1")
    adb(*demo, "enter")
    adb(*demo, "clock", "-e", "hhmm", "1800")
    adb(*demo, "battery", "-e", "level", "100", "-e", "plugged", "false")
    adb(*demo, "network", "-e", "mobile", "hide", "-e", "wifi", "show", "-e", "level", "4")
    adb(*demo, "notifications", "-e", "visible", "false")


def record(work):
    work.mkdir(parents=True, exist_ok=True)
    demo_status_bar()
    time.sleep(1)

    # Look targets up before recording: a dump takes about a second. The last "All chats" is the tab.
    home = {text: (x, y) for text, x, y in nodes()}

    def press(label):
        adb("shell", "input", "tap", *map(str, home[label]))

    # Cold start: the recording begins on the home screen with the app stopped.
    adb("shell", "input", "keyevent", "HOME")
    adb("shell", "am", "force-stop", PACKAGE)
    time.sleep(1.5)
    with Recording(work, "chats"):
        adb("shell", "am", "start", "-n", f"{PACKAGE}/dev.tgclient.MainActivity")
        time.sleep(1.6)
        swipe(540, 1450, 540, 700, 700)
        time.sleep(0.6)
        swipe(540, 700, 540, 1500, 600)
        time.sleep(0.6)
        press("Personal")
        time.sleep(1.2)
        press("Work")
        time.sleep(1.2)
        press("All chats")
        time.sleep(0.6)

    open_chat("Alex Vale")
    play = find("Play", exact=True)
    # A dump takes seconds while the note plays and the note lasts 6 s: find the bottom bar's
    # controls in a rehearsal, close the player, then record with the known positions.
    adb("shell", "input", "tap", *map(str, play))
    found = list(nodes())

    def bar(label):
        return max(((x, y) for text, x, y in found if text == label), key=lambda point: point[1])

    adb("shell", "input", "tap", *map(str, bar("Close player")))
    time.sleep(1.5)
    with Recording(work, "video"):
        time.sleep(0.3)
        adb("shell", "input", "tap", *map(str, play))
        time.sleep(1.0)
        x, y = bar("Forward 1 second")
        swipe(x, y, x, y, 1000)  # held: 2x
        time.sleep(0.4)
        x, y = bar("Back 1 second")
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(0.5)
        x, y = bar("Full screen")
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(1.8)
    to_chat_list()

    swipe(540, 1500, 540, 600, 400)
    time.sleep(1.5)
    open_chat("Studio Table")
    with Recording(work, "archive"):
        time.sleep(1.5)
        tap("Edited", exact=True)
        time.sleep(3.0)
    to_chat_list()

    open_chat("Light Studies")
    with Recording(work, "photos"):
        time.sleep(0.8)
        swipe(540, 600, 540, 1500, 1400)
        time.sleep(0.6)
        swipe(540, 600, 540, 1500, 1400)
        time.sleep(1.0)
    to_chat_list()
    swipe(540, 600, 540, 1500, 300)
    time.sleep(1.5)

    with Recording(work, "search"):
        time.sleep(0.6)
        press("Search")
        time.sleep(0.8)
        for char in "the":
            adb("shell", "input", "text", char)
            time.sleep(0.35)
        time.sleep(1.2)
        adb("shell", "input", "keyevent", "111")
        time.sleep(2.5)
    back()


def background():
    image = Image.new("RGB", (W, H))
    draw = ImageDraw.Draw(image)
    for y in range(H):
        t = y / (H - 1)
        draw.line([(0, y), (W, y)], fill=tuple(round(a + (b - a) * t) for a, b in zip(TOP, BOTTOM)))
    return image


def rounded(image, radius):
    mask = Image.new("L", image.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, *image.size), radius, fill=255)
    out = image.convert("RGBA")
    out.putalpha(mask)
    return out


def is_emoji(char):
    return ord(char) >= 0x1F000


def text_runs(text, font, emoji):
    """Split text into (segment, font) runs: Inter has no emoji, so those come from Noto Emoji."""
    runs = []
    for char in text:
        face = emoji if is_emoji(char) else font
        if runs and runs[-1][1] is face:
            runs[-1] = (runs[-1][0] + char, face)
        else:
            runs.append((char, face))
    return runs


def draw_wrapped(draw, x, y, text, font_file, size, fill, width, center=False):
    """Draw word-wrapped text from (x, y); x is the centre when center is set. Returns the bottom y."""
    font = ImageFont.truetype(FONTS + font_file, size)
    emoji = ImageFont.truetype(EMOJI_FONT, size)

    def measure(line):
        return sum(draw.textlength(segment, font=face) for segment, face in text_runs(line, font, emoji))

    lines, line = [], ""
    for word in text.split():
        candidate = f"{line} {word}".strip()
        if line and measure(candidate) > width:
            lines.append(line)
            line = word
        else:
            line = candidate
    lines.append(line)
    for line in lines:
        cursor = x - measure(line) / 2 if center else x
        for segment, face in text_runs(line, font, emoji):
            draw.text((cursor, y), segment, font=face, fill=fill)
            cursor += draw.textlength(segment, font=face)
        y += round(size * 1.28)
    return y


def caption_card(icon, title, subtitle):
    image = background()
    draw = ImageDraw.Draw(image)
    image.paste(icon, (150, 250), icon)
    draw.text((262, 262), "SufferedGram", font=ImageFont.truetype(FONTS + "InterDisplay-SemiBold.ttf", 40), fill=MINT)
    bottom = draw_wrapped(draw, 146, 410, title, "InterDisplay-Bold.ttf", 72, "white", 900)
    draw_wrapped(draw, 150, bottom + 22, subtitle, "InterDisplay-Regular.ttf", 40, MINT, 880)
    return image


def slogan_card():
    image = background()
    draw = ImageDraw.Draw(image)
    y = 250
    for index, (text, size, fill) in enumerate(SLOGAN):
        quoted = f"“{text}”" if index == 0 else text
        font = "InterDisplay-SemiBold.ttf" if index == 0 else "InterDisplay-Regular.ttf"
        y = draw_wrapped(draw, W // 2, y, quoted, font, size, fill, 1400, center=True) + 30
    draw_wrapped(draw, W // 2, y + 20, "— the developer", "InterDisplay-Regular.ttf", 32, MINT, 1400, center=True)
    return image


def phone_layer(base):
    """Everything above the recording: the caption card, bezel and rounded screen corners."""
    layer = base.convert("RGBA")
    draw = ImageDraw.Draw(layer)
    x, y = SCREEN_X, SCREEN_Y
    draw.rounded_rectangle((x - BEZEL + 8, y - BEZEL + 14, x + SCREEN_W + BEZEL + 8, y + SCREEN_H + BEZEL + 14),
                           RADIUS + BEZEL, fill=(8, 30, 27))
    draw.rounded_rectangle((x - BEZEL, y - BEZEL, x + SCREEN_W + BEZEL, y + SCREEN_H + BEZEL), RADIUS + BEZEL, fill=(20, 24, 23))
    hole = Image.new("L", (W, H), 255)
    ImageDraw.Draw(hole).rounded_rectangle((x, y, x + SCREEN_W, y + SCREEN_H), RADIUS, fill=0)
    alpha = Image.composite(layer.getchannel("A"), Image.new("L", (W, H), 0), hole)
    layer.putalpha(alpha)
    return layer


def end_card(icon_path):
    image = background()
    draw = ImageDraw.Draw(image)
    icon = rounded(Image.open(icon_path).resize((260, 260), Image.LANCZOS), 58)
    image.paste(icon, ((W - 260) // 2, 250), icon)
    for text, font, size, fill, y in [
        ("SufferedGram", "InterDisplay-Bold.ttf", 92, "white", 560),
        ("A fast, private client for Telegram", "InterDisplay-Regular.ttf", 42, MINT, 690),
        ("Unofficial · open source", "InterDisplay-Regular.ttf", 36, MINT, 755),
    ]:
        face = ImageFont.truetype(FONTS + font, size)
        width = draw.textlength(text, font=face)
        draw.text(((W - width) / 2, y), text, font=face, fill=fill)
    return image


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *args], check=True)


def compose(work, icon_path, out):
    small_icon = rounded(Image.open(icon_path).resize((88, 88), Image.LANCZOS), 20)
    parts = []
    for name, title, subtitle in SCENES:
        phone_layer(caption_card(small_icon, title, subtitle)).save(work / f"{name}_card.png")
        part = work / f"{name}_part.mp4"
        # Drop the first 0.4 s of each recording (screenrecord warm-up frames).
        # screenrecord writes frames only when the screen changes: restart the clock at the first
        # frame and hold the last one.
        ffmpeg("-f", "lavfi", "-i", f"color=c=black:s={W}x{H}:r={FPS}", "-ss", "0.4", "-i", str(work / f"{name}.mp4"),
               "-i", str(work / f"{name}_card.png"), "-filter_complex",
               f"[1:v]setpts=PTS-STARTPTS,fps={FPS},scale={SCREEN_W}:{SCREEN_H},tpad=stop_mode=clone:stop_duration={HOLD}[s];"
               f"[0:v][s]overlay={SCREEN_X}:{SCREEN_Y}:shortest=1[b];[b][2:v]overlay=0:0,format=yuv420p[v]",
               "-map", "[v]", "-r", str(FPS), "-c:v", "libx264", "-crf", "18", "-preset", "medium", str(part))
        parts.append(part)
    slogan_card().save(work / "slogan_card.png")
    slogan = work / "slogan_part.mp4"
    ffmpeg("-loop", "1", "-t", "7", "-i", str(work / "slogan_card.png"), "-vf", "format=yuv420p", "-r", str(FPS),
           "-c:v", "libx264", "-crf", "18", str(slogan))
    parts.append(slogan)
    end_card(icon_path).save(work / "end_card.png")
    end = work / "end_part.mp4"
    ffmpeg("-loop", "1", "-t", "3", "-i", str(work / "end_card.png"), "-vf", "format=yuv420p", "-r", str(FPS),
           "-c:v", "libx264", "-crf", "18", str(end))
    parts.append(end)

    # Cross-fade the parts into one video.
    durations = [float(subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "csv=p=0", str(p)],
                                      capture_output=True, text=True, check=True).stdout) for p in parts]
    fade = 0.4
    inputs = sum((["-i", str(p)] for p in parts), [])
    chain, offset, last = [], 0.0, "[0:v]"
    for index in range(1, len(parts)):
        offset += durations[index - 1] - fade
        label = f"[x{index}]"
        chain.append(f"{last}[{index}:v]xfade=transition=fade:duration={fade}:offset={offset:.3f}{label}")
        last = label
    ffmpeg(*inputs, "-filter_complex", ";".join(chain), "-map", last, "-r", str(FPS), "-c:v", "libx264",
           "-crf", "18", "-preset", "slow", "-pix_fmt", "yuv420p", "-movflags", "+faststart", str(out))


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "record":
        record(Path(sys.argv[2]))
    elif len(sys.argv) == 5 and sys.argv[1] == "compose":
        compose(Path(sys.argv[2]), sys.argv[3], sys.argv[4])
    else:
        sys.exit(__doc__)
