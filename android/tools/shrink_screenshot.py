#!/usr/bin/env python3
"""Shrink a simulator screenshot for docs/ios-reference/: 1000 px on its longer side at most, then 256 colours (a
median-cut palette, no dithering), small enough to keep in git. The tools/capture_ios_*.sh scripts call it.

Usage: tools/shrink_screenshot.py [--keep-size] in.png out.png
  --keep-size  the colours only, at the size it was taken (the Watch's screens)
Needs Pillow.
"""
import sys

from PIL import Image


def main(args):
    keep_size = "--keep-size" in args
    paths = [arg for arg in args if arg != "--keep-size"]
    if len(paths) != 2:
        sys.exit(__doc__)
    source, target = paths
    image = Image.open(source).convert("RGB")
    if not keep_size:
        image.thumbnail((1000, 1000))
    image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(target, optimize=True)


if __name__ == "__main__":
    main(sys.argv[1:])
