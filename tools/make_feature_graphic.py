#!/usr/bin/env python3
"""Build the 1024x500 Google Play feature graphic.

Usage: tools/make_feature_graphic.py <play icon 512.png> <phone screenshot.png> <out.png>
The icon goes on the left with the app name and tagline; the screenshot sits in a phone frame on
the right.
"""
import sys

from PIL import Image, ImageDraw, ImageFont

W, H = 1024, 500
FONTS = "/usr/share/fonts/rsms-inter-fonts/"
TOP, BOTTOM = (14, 63, 56), (23, 105, 93)
MINT = (200, 233, 224)


def rounded(img, radius):
    mask = Image.new("L", img.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, *img.size), radius, fill=255)
    out = img.convert("RGBA")
    out.putalpha(mask)
    return out


def main(icon_path, shot_path, out_path):
    canvas = Image.new("RGB", (W, H))
    draw = ImageDraw.Draw(canvas)
    for y in range(H):
        t = y / (H - 1)
        draw.line([(0, y), (W, y)], fill=tuple(round(a + (b - a) * t) for a, b in zip(TOP, BOTTOM)))

    icon = rounded(Image.open(icon_path).resize((150, 150), Image.LANCZOS), 34)
    canvas.paste(icon, (64, 92), icon)
    title = ImageFont.truetype(FONTS + "InterDisplay-Bold.ttf", 66)
    tagline = ImageFont.truetype(FONTS + "InterDisplay-Regular.ttf", 28)
    draw.text((62, 268), "SufferedGram", font=title, fill="white")
    draw.text((64, 352), "Fast, private client for Telegram", font=tagline, fill=MINT)
    draw.text((64, 392), "Unofficial · open source", font=tagline, fill=MINT)

    # The whole phone fits inside the banner; the screen's corners follow the frame's.
    screen_h, bezel, radius = 428, 9, 34
    shot = Image.open(shot_path).convert("RGB")
    shot = shot.resize((round(shot.width * screen_h / shot.height), screen_h), Image.LANCZOS)
    frame = Image.new("RGBA", (shot.width + 2 * bezel, screen_h + 2 * bezel), (0, 0, 0, 0))
    ImageDraw.Draw(frame).rounded_rectangle((0, 0, frame.width - 1, frame.height - 1), radius + bezel, fill=(20, 24, 23))
    screen = rounded(shot, radius)
    frame.paste(screen, (bezel, bezel), screen)
    x, y = W - frame.width - 110, (H - frame.height) // 2
    shadow = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((x + 6, y + 10, x + frame.width + 6, y + frame.height + 10), radius + bezel,
                                             fill=(0, 0, 0, 80))
    canvas.paste(shadow, (0, 0), shadow)
    canvas.paste(frame, (x, y), frame)
    canvas.save(out_path)


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
