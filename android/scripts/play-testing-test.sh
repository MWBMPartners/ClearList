#!/usr/bin/env bash
# Copyright (c) MWBM Partners Ltd. All rights reserved.
#
# Tests `play-testing.sh release` end to end in a throwaway repository: a stand-in Gradle makes a small signed
# bundle and a stand-in fastlane records what it was asked to send. Nothing reaches Google or the real repository.
# Run: scripts/play-testing-test.sh (needs a JDK: JAVA_HOME, or Homebrew's openjdk@21).
set -euo pipefail

script="$(cd "$(dirname "$0")" && pwd)/play-testing.sh"
if [[ -z "${JAVA_HOME:-}" ]]; then export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home; fi
t=$(mktemp -d)
trap 'rm -rf "$t"' EXIT

export CLEARLIST_UPLOAD_KEYSTORE="$t/key.p12" CLEARLIST_UPLOAD_KEYSTORE_PASSWORD=throwaway1
export CLEARLIST_RELEASES_DIR="$t/out" PLAY_SERVICE_ACCOUNT_JSON_FILE="$t/play.json"
export GOOGLE_WEB_CLIENT_ID=test-client ANDROID_HOME="$t/sdk" FASTLANE_LOG="$t/fastlane.log"
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid

"$JAVA_HOME/bin/keytool" -genkeypair -keystore "$t/key.p12" -storetype PKCS12 -alias clearlist-upload \
  -storepass:env CLEARLIST_UPLOAD_KEYSTORE_PASSWORD -keyalg RSA -keysize 2048 -validity 2 -dname CN=test 2>/dev/null
mkdir -p "$t/sdk/platforms" "$t/bin"
cat >"$t/bin/fastlane" <<'FASTLANE'
#!/bin/sh
echo "$@" >>"$FASTLANE_LOG"
env | grep -E '^(SUPPLY_|CLEARLIST_UPLOAD_KEYSTORE_PASSWORD=|UPLOAD_PASSWORD=)' >>"$FASTLANE_LOG.leaks" || true
FASTLANE
chmod +x "$t/bin/fastlane"
export PATH="$t/bin:$PATH"

git init --quiet --bare "$t/origin.git"
git init --quiet -b work "$t/repo"
mkdir -p "$t/repo/android/scripts"
cp "$script" "$t/repo/android/scripts/"
printf 'version=2.0.0-alpha.1\nbuild=1\nofferV2=false\n' >"$t/repo/android/version.properties"
cat >"$t/repo/android/gradlew" <<'GRADLE'
#!/bin/sh
out=app/build/outputs/bundle/release
mkdir -p "$out" && echo bundle >"$out/content"
"$JAVA_HOME/bin/jar" --create --file "$out/app-release.aab" -C "$out" content
"$JAVA_HOME/bin/jarsigner" -keystore "$CLEARLIST_UPLOAD_KEYSTORE" -storepass:env CLEARLIST_UPLOAD_KEYSTORE_PASSWORD \
  "$out/app-release.aab" clearlist-upload >/dev/null
GRADLE
chmod +x "$t/repo/android/gradlew"
echo 'build/' >"$t/repo/.gitignore"
cd "$t/repo"
git add -A && git commit --quiet -m start && git remote add origin "$t/origin.git" && git push --quiet origin work

fail() { echo "FAILED: $*" >&2; exit 1; }
release() { android/scripts/play-testing.sh release "$@" >"$t/run.log" 2>&1; }
build_number() { sed -n 's/^build=//p' android/version.properties; }

# Without the Play key it stops before using up a build number.
if release phone; then fail "released without a Play key"; fi
[[ "$(build_number)" == 1 ]] || fail "bumped although it could not release"

echo '{}' >"$t/play.json"
# Neither a stray fastlane setting nor the signing password may reach git or fastlane.
export SUPPLY_TRACK_PROMOTE_TO=beta UPLOAD_PASSWORD=inherited
cat >.git/hooks/pre-push <<'HOOK'
#!/bin/sh
env | grep -E '^(CLEARLIST_UPLOAD_KEYSTORE_PASSWORD|UPLOAD_PASSWORD)=' >>"$FASTLANE_LOG.leaks" || true
HOOK
chmod +x .git/hooks/pre-push
release phone || { cat "$t/run.log"; fail "release"; }
[[ "$(build_number)" == 2 ]] || fail "build number not bumped"
[[ "$(git rev-parse HEAD)" == "$(git rev-parse origin/work)" ]] || fail "bump not pushed"
grep -q -- '--track internal --release_status completed' "$FASTLANE_LOG" || fail "not rolled out to internal"
[[ ! -s "$FASTLANE_LOG.leaks" ]] || fail "leaked: $(cut -d= -f1 "$FASTLANE_LOG.leaks" | sort -u)"

release phone --draft || { cat "$t/run.log"; fail "draft release"; }
grep -q -- '--release_status draft' <<<"$(tail -1 "$FASTLANE_LOG")" || fail "--draft ignored"

git switch --quiet -c main
if release phone; then fail "released from main"; fi
[[ "$(build_number)" == 3 ]] || fail "bumped on main"

git switch --quiet work && echo x >stray
if release phone; then fail "released with uncommitted changes"; fi
rm stray

git reset --quiet --soft HEAD~1 && git stash push --quiet
if release phone; then fail "released although origin was newer"; fi

echo "All release tests passed."
