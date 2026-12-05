#!/usr/bin/env python3
"""Compose Play Store screenshots from the current Nightjar 7.0 stills.

Input: docs/assets/readme/*.webp (720x1496 portrait phone, 1600x900 landscape
handheld/stream). Output: fastlane phoneScreenshots (1080x1920 portrait and
1920x1080 landscape; Play rejects sides over 2:1) plus refreshed 1920x1080
Control Center and touch-controls screenshots for 7-inch tablets (which
play_upload.py also reuses for 10-inch tablets).
Needs Pillow and the Inter font, static or variable (set INTER_DIR if it is not
in a system path). Flat Nightjar night background, ink text and an amber bar.
"""
import os
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "docs/assets/readme"
IMAGES = ROOT / "fastlane/metadata/android/en-US/images"
OUT = IMAGES / "phoneScreenshots"

# Nightjar brand: night #14161F, moon amber #F2A93B, ink #F4EFE6; the subline is
# the app's night on-surface-variant.
BG = (20, 22, 31)
MOON = (242, 169, 59)
TEXT = (244, 239, 230)
SUB = (193, 196, 210)

# (file, source, crop box or None, headline, subline). Portrait phone screens
# sit as a centred framed phone below the caption; landscape screens fill the
# card width below the caption.
SHOTS = [
    ("1_home.png", "phone-home.webp", None,
     "All your PC games", "One library, tuned for your screen"),
    ("2_game.png", "phone-game.webp", None,
     "Every game, one page", "Resume, settings and controls in one tap"),
    ("3_control_center.png", "control-center.webp", None,
     "Tune while you play", "Live bitrate, picture, audio and PC controls"),
    ("4_handheld.png", "handheld-home.webp", None,
     "Made for handhelds", "Controller-first Home with on-screen button hints"),
    ("5_controls.png", "stream-controls.webp", None,
     "Sculpted touch controls", "Custom layouts, FPS touch zones and PC keyboard"),
    ("6_stats.png", "stream-stats.webp", None,
     "Built for low latency", "Real VRR, Frame Warp 2 and live stream stats"),
    ("7_themes.png", "handheld-light.webp", None,
     "Dark, light or OLED black", "Follows your cover art and system theme"),
]

# Full-bleed 1920x1080 16:9 additions for 7-inch and 10-inch tablet listings
# (replaces the old 5_pcs.png that showed a stale host version badge).
TABLET_EXTRAS = [
    ("5_control_center.png", "control-center.webp"),
    ("6_stream_controls.png", "stream-controls.webp"),
]


def font(weight, size):
    names = {"bold": ["InterDisplay-Bold.otf", "Inter-Bold.otf"],
             "regular": ["InterDisplay-Regular.otf", "Inter-Regular.otf"]}[weight]
    dirs = [os.environ.get("INTER_DIR", ""), "/usr/share/fonts/opentype/inter",
            "C:/Windows/Fonts", str(Path.home() / "AppData/Local/Microsoft/Windows/Fonts")]
    for d in dirs:
        for n in names:
            p = Path(d) / n
            if d and p.exists():
                return ImageFont.truetype(str(p), size)
    # Inter 4 variable font: display optical size at the static files' weight.
    for d in dirs:
        for n in ["InterVariable.ttf", "Inter-Variable.ttf"]:
            p = Path(d) / n
            if d and p.exists():
                f = ImageFont.truetype(str(p), size)
                axes = {a["name"]: a for a in f.get_variation_axes()}
                f.set_variation_by_axes([axes[b"Optical size"]["maximum"] if name == b"Optical size" else
                                         (700 if weight == "bold" else 400) for name in axes])
                return f
    sys.exit("Inter font not found; set INTER_DIR")


def background(w, h):
    return Image.new("RGB", (w, h), BG)


def rounded(im, radius):
    mask = Image.new("L", im.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, im.width - 1, im.height - 1), radius, fill=255)
    out = Image.new("RGBA", im.size)
    out.paste(im, (0, 0), mask)
    return out


def place(canvas, shot, x, y, radius):
    shadow = Image.new("RGBA", (shot.width + 80, shot.height + 80), (0, 0, 0, 0))
    ImageDraw.Draw(shadow).rounded_rectangle((40, 50, shot.width + 40, shot.height + 50), radius, fill=(0, 0, 0, 150))
    canvas.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(24)), (x - 40, y - 40))
    framed = rounded(shot, radius)
    border = Image.new("RGBA", shot.size, (0, 0, 0, 0))
    ImageDraw.Draw(border).rounded_rectangle((0, 0, shot.width - 1, shot.height - 1), radius,
                                            outline=(255, 255, 255, 40), width=3)
    canvas.alpha_composite(framed, (x, y))
    canvas.alpha_composite(border, (x, y))


def wrap(d, text, f, max_w):
    lines, line = [], ""
    for word in text.split():
        trial = (line + " " + word).strip()
        if line and d.textlength(trial, font=f) > max_w:
            lines.append(line)
            line = word
        else:
            line = trial
    return lines + [line]


def caption(canvas, head, sub, top, size_head, size_sub):
    """Draw headline, amber bar and subline centred; return the y below them."""
    d = ImageDraw.Draw(canvas)
    fh, fs = font("bold", size_head), font("regular", size_sub)
    w = canvas.width
    y = top
    for line in wrap(d, head, fh, w * 0.88):
        d.text(((w - d.textlength(line, font=fh)) / 2, y), line, font=fh, fill=TEXT)
        y += int(size_head * 1.12)
    bar_y = y + int(size_head * 0.34)
    d.rounded_rectangle((w / 2 - 40, bar_y, w / 2 + 40, bar_y + 10), 5, fill=MOON)
    y = bar_y + 10 + int(size_sub * 0.55)
    for line in wrap(d, sub, fs, w * 0.86):
        d.text(((w - d.textlength(line, font=fs)) / 2, y), line, font=fs, fill=SUB)
        y += int(size_sub * 1.25)
    return y


def fit(shot, max_w, max_h):
    scale = min(max_w / shot.width, max_h / shot.height)
    return shot.convert("RGB").resize((round(shot.width * scale), round(shot.height * scale)), Image.LANCZOS)


def portrait(src, head, sub):
    W, H = 1080, 1920
    canvas = background(W, H).convert("RGBA")
    top = caption(canvas, head, sub, 88, 92, 48) + 48
    shot = fit(src, W - 200, H - top - 56)
    place(canvas, shot, (W - shot.width) // 2, top, 44)
    return canvas


def landscape(src, head, sub):
    W, H = 1920, 1080
    canvas = background(W, H).convert("RGBA")
    below = caption(canvas, head, sub, 44, 70, 40)
    top = below + 32
    shot = fit(src, W - 200, H - top - 44)
    place(canvas, shot, (W - shot.width) // 2, top, 32)
    return canvas


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.glob("*.png"):
        old.unlink()
    for name, src_name, box, head, sub in SHOTS:
        src = Image.open(SRC / src_name)
        if box:
            src = src.crop(box)
        out = landscape(src, head, sub) if src.width > src.height * 1.3 else portrait(src, head, sub)
        out.convert("RGB").save(OUT / name, optimize=True)
        print(name, out.size)

    for folder in ("sevenInchScreenshots",):
        target = IMAGES / folder
        stale = target / "5_pcs.png"
        if stale.exists():
            stale.unlink()
        for name, src_name in TABLET_EXTRAS:
            im = Image.open(SRC / src_name).convert("RGB").resize((1920, 1080), Image.LANCZOS)
            im.save(target / name, optimize=True)
            print(f"{folder}/{name}", im.size)


if __name__ == "__main__":
    main()
