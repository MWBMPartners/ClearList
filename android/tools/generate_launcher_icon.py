#!/usr/bin/env python3
"""Regenerate :app's adaptive launcher icon from the iOS app icon (the owner's artwork).

Usage: tools/generate_launcher_icon.py [path/to/Icon-1024.png] [preview.png]
Needs numpy and Pillow.

The iOS artwork is a bevelled gradient tile (cyan at the top to indigo at the bottom) on black, with the list card,
tick and sparkles on it. Android masks icons to its own shape, so:
- background (res/drawable/ic_launcher_background.xml): the tile's gradient as a vector, fitted to the artwork
  (one direction, three stops; mean error about 3/255 on the tile's plain areas);
- foreground (res/mipmap-*/ic_launcher_foreground.webp): the artwork itself inside the tile's bevel, fading into
  the background over the plain gradient, so the card, its shadow and the sparkles are the artwork's own pixels.
The card and sparkles sit within the 66 dp safe zone, so no launcher mask clips them.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent.parent
IOS_ICON = ROOT.parent / "ios/Clearlist/Assets.xcassets/AppIcon.appiconset/Icon-1024@1x 1.png"
RES = ROOT / "app/src/main/res"

CANVAS_DP = 108  # adaptive icon layer size
SAFE_RADIUS_DP = 33  # the 66 dp safe zone
BEVEL_PX = 45  # how far the tile's bevelled rim reaches in, in artwork pixels
FEATHER_PX = 24
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def load(path):
    return np.asarray(Image.open(path).convert("RGB")).astype(float)


def fit_gradient(rgb, tile_interior, content):
    """Direction (unit vector, artwork px), t range and three colour stops of the tile's linear gradient."""
    h, w, _ = rgb.shape
    yy, xx = np.mgrid[0:h, 0:w]
    plain = tile_interior & ~content
    lum = rgb @ np.array([0.299, 0.587, 0.114])
    coef = np.linalg.lstsq(np.c_[np.ones(plain.sum()), xx[plain], yy[plain]], lum[plain], rcond=None)[0]
    base = np.arctan2(coef[2], coef[1])
    best = None
    for offset in np.radians(np.arange(-30, 31, 1)):
        d = np.array([np.cos(base + offset), np.sin(base + offset)])
        t = xx * d[0] + yy * d[1]
        lo, hi = t[plain].min(), t[plain].max()
        tn = (t[plain] - lo) / (hi - lo)
        basis = np.stack([np.clip(1 - 2 * tn, 0, 1), 1 - np.abs(2 * tn - 1), np.clip(2 * tn - 1, 0, 1)], axis=1)
        stops = np.stack([np.linalg.lstsq(basis, rgb[..., c][plain], rcond=None)[0] for c in range(3)], axis=1)
        err = np.abs(basis @ stops - rgb[plain]).mean()
        if best is None or err < best[0]:
            best = (err, d, lo, hi, np.clip(stops, 0, 255))
    return best


def gradient_image(shape, d, lo, hi, stops):
    yy, xx = np.mgrid[0:shape[0], 0:shape[1]]
    tn = np.clip((xx * d[0] + yy * d[1] - lo) / (hi - lo), 0, 1)[..., None]
    return np.where(tn < 0.5, stops[0] + (stops[1] - stops[0]) * tn * 2, stops[1] + (stops[2] - stops[1]) * (tn * 2 - 1))


def shrink(img, px):
    """A greyscale image eroded by `px` pixels (repeated 3×3 minimum filters; one large one is very slow)."""
    for _ in range(px):
        img = img.filter(ImageFilter.MinFilter(3))
    return img


def erode(mask, px):
    """Pixels at least `px` from outside the mask."""
    return np.asarray(shrink(Image.fromarray((mask * 255).astype(np.uint8)), px)) > 127


def grow(mask, px):
    """Pixels within `px` of the mask."""
    img = Image.fromarray((mask * 255).astype(np.uint8))
    for _ in range(px):
        img = img.filter(ImageFilter.MaxFilter(3))
    return np.asarray(img) > 127


