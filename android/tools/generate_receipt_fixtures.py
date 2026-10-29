#!/usr/bin/env python3
"""Draws the synthetic receipt images the receipt scanner's tests read (M11b).

No real receipts are kept in git (they carry card digits, addresses and shopping habits), so these stand in for them:
a till receipt as printed (`tesco-till.png`), the same kind photographed on a worktop, tilted and soft
(`sainsburys-photo.png`), and an emailed receipt as a phone screenshot (`corner-shop-screenshot.png`). They are what
tools/record_receipt_ocr.swift reads with Apple Vision (iOS's recogniser) into the parser tests' recorded text, and what
:feature:receipts' device test reads with ML Kit.

Usage: python3 tools/generate_receipt_fixtures.py   (needs Pillow and macOS's Menlo and Helvetica fonts)
"""
import random
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ANDROID = Path(__file__).resolve().parent.parent
OUT = ANDROID / "feature/receipts/src/androidTest/assets/receipts"
MONO = "/System/Library/Fonts/Menlo.ttc"
SANS = "/System/Library/Fonts/Helvetica.ttc"


def till(lines, width=576, size=26, margin=24, spacing=10):
    """A thermal till roll: 576 dots wide (80 mm at 7.2 dots/mm), black monospaced text, left and right columns."""
    font = ImageFont.truetype(MONO, size)
    bold = ImageFont.truetype(MONO, size + 10, index=1)
    line_height = size + spacing
    height = margin * 2 + sum((size + 10 + spacing) if kind == "title" else line_height for kind, *_ in lines)
    image = Image.new("L", (width, height), 255)
    draw = ImageDraw.Draw(image)
    y = margin
    for kind, *parts in lines:
        if kind == "title":
            text = parts[0]
            w = draw.textlength(text, font=bold)
            draw.text(((width - w) / 2, y), text, font=bold, fill=0)
            y += size + 10 + spacing
            continue
        if kind == "centre":
            w = draw.textlength(parts[0], font=font)
            draw.text(((width - w) / 2, y), parts[0], font=font, fill=0)
        elif kind == "rule":
            draw.text((margin, y), "-" * 32, font=font, fill=0)
        elif kind == "row":
            left, right = parts
            draw.text((margin, y), left, font=font, fill=0)
            w = draw.textlength(right, font=font)
            draw.text((width - margin - w, y), right, font=font, fill=0)
        else:
            draw.text((margin, y), parts[0], font=font, fill=0)
        y += line_height
    return image


TESCO = [
    ("title", "TESCO"),
    ("centre", "Express Islington"),
    ("centre", "VAT No: GB 220 4302 31"),
    ("rule",),
    ("row", "BRITISH SEMI SKIMMED MILK", "1.45"),
    ("row", "HOVIS SOFT WHITE BREAD", "1.40"),
    ("row", "2 x FREE RANGE EGGS 6PK", "3.70"),
    ("row", "BANANAS LOOSE", "0.95"),
    ("row", "MATURE CHEDDAR 400G", "3.25"),
    ("row", "WEETABIX 24", "2.85"),
    ("rule",),
    ("row", "SUBTOTAL", "13.60"),
    ("row", "TOTAL", "13.60"),
    ("row", "VISA CONTACTLESS", "13.60"),
    ("rule",),
    ("text", "14/10/2026 18:42 TILL 3"),
    ("centre", "THANK YOU FOR SHOPPING"),
]

SAINSBURYS = [
    ("title", "Sainsbury's"),
    ("centre", "Camden Town"),
    ("rule",),
    ("row", "SAINSBURYS CHICKEN BREAST", "4.50"),
    ("row", "BASMATI RICE 1KG", "2.10"),
    ("row", "RED PEPPERS X3", "1.60"),
    ("row", "LEMONADE 2L", "0.75"),
    ("row", "NECTAR PRICE SAVING", "-0.50"),
    ("row", "WHOLE MILK 4 PINTS", "1.65"),
    ("rule",),
    ("row", "BALANCE DUE", "10.10"),
    ("row", "DEBIT CARD", "10.10"),
    ("text", "21-10-2026 09:15"),
    ("centre", "Thank you"),
]


def photo(receipt, seed=7):
    """The receipt photographed on a grey worktop: off-centre, tilted 2.5 degrees, a little soft, with sensor noise."""
    rng = random.Random(seed)
    paper = receipt.convert("RGB")
    paper = paper.rotate(2.5, resample=Image.BICUBIC, expand=True, fillcolor=(120, 118, 112))
    canvas = Image.new("RGB", (paper.width + 180, paper.height + 220), (120, 118, 112))
    canvas.paste(paper, (70, 120))
    canvas = canvas.filter(ImageFilter.GaussianBlur(0.9))
    pixels = canvas.load()
    for _ in range(canvas.width * canvas.height // 12):
        x, y = rng.randrange(canvas.width), rng.randrange(canvas.height)
        r, g, b = pixels[x, y]
        d = rng.randint(-18, 18)
        pixels[x, y] = (max(0, min(255, r + d)), max(0, min(255, g + d)), max(0, min(255, b + d)))
    return canvas


def screenshot():
    """An emailed receipt as a phone screenshot: 1179 px wide (iPhone 17 Pro), proportional type, pound signs."""
    width, height = 1179, 1500
    image = Image.new("RGB", (width, height), (255, 255, 255))
    draw = ImageDraw.Draw(image)
    title = ImageFont.truetype(SANS, 64, index=1)
    body = ImageFont.truetype(SANS, 46)
    small = ImageFont.truetype(SANS, 40)
    draw.text((72, 90), "Corner Shop", font=title, fill=(20, 20, 20))
    draw.text((72, 190), "Your receipt · 12 Oct 2026", font=small, fill=(100, 100, 100))
    rows = [
        ("Semi skimmed milk 2 pints", "£1.30"),
        ("Free range eggs 6 pack", "£2.20"),
        ("Bananas", "£0.89"),
        ("Sourdough loaf", "£2.75"),
        ("Orange juice 1L", "£1.95"),
    ]
    y = 320
    for name, price in rows:
        draw.text((72, y), name, font=body, fill=(20, 20, 20))
        w = draw.textlength(price, font=body)
        draw.text((width - 72 - w, y), price, font=body, fill=(20, 20, 20))
        y += 92
    draw.line((72, y + 10, width - 72, y + 10), fill=(200, 200, 200), width=3)
    y += 50
    for name, price in [("Subtotal", "£9.09"), ("Total", "£9.09"), ("Paid by Apple Pay", "£9.09")]:
        draw.text((72, y), name, font=body, fill=(20, 20, 20))
        w = draw.textlength(price, font=body)
        draw.text((width - 72 - w, y), price, font=body, fill=(20, 20, 20))
        y += 92
    return image


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    till(TESCO).save(OUT / "tesco-till.png", optimize=True)
    photo(till(SAINSBURYS)).save(OUT / "sainsburys-photo.png", optimize=True)
    screenshot().save(OUT / "corner-shop-screenshot.png", optimize=True)
    for name in sorted(p.name for p in OUT.glob("*.png")):
        print(OUT / name)


if __name__ == "__main__":
    main()
