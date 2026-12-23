# Sourced by the check-*.sh scripts. CHECK_OUTPUT_DIR keeps the build products elsewhere.
set -euo pipefail
ios_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# build_check <name> <binary> <swiftc flags and sources...> builds "$check", in a folder of its own.
build_check() {
  local output_dir="${CHECK_OUTPUT_DIR:-$(mktemp -d "/tmp/clearlist-$1.XXXXXX")}"
  mkdir -p "$output_dir"
  check="$output_dir/$2"
  shift 2
  xcrun swiftc -parse-as-library -module-cache-path "$output_dir/ModuleCache" "$@" -o "$check"
}
