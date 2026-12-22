#!/bin/bash
# One contact sheet per page from a run of V2StyleTourUITests: light on the first row and dark on the second (native,
# ledger, tint, soft, compact), then the largest text and right to left.
# Usage: ios/scripts/style-tour-sheets.sh <xcresult> <out dir>    (needs ImageMagick)
set -euo pipefail
[ $# -eq 2 ] || { echo "usage: $0 <xcresult> <out dir>" >&2; exit 2; }
RESULT="$1"; OUT="$2"
FONT=/System/Library/Fonts/Supplemental/Arial.ttf
RAW=$(mktemp -d)
trap 'rm -rf "$RAW"' EXIT
mkdir -p "$OUT"
xcrun xcresulttool export attachments --path "$RESULT" --output-path "$RAW" >/dev/null

# The export's file names are ids; the manifest has each attachment's name, "<page>__<nn>-<look>_<n>_<id>.<ext>".
python3 -I - "$RAW" <<'PY'
import json, os, re, sys
raw = sys.argv[1]
for test in json.load(open(os.path.join(raw, "manifest.json"))):
    for a in test.get("attachments", []):
        match = re.match(r"([A-Za-z0-9-]+)__([A-Za-z0-9-]+)_\d+_[0-9A-F-]+(\.\w+)$", a.get("suggestedHumanReadableName", ""))
        if match:
            page, look, ext = match.groups()
            os.makedirs(os.path.join(raw, "pages", page), exist_ok=True)
            os.replace(os.path.join(raw, a["exportedFileName"]), os.path.join(raw, "pages", page, look + ext))
PY

for dir in "$RAW"/pages/*/; do
    page=$(basename "$dir")
    args=()
    for shot in "$dir"*; do
        label=$(basename "${shot%.*}")
        args+=(-label "${label#*-}" "$shot")
    done
    magick montage -font "$FONT" -pointsize 22 "${args[@]}" -tile 5x -geometry 360x+8+8 -title "$page" "$OUT/$page.jpg"
    echo "$OUT/$page.jpg"
done
