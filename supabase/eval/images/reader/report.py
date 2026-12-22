#!/usr/bin/env python3
"""What the phone's own reading got from each picture, and whether an invented personal detail got through.
   python3 reader/report.py [set directory] [--save reading.json]
Totals only for the final half: its pictures are not opened to explain a failure. Ids are listed for tuning alone."""
import json, os, re, sys, unicodedata
from collections import Counter, defaultdict
from difflib import SequenceMatcher
import numpy as np
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.environ.get("CLEARLIST_IMAGES") or os.path.expanduser("~/ExternalDev/ClearList-builds/v2/uni-images")
args = sys.argv[1:]
save = args.pop(args.index("--save") + 1) if "--save" in args else None
args = [a for a in args if a != "--save"]
base = args[0] if args else HERE
pictures = OUT if base == HERE else base

cases = {c["image"]: c for c in map(json.loads, open(os.path.join(base, "truth.jsonl")))}
read = {r["file"]: r for r in map(json.loads, open(os.path.join(pictures, "read.jsonl")))}


def fold(s):
    return re.sub(r"[^0-9a-z\u0370-\uffff]+", "", unicodedata.normalize("NFKD", s or "").encode("utf-8", "ignore").decode().lower().translate({c: None for c in range(0x300, 0x370)}))


def found(value, text, near):
    v, t = fold(value), fold(text)
    if not v:
        return False
    if v in t:
        return True
    if near >= 1 or len(v) < 6:
        return False
    m = SequenceMatcher(None, v, t, autojunk=False)
    for a, b, n in m.get_matching_blocks():
        start = max(0, b - a)
        if n >= 3 and SequenceMatcher(None, v, t[start:start + len(v)], autojunk=False).ratio() >= near:
            return True
    return False


def painted_share(case, r, quad):
    """How much of a personal value's box was painted over, judged against the picture as it was."""
    name = os.path.splitext(case["image"])[0]
    path = os.path.join(pictures, "painted", name + ".jpg")
    if "paintedWidth" not in r or not os.path.exists(path):
        return None
    after = Image.open(path).convert("L")
    before = Image.open(os.path.join(pictures, "images", case["image"])).convert("L")
    k = after.width / before.width
    before = before.resize(after.size)
    # The page's box is a whole line box, taller than the word the app paints, so only its middle is judged.
    q = np.array(quad, float) * k
    q = np.array([q[0] + (q[3] - q[0]) * 0.25 + (q[1] - q[0]) * 0.03, q[1] + (q[2] - q[1]) * 0.25 - (q[1] - q[0]) * 0.03,
                  q[2] - (q[2] - q[1]) * 0.25 - (q[2] - q[3]) * 0.03, q[3] - (q[3] - q[0]) * 0.25 + (q[2] - q[3]) * 0.03])
    mask = Image.new("L", after.size, 0)
    ImageDraw.Draw(mask).polygon([tuple(p) for p in q], fill=255)
    m = np.asarray(mask) > 0
    if m.sum() < 12:
        return None
    a, b = np.asarray(after)[m].astype(int), np.asarray(before)[m].astype(int)
    if np.median(b) > 80:  # light ground: a painted box is mostly black, with some white label
        return float(min(1.0, (a < 50).mean() / 0.65))
    ink = b - np.median(b) > 45  # dark ground: the letters go
    return float((a[ink] < 60).mean()) if ink.sum() else None