def main():
    src = Path(sys.argv[1]) if len(sys.argv) > 1 else IOS_ICON
    preview = Path(sys.argv[2]) if len(sys.argv) > 2 else None
    rgb = load(src)
    tile = rgb.max(axis=2) > 30
    interior = erode(tile, BEVEL_PX)
    # First pass: leave out the white card and sparkles (bright in every channel) to fit a rough gradient; then
    # fit again leaving out everything that differs from it (the card, its shadow, the dots and the tick).
    bright = grow(rgb.min(axis=2) > 110, 30)
    rough = fit_gradient(rgb, interior, bright)
    model = gradient_image(rgb.shape, *rough[1:])
    content = interior & (np.abs(rgb - model).max(axis=2) > 28)
    err, d, lo, hi, stops = fit_gradient(rgb, interior, grow(content, 8))
    model = gradient_image(rgb.shape, d, lo, hi, stops)
    content = interior & (np.abs(rgb - model).max(axis=2) > 28)

    ys, xs = np.where(content)
    centre = np.array([(xs.min() + xs.max()) / 2, (ys.min() + ys.max()) / 2])
    radius = np.sqrt(((np.c_[xs, ys] - centre) ** 2).sum(axis=1)).max()
    px_per_dp = radius / SAFE_RADIUS_DP

    # Foreground alpha: the tile inside its bevel, feathered so it fades into the matching background.
    alpha = Image.fromarray((interior * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(FEATHER_PX / 2))
    # Pull the feather inside the bevel line, so no rim pixels show at all.
    alpha = np.asarray(shrink(alpha, FEATHER_PX // 2)).astype(float)
    fg = np.dstack([rgb, alpha]).clip(0, 255).astype(np.uint8)
    left, top = centre - CANVAS_DP / 2 * px_per_dp
    size = CANVAS_DP * px_per_dp
    crop = Image.fromarray(fg).transform(
        (round(size), round(size)), Image.Transform.EXTENT, (left, top, left + size, top + size), Image.Resampling.BICUBIC
    )
    for name, scale in DENSITIES.items():
        out = RES / f"mipmap-{name}" / "ic_launcher_foreground.webp"
        out.parent.mkdir(parents=True, exist_ok=True)
        side = round(CANVAS_DP * scale)
        crop.resize((side, side), Image.Resampling.LANCZOS).save(out, "WEBP", quality=92, method=6)

    # Background: the same gradient in dp, with artwork pixel p at (p - centre) / px_per_dp + 54.
    def to_dp(point):
        return (np.asarray(point) - centre) / px_per_dp + CANVAS_DP / 2

    t_centre = centre @ d
    start = to_dp(centre + (lo - t_centre) * d)
    end = to_dp(centre + (hi - t_centre) * d)
    hexes = ["#FF%02X%02X%02X" % tuple(int(round(v)) for v in s) for s in stops]
    (RES / "drawable").mkdir(parents=True, exist_ok=True)
    (RES / "drawable/ic_launcher_background.xml").write_text(f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/generate_launcher_icon.py: the iOS app icon's gradient tile. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="{CANVAS_DP}dp"
    android:height="{CANVAS_DP}dp"
    android:viewportWidth="{CANVAS_DP}"
    android:viewportHeight="{CANVAS_DP}">
    <path android:pathData="M0,0h{CANVAS_DP}v{CANVAS_DP}h-{CANVAS_DP}z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:type="linear"
                android:startX="{start[0]:.2f}"
                android:startY="{start[1]:.2f}"
                android:endX="{end[0]:.2f}"
                android:endY="{end[1]:.2f}"
                android:startColor="{hexes[0]}"
                android:centerColor="{hexes[1]}"
                android:endColor="{hexes[2]}"
                android:tileMode="clamp" />
        </aapt:attr>
    </path>
</vector>
""")
    (RES / "drawable/ic_launcher_monochrome.xml").write_text(MONOCHROME)
    adaptive = """<?xml version="1.0" encoding="utf-8"?>
<!-- The iOS app icon (tools/generate_launcher_icon.py). -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""
    (RES / "mipmap-anydpi").mkdir(parents=True, exist_ok=True)
    (RES / "mipmap-anydpi/ic_launcher.xml").write_text(adaptive)
    (RES / "mipmap-anydpi/ic_launcher_round.xml").write_text(adaptive)
    print(f"gradient fit error {err:.2f}/255; content radius {radius:.0f} px = {SAFE_RADIUS_DP} dp; stops {hexes}")

    if preview:
        write_preview(preview, crop, start, end, stops)


# Themed icons (Android 13+) tint one shape: the artwork's card outline with its three dots, the tick across it
# and the sparkle, all inside the 66 dp safe zone.
MONOCHROME = """<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/generate_launcher_icon.py: the iOS icon's card, tick and sparkle as one shape. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path
        android:pathData="M35,34h38a7,7 0,0 1,7 7v26a7,7 0,0 1,-7 7h-38a7,7 0,0 1,-7 -7v-26a7,7 0,0 1,7 -7z"
        android:strokeWidth="3.5"
        android:strokeColor="#FF000000" />
    <path
        android:fillColor="#FF000000"
        android:pathData="M36,43m-3.2,0a3.2,3.2 0,1 0,6.4 0a3.2,3.2 0,1 0,-6.4 0M36,54m-3.2,0a3.2,3.2 0,1 0,6.4 0a3.2,3.2 0,1 0,-6.4 0M36,65m-3.2,0a3.2,3.2 0,1 0,6.4 0a3.2,3.2 0,1 0,-6.4 0" />
    <path
        android:pathData="M46,53L54,61L71,42"
        android:strokeWidth="6"
        android:strokeColor="#FF000000"
        android:strokeLineCap="round"
        android:strokeLineJoin="round" />
    <path
        android:fillColor="#FF000000"
        android:pathData="M72.5,27Q73,30 76,30.5Q73,31 72.5,34Q72,31 69,30.5Q72,30 72.5,27z" />
</vector>
"""


def write_preview(path, crop, start, end, stops):
    """The icon as launchers show it: circle, rounded square and square masks over the 72 dp visible area."""
    side = 432
    scale = side / CANVAS_DP
    d = (np.asarray(end) - np.asarray(start)) * scale
    length = np.linalg.norm(d)
    unit = d / length
    lo = (np.asarray(start) * scale) @ unit
    bg = gradient_image((side, side), unit, lo, lo + length, stops)
    icon = Image.fromarray(bg.clip(0, 255).astype(np.uint8)).convert("RGBA")
    icon.alpha_composite(crop.resize((side, side), Image.Resampling.LANCZOS))
    inset = round(18 * scale)
    visible = icon.crop((inset, inset, side - inset, side - inset))
    tiles = []
    for radius in (visible.width // 2, round(visible.width * 0.22), 0):
        mask = Image.new("L", visible.size, 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, visible.width - 1, visible.height - 1), radius=radius, fill=255)
        tile = Image.new("RGBA", visible.size, (255, 255, 255, 255))
        tile.paste(visible, (0, 0), mask)
        tiles.append(tile)
    sheet = Image.new("RGBA", (visible.width * 3 + 40, visible.height + 20), (255, 255, 255, 255))
    for i, tile in enumerate(tiles):
        sheet.paste(tile, (10 + i * (visible.width + 10), 10))
    sheet.save(path)


if __name__ == "__main__":
    main()
