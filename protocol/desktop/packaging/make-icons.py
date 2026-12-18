"""Makes the desktop packages' icons from the app's store icon.

    python make-icons.py

fastlane/metadata/android/en-US/images/icon.png (512 px, the moon and the nightjar on a square)
gets rounded corners, then becomes icons/<size>.png for the Linux packages (hicolor sizes),
icons/macos/<size>.png (Apple HIG 824/1024 continuous-curvature squircle with padding and drop
shadow, up to 1024 px for ic10 in Nightjar.icns), icons/nightjar.ico for nightjar.exe
(build.rs embeds it), the Windows installer, shortcuts and the uninstall entry, and
icons/wizard.png, the installer's side panel (the icon on its dark background). Needs Pillow.
The results are committed; run it again only when the store icon changes.
"""

import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter

HERE = Path(__file__).resolve().parent
SOURCE = HERE.parents[2] / "fastlane" / "metadata" / "android" / "en-US" / "images" / "icon.png"
OUT = HERE / "icons"
MACOS_OUT = OUT / "macos"
IOS_OUT = OUT / "ios"
PNG_SIZES = (16, 24, 32, 48, 64, 128, 256, 512)
MACOS_SIZES = (16, 32, 64, 128, 256, 512, 1024)
IOS_SIZES = (120, 152, 167, 180, 1024)
ICO_SIZES = (16, 20, 24, 32, 40, 48, 64, 128, 256)

# Apple macOS HIG icon grid: 824 x 824 continuous-curvature squircle centered on a 1024 x 1024
# canvas (100 px / ~9.8 % transparent padding on each side) with a subtle downward drop shadow.
MACOS_CANVAS = 1024
MACOS_BODY = 824
MACOS_SQUIRCLE_N = 5.0
MACOS_SHADOW_OFFSET_Y = 12
MACOS_SHADOW_BLUR = 14
MACOS_SHADOW_ALPHA = 0.30


def rounded(image: Image.Image) -> Image.Image:
    """The icon with corners of a fifth of its side, drawn four times larger for smooth edges."""
    size = image.width
    scale = 4
    mask = Image.new("L", (size * scale, size * scale), 0)
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, size * scale - 1, size * scale - 1), radius=size * scale // 5, fill=255
    )
    out = image.convert("RGBA")
    out.putalpha(mask.resize((size, size), Image.Resampling.LANCZOS))
    return out


def squircle_mask(size: int, exponent: float = MACOS_SQUIRCLE_N) -> Image.Image:
    """Continuous-curvature superellipse mask of side `size` with analytical subpixel AA."""
    half = size / 2.0
    data = bytearray(size * size)
    for y in range(size):
        dy = abs((y + 0.5) - half) / half
        dy_n = dy**exponent
        dy_grad = (exponent / half) * (dy ** (exponent - 1.0)) if dy > 0.0 else 0.0
        row = y * size
        for x in range(size):
            dx = abs((x + 0.5) - half) / half
            f = (dx**exponent) + dy_n
            if f <= 0.90:
                data[row + x] = 255
                continue
            if f >= 1.12:
                continue
            dx_grad = (exponent / half) * (dx ** (exponent - 1.0)) if dx > 0.0 else 0.0
            grad = math.hypot(dx_grad, dy_grad)
            dist = (1.0 - f) / grad if grad > 0.0 else 0.0
            coverage = max(0.0, min(1.0, dist + 0.5))
            data[row + x] = round(coverage * 255.0)
    return Image.frombytes("L", (size, size), bytes(data))


def macos_hig_icon(source: Image.Image) -> Image.Image:
    """1024 x 1024 macOS HIG icon: 824 px squircle centered with ~10 % padding and drop shadow."""
    pad = (MACOS_CANVAS - MACOS_BODY) // 2
    mask = squircle_mask(MACOS_BODY)

    body = source.convert("RGBA").resize((MACOS_BODY, MACOS_BODY), Image.Resampling.LANCZOS)
    # Subtle 1 px light inner rim keeps the dark icon edge crisp against a dark Dock.
    inner_mask = squircle_mask(MACOS_BODY - 2)
    rim_alpha = Image.new("L", (MACOS_BODY, MACOS_BODY), 0)
    rim_alpha.paste(inner_mask, (1, 1))
    rim_bytes = bytes(
        max(0, outer - inner) * 28 // 255
        for outer, inner in zip(mask.tobytes(), rim_alpha.tobytes())
    )
    rim = Image.new("RGBA", (MACOS_BODY, MACOS_BODY), (255, 255, 255, 0))
    rim.putalpha(Image.frombytes("L", (MACOS_BODY, MACOS_BODY), rim_bytes))
    body = Image.alpha_composite(body, rim)
    body.putalpha(mask)

    shadow_alpha = Image.new("L", (MACOS_CANVAS, MACOS_CANVAS), 0)
    shadow_alpha.paste(mask, (pad, pad + MACOS_SHADOW_OFFSET_Y))
    shadow_alpha = shadow_alpha.filter(ImageFilter.GaussianBlur(radius=MACOS_SHADOW_BLUR))
    shadow_alpha = shadow_alpha.point(lambda a: round(a * MACOS_SHADOW_ALPHA))
    canvas = Image.new("RGBA", (MACOS_CANVAS, MACOS_CANVAS), (0, 0, 0, 0))
    shadow = Image.new("RGBA", (MACOS_CANVAS, MACOS_CANVAS), (0, 0, 0, 0))
    shadow.putalpha(shadow_alpha)
    canvas = Image.alpha_composite(canvas, shadow)
    canvas.alpha_composite(body, (pad, pad))
    return canvas


def main() -> None:
    source = Image.open(SOURCE)
    icon = rounded(source)
    OUT.mkdir(exist_ok=True)
    for size in PNG_SIZES:
        icon.resize((size, size), Image.Resampling.LANCZOS).save(OUT / f"{size}.png", optimize=True)
    icon.save(OUT / "nightjar.ico", sizes=[(s, s) for s in ICO_SIZES])

    MACOS_OUT.mkdir(exist_ok=True)
    macos_master = macos_hig_icon(source)
    for size in MACOS_SIZES:
        img = (
            macos_master
            if size == MACOS_CANVAS
            else macos_master.resize((size, size), Image.Resampling.LANCZOS)
        )
        img.save(MACOS_OUT / f"{size}.png", optimize=True)

    # iOS App Icons must be full-bleed opaque RGB PNGs (iOS applies its own squircle mask and
    # rejects transparent alpha channels).
    IOS_OUT.mkdir(exist_ok=True)
    source_rgba = source.convert("RGBA")
    ios_bg = Image.new("RGBA", source_rgba.size, source_rgba.getpixel((0, 0)))
    ios_master = Image.alpha_composite(ios_bg, source_rgba).convert("RGB")
    for size in IOS_SIZES:
        ios_master.resize((size, size), Image.Resampling.LANCZOS).save(
            IOS_OUT / f"{size}.png", optimize=True
        )

    # Inno Setup's side panel is 164 x 314 at 100 %; twice that stays sharp at 200 %.
    panel = Image.new("RGBA", (328, 628), source_rgba.getpixel((0, 0)))
    mark = source_rgba.resize((256, 256), Image.Resampling.LANCZOS)
    panel.alpha_composite(mark, ((328 - 256) // 2, (628 - 256) // 2))
    panel.convert("RGB").save(OUT / "wizard.png", optimize=True)


if __name__ == "__main__":
    main()
