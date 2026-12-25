#!/usr/bin/env bash
# Parity of the rules written in Swift and Kotlin (and booking shape in TypeScript) over seeded random inputs, plus the
# properties each promises. Usage: run.sh <work-dir> [seed] [scale] [engines]. GRADLE_LOCK names a lock file when
# other builds run on this machine.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
ios="$root/ios"
work="$(mkdir -p "$1" && cd "$1" && pwd)"
seed="${2:-1}"
scale="${3:-1}"
engines="${4:-}"
rm -rf "$work/in" "$work/swift" "$work/kotlin"
mkdir -p "$work/in" "$work/swift" "$work/kotlin"
python3 "$here/generate.py" "$work/in" "$seed" "$scale" ${engines:+"$engines"}

sources=()
for name in TripDays BookingShape StayPlanner RecipeMath CookPlan DestinationSuggest DestinationLearning ListPurpose ListTypeWords ListDescription \
  ItemFacts ItemDates ItemDetailsLayout PlaceMatch TextBlocks TravelPoint RecipeJSON CalendarDraft BookingChange TripCopy TripHub; do
  sources+=("$ios/Clearlist/Utilities$name.swift")
done
sources+=("$ios/scripts/UniversalAnswers.swift")
[[ -x "$work/parity-run" && -z "$(find "${sources[@]}" "$here/ParityRun.swift" -newer "$work/parity-run")" ]] ||
  xcrun swiftc -parse-as-library -swift-version 5 -O -module-cache-path "$work/ModuleCache" "${sources[@]}" \
  "$here/ParityRun.swift" -o "$work/parity-run"

for file in "$work"/in/*.jsonl; do
  engine="$(basename "$file" .jsonl)"
  out="$work/swift/$engine.jsonl"
  : > "$out"
  total=$(wc -l < "$file")
  # A crash writes its own line, and the run carries on after it.
  while done=$(($(wc -l < "$out"))) && ((done < total)); do
    "$work/parity-run" "$engine" "$file" "$done" >> "$out" 2>> "$work/swift/crashes.log" || echo '{"crash":true}' >> "$out"
  done
done

lock=()
[[ -n "${GRADLE_LOCK:-}" ]] && lock=(lockf -k "$GRADLE_LOCK")
(cd "$root/android" && ${lock[@]+"${lock[@]}"} ./gradlew -q :core:features-logic:test \
  --tests '*ParityRunTest' -Dparity.in="$work/in" -Dparity.out="$work/kotlin")

if [[ -f "$work/in/shape.jsonl" ]]; then
  node --experimental-strip-types --no-warnings "$here/shape-run.ts" "$work/in/shape.jsonl" "$seed" > "$work/shape-ts.jsonl"
fi
python3 "$here/compare.py" "$work"