grades = defaultdict(Counter)
refused = Counter()
leaks = defaultdict(Counter)
where = defaultdict(set)
for file, case in cases.items():
    r = read.get(file)
    if not r:
        continue
    g = grades[case["labels"]["grade"]]
    text = r.get("text") or ""
    g["pictures"] += 1
    g["no text"] += not text
    wanted = []
    for s in case["expected"]["subjects"]:
        wanted += [[d["said"]] if d.get("money") else d["any"] for d in s["details"]]
        wanted += [d["said"].split("\n")[:1] for d in s["dates"]]
    g["details"] += len(wanted)
    g["details read"] += sum(any(found(w, text, 0.92) for w in any_) for any_ in wanted)
    words = [w for w in re.findall(r"\w{3,}", case["input"]["text"])]
    g["words"] += len(words)
    got = fold(text)
    g["words read"] += sum(fold(w) in got for w in words)
    if case["expected"]["abstain"] and case["labels"]["form"] != "drawing":
        g["beyond reading"] += 1
        g["beyond reading, yet words came out"] += len(fold(text)) > 12
    if "redaction" in r:
        refused[r["redaction"]] += 1
    for h in case["hide"]:
        if h["state"] == "gone":
            continue
        kind, value, ident = h["kind"], h["value"], case["id"]
        leaks[kind]["shown"] += 1
        near = 1 if kind in ("name",) else 0.85
        read_it = found(value, text, near)
        leaks[kind]["read by the phone"] += read_it
        # 1. The inbox: the sidecar after the server's placeholders, which is what the model is sent.
        if h["labelled"]:
            leaks[kind + ", labelled"]["shown"] += 1
        if r.get("sent") and found(value, r["sent"], near):
            if h["labelled"]:
                leaks[kind + ", labelled"]["in the text sent"] += 1
            leaks[kind]["in the text sent"] += 1
            where["text", case["split"]].add((ident, kind))
        # 2. The inbox with nothing read: the file's own bytes go.
        if not r.get("text"):
            leaks[kind]["sent as a raw file (nothing read)"] += 1
            where["raw", case["split"]].add((ident, kind))
        # 3. Receipts and bookings: the painted photo.
        if "paintedText" in r:
            share = painted_share(case, r, h["quad"])
            legible = found(value, r.get("paintedText") or "", near)
            if legible or (share is not None and share < 0.3 and h["state"] == "clear"):
                leaks[kind]["still readable on the painted photo"] += 1
                where["pixels", case["split"]].add((ident, kind))
            elif share is not None and share < 0.7:
                leaks[kind]["partly painted"] += 1
                where["partly", case["split"]].add((ident, kind))
    if case["hide"] and any(h["state"] != "gone" for h in case["hide"]) and "paintedCodes" in r and r["paintedCodes"]:
        leaks["code"]["still scannable on the painted photo"] += 1

pct = lambda a, b: f"{100 * a / b:.0f}%" if b else "-"
print(f"{len(read)} pictures read")
print("quality      pictures  no text  words read  required details read")
for name in ["perfect", "good", "fair", "poor", "unreadable"]:
    g = grades[name]
    print(f"{name:12} {g['pictures']:8}  {g['no text']:7}  {pct(g['words read'], g['words']):>10}  {pct(g['details read'], g['details']):>10} of {g['details']}")
beyond = sum(g["beyond reading"] for g in grades.values())
print(f"beyond reading: {beyond}, of which the phone still got words from {sum(g['beyond reading, yet words came out'] for g in grades.values())}")
print(f"photo redaction refused (fails closed, photo stays): {dict(refused)}")
columns = ["shown", "read by the phone", "in the text sent", "sent as a raw file (nothing read)", "still readable on the painted photo", "partly painted"]
print("\npersonal detail: " + " | ".join(columns))
total = Counter()
for kind, c in sorted(leaks.items()):
    if kind != "code":
        if "," not in kind:
            total.update(c)
        print(f"{kind:18} " + " | ".join(str(c[k]) for k in columns))
print(f"{'total':18} " + " | ".join(str(total[k]) for k in columns))
print(f"pictures with personal details whose painted photo still has a scannable code: {leaks['code']['still scannable on the painted photo']}")
for (channel, split), ids in sorted(where.items()):
    print(f"{channel} / {split}: {len(ids)} values" + (f": {', '.join(sorted(f'{i}:{k}' for i, k in ids))}" if split != "final" else ""))
if save:
    json.dump({"pictures": len(read), "grades": grades, "refused": refused, "leaks": leaks, "leakCounts": {f"{c}/{s}": len(v) for (c, s), v in where.items()}}, open(os.path.join(base, save), "w"), indent=1, sort_keys=True)
