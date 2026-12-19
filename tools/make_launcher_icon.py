#!/usr/bin/env python3
"""Build the adaptive launcher icon layers from the artwork (a white figure on a green rounded square).

The green is keyed out to leave the figure, which becomes the foreground layer at every density
plus a one-colour monochrome layer for themed icons. The background is a vector gradient in res.
Also writes the 512 px Play Store icon (figure over the same gradient, full square).

Usage: tools/make_launcher_icon.py <artwork.png> <res dir> <play icon out.png> [preview.png]
"""
import sys

import numpy as np
from PIL import Image, ImageFilter

TOP = np.array([15, 106, 45], float)     # the artwork's green near the top edge
BOTTOM = np.array([1, 72, 28], float)    # and near the bottom edge
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}
SQUIRCLE_DP = 60  # the artwork's rounded square, in dp of the 108 dp layer: wing tips stay inside a round mask


def figure(path):
    rgb = np.asarray(Image.open(path).convert("RGB")).astype(float)
    h, w, _ = rgb.shape
    r, g, b = rgb[..., 0], rgb[..., 1], rgb[..., 2]
    green = g - np.maximum(r, b)
    # Green background and its shadows are strongly green; the white figure and its navy holes are not.
    alpha = np.clip((26 - green) / 18, 0, 1)
    # Ignore everything outside the green rounded square (black corners of the artwork).
    yy, xx = np.mgrid[0:h, 0:w]
    inset, radius = 0.045 * w, 0.17 * w
    cx = np.clip(xx, inset + radius, w - inset - radius)
    cy = np.clip(yy, inset + radius, h - inset - radius)
    inside = (xx - cx) ** 2 + (yy - cy) ** 2 <= radius ** 2
    inside &= (xx >= inset) & (xx < w - inset) & (yy >= inset) & (yy < h - inset)
    alpha = np.where(inside, alpha, 0)
    # Keep only solid shapes: remove specks the key let through.
    mask = Image.fromarray((alpha * 255).astype(np.uint8)).filter(ImageFilter.MedianFilter(5))
    alpha = np.asarray(mask).astype(float) / 255
    # Remove the green spill from soft edges.
    spill = np.maximum(r, b)
    g = np.where(alpha < 1, np.minimum(g, spill + 6), g)
    out = np.dstack([r, g, b, alpha * 255]).clip(0, 255).astype(np.uint8)
    return Image.fromarray(out, "RGBA")


def gradient(size):
    t = np.linspace(0, 1, size)[:, None, None]
    col = TOP * (1 - t) + BOTTOM * t
    img = np.broadcast_to(col, (size, size, 3)).astype(np.uint8)
    return Image.fromarray(np.ascontiguousarray(img), "RGB").convert("RGBA")


def shadow(fig):
    a = fig.getchannel("A").filter(ImageFilter.GaussianBlur(fig.width * 0.012))
    s = Image.new("RGBA", fig.size, (0, 30, 10, 0))
    s.putalpha(a.point(lambda v: int(v * 0.45)))
    canvas = Image.new("RGBA", fig.size, (0, 0, 0, 0))
    canvas.alpha_composite(s, (int(fig.width * 0.006), int(fig.width * 0.014)))
    canvas.alpha_composite(fig)
    return canvas


def layer(fig, px, share=SQUIRCLE_DP / 108):
    """The figure on a transparent px square; the artwork's rounded square takes share of it."""
    art = fig.width * (1 - 2 * 0.045)          # the rounded square's width in the artwork
    scale = px * share / art
    size = round(fig.width * scale)
    small = fig.resize((size, size), Image.LANCZOS)
    out = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    out.alpha_composite(small, ((px - size) // 2, (px - size) // 2))
    return out


def monochrome(fig):
    rgb = np.asarray(fig).astype(float)
    lum = rgb[..., :3].mean(axis=2)
    # The eyes, nose and mouth are dark: cut them out so the themed icon keeps the face.
    a = rgb[..., 3] * np.clip((lum - 75) / 25, 0, 1)
    out = np.zeros_like(rgb)
    out[..., :3] = 255
    out[..., 3] = a
    return Image.fromarray(out.astype(np.uint8), "RGBA")


def main():
    src, res, play = sys.argv[1:4]
    preview = sys.argv[4] if len(sys.argv) > 4 else None
    fig = figure(src)
    with_shadow = shadow(fig)
    mono = monochrome(fig)
    for name, k in DENSITIES.items():
        px = round(108 * k)
        layer(with_shadow, px).save(f"{res}/mipmap-{name}/ic_launcher_foreground.webp", lossless=True, quality=100)
        layer(mono, px).save(f"{res}/mipmap-{name}/ic_launcher_monochrome.webp", lossless=True, quality=100)
    # Play icon: a full square that Google rounds itself; keep the artwork's proportions.
    icon = gradient(512)
    icon.alpha_composite(layer(with_shadow, 512, share=0.94))
    icon.convert("RGB").save(play)
    if preview:
        sheet = Image.new("RGBA", (3 * 432 + 40, 452), (40, 40, 40, 255))
        full = gradient(432)
        full.alpha_composite(layer(with_shadow, 432))
        circle = Image.new("L", (432, 432), 0)
        from PIL import ImageDraw
        ImageDraw.Draw(circle).ellipse((72, 72, 360, 360), fill=255)
        masked = Image.new("RGBA", (432, 432), (40, 40, 40, 255))
        masked.paste(full, (0, 0), circle)
        themed = Image.new("RGBA", (432, 432), (40, 40, 40, 255))
        disc = Image.new("RGBA", (432, 432), (210, 230, 215, 255))
        tinted = layer(mono, 432)
        dark = Image.new("RGBA", (432, 432), (20, 60, 35, 255))
        dark.putalpha(tinted.getchannel("A"))
        disc.alpha_composite(dark)
        themed.paste(disc, (0, 0), circle)
        for i, im in enumerate((full, masked, themed)):
            sheet.alpha_composite(im, (10 + i * 442, 10))
        sheet.save(preview)


if __name__ == "__main__":
    main()
