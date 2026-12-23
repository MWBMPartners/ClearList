#!/usr/bin/env bash
# Usage: phone-stack.sh <Clearlist.app built for the simulator> [KB]
#
# Gives a simulator build as little stack as a phone, and a bit less. A phone's main thread has 1 MB; the simulator's has
# 8 MB, so a screen that needs too much opens in every simulator test and crashes on every phone (December 2026: the list
# screen, in Debug builds). Run it after `build-for-testing` and before `test-without-building`: a screen that needs more
# than the limit then crashes in the tests too. 768 KB leaves a quarter of a phone's stack for what differs between them.
#
# If a test crashes with "Thread stack size exceeded", split the screen's chain of modifiers: `stage` in
# Clearlist/UtilitiesStage.swift.
set -euo pipefail
app="${1:?the app to limit}"
kilobytes="${2:-768}"
executable="$app/$(/usr/libexec/PlistBuddy -c 'Print :CFBundleExecutable' "$app/Info.plist")"

python3 - "$executable" "$kilobytes" <<'PY'
import struct
import sys

path, size = sys.argv[1], int(sys.argv[2]) * 1024
assert size % 16384 == 0, "the limit must be a whole number of 16 KB pages"
data = bytearray(open(path, "rb").read())
slices = [0]
if struct.unpack_from(">I", data)[0] == 0xCAFEBABE:   # more than one architecture
    count = struct.unpack_from(">I", data, 4)[0]
    slices = [struct.unpack_from(">I", data, 8 + 20 * index + 8)[0] for index in range(count)]
limited = 0
for start in slices:
    assert struct.unpack_from("<I", data, start)[0] == 0xFEEDFACF, "not a 64-bit Mach-O executable"
    offset = start + 32
    for _ in range(struct.unpack_from("<I", data, start + 16)[0]):
        command, length = struct.unpack_from("<II", data, offset)
        if command == 0x80000028:   # LC_MAIN: its last field is the main thread's stack size
            struct.pack_into("<Q", data, offset + 16, size)
            limited += 1
        offset += length
assert limited == len(slices), "no LC_MAIN to change"
open(path, "wb").write(data)
PY
codesign --force --sign - --preserve-metadata=identifier,entitlements,flags "$app" 2>/dev/null
echo "Main thread limited to $kilobytes KB: $app"
