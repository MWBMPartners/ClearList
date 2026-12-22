#!/usr/bin/env python3
"""Contact sheets, 60 pictures each, tuning and final apart: python3 sheets.py [set directory with manifest.json]."""
import json, os, sys
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.environ.get("CLEARLIST_IMAGES") or os.path.expanduser("~/ExternalDev/ClearList-builds/v2/uni-images")
base = sys.argv[1] if len(sys.argv) > 1 else HERE
pictures = OUT if base == HERE else base
manifest = json.load(open(os.path.join(base, "manifest.json")))
grades = {}
for line in open(os.path.join(base, "truth.jsonl")):
    c = json.loads(line)
    grades[c["id"]] = c["labels"]["grade"]
os.makedirs(os.path.join(pictures, "sheets"), exist_ok=True)
for split in sorted({m["split"] for m in manifest["list"]}):
    rows = [m for m in manifest["list"] if m["split"] == split]
    for n in range(0, len(rows), 60):
        sheet = Image.new("RGB", (10 * 260, 6 * 330), (70, 70, 74))
        d = ImageDraw.Draw(sheet)
        for i, m in enumerate(rows[n:n + 60]):
            im = Image.open(os.path.join(pictures, "images", m["file"])).convert("RGB")
            im.thumbnail((252, 306))
            x, y = (i % 10) * 260, (i // 10) * 330
            sheet.paste(im, (x + (260 - im.width) // 2, y + 18 + (306 - im.height) // 2))
            d.text((x + 6, y + 4), f"{m['id']}  {grades[m['id']]}", fill=(255, 255, 255))
        path = os.path.join(pictures, "sheets", f"{split}-{n // 60 + 1:02d}.jpg")
        sheet.save(path, quality=70)
        print(path)
