#!/usr/bin/env bash
# Copyright (c) MWBM Partners Ltd. All rights reserved.
#
# Builds, signs and uploads the Android apps to Google Play's INTERNAL TESTING tracks, on a Mac or in GitHub Actions.
# These builds offer ClearList V2, so never promote one to production. How to set it up: ../docs/PLAY_TESTING.md
#
#   play-testing.sh doctor               what is set up and what is missing
#   play-testing.sh build  phone|watch   a signed .aab in the releases folder
#   play-testing.sh upload phone|watch   sends that .aab to Play as a DRAFT release (you roll it out in Play Console)
#   play-testing.sh bump                 next build number, to commit before the next release
#   play-testing.sh release phone|watch  all of it: bump, commit, push, build, upload and roll out to internal testers
#                                        (--draft: upload only, and roll it out yourself)
#
# fastlane supply: https://docs.fastlane.tools/actions/supply/
set -euo pipefail
set +x # Never trace: the signing password is in a variable.
# The password is handed only to the two programs that sign or read the key, never to git, its hooks or fastlane.
UPLOAD_PASSWORD="${CLEARLIST_UPLOAD_KEYSTORE_PASSWORD:-}"
unset CLEARLIST_UPLOAD_KEYSTORE_PASSWORD
export -n UPLOAD_PASSWORD # In case one of this name was already in the environment.

cd "$(dirname "$0")/.."
PACKAGE=ltd.mwbmpartners.clearlist
CONFIG_DIR="$HOME/Library/Application Support/ClearList"
KEYCHAIN_SERVICE="ClearList Android upload key"
KEYCHAIN_ACCOUNT=clearlist-android
# "completed" rolls a release out to the testing track's testers. Only `release` asks for that.
RELEASE_STATUS=draft
CENTRAL="$HOME/Projects/Coding & Development/Build Infrastructure/Releases"

die() { echo "error: $*" >&2; exit 1; }

# Each of these can be set in the environment (as GitHub does); the defaults are the Mac's.
if [[ -z "${JAVA_HOME:-}" && -d /opt/homebrew/opt/openjdk@21 ]]; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
fi
if [[ -z "${ANDROID_HOME:-}" ]]; then
  for d in /opt/homebrew/share/android-commandlinetools "$HOME/Library/Android/sdk"; do
    if [[ -d "$d/platforms" ]]; then export ANDROID_HOME="$d"; break; fi
  done
fi
export CLEARLIST_UPLOAD_KEYSTORE="${CLEARLIST_UPLOAD_KEYSTORE:-$CONFIG_DIR/android-upload.p12}"
PLAY_JSON="${PLAY_SERVICE_ACCOUNT_JSON_FILE:-$CONFIG_DIR/play-service-account.json}"
if [[ -z "${CLEARLIST_RELEASES_DIR:-}" ]]; then
  if [[ -d "$CENTRAL" ]]; then CLEARLIST_RELEASES_DIR="$CENTRAL/ClearList/Android"; else CLEARLIST_RELEASES_DIR="$PWD/build/release"; fi
fi

prop() { sed -n "s/^$1=//p" version.properties; }
VERSION=$(prop version)
BUILD=$(prop build)
OFFER_V2=$(prop offerV2)
[[ "$OFFER_V2" == true ]] || OFFER_V2=false

clean_tree() { [[ -z "$(git status --porcelain)" ]]; }

# The signing certificate's SHA-256, of the upload key or of a built bundle.
key_fingerprint() {
  CLEARLIST_UPLOAD_KEYSTORE_PASSWORD="$UPLOAD_PASSWORD" \
    "$JAVA_HOME/bin/keytool" -J-Duser.language=en -list -v -keystore "$CLEARLIST_UPLOAD_KEYSTORE" -alias clearlist-upload \
    -storepass:env CLEARLIST_UPLOAD_KEYSTORE_PASSWORD | sed -n 's/.*SHA256: //p' | head -1
}
bundle_fingerprint() {
  "$JAVA_HOME/bin/keytool" -J-Duser.language=en -printcert -jarfile "$1" | sed -n 's/.*SHA256: //p' | head -1
}

web_client_id() {
  if [[ -n "${GOOGLE_WEB_CLIENT_ID:-}" ]]; then echo "$GOOGLE_WEB_CLIENT_ID"; return; fi
  if [[ -f local.properties ]]; then sed -n 's/^clearlist\.googleWebClientId=//p' local.properties; fi
}

keychain_has_password() {
  command -v security >/dev/null && security find-generic-password -a "$KEYCHAIN_ACCOUNT" -s "$KEYCHAIN_SERVICE" >/dev/null 2>&1
}

load_password() {
  if [[ -z "$UPLOAD_PASSWORD" ]]; then
    keychain_has_password || die "no signing password: set CLEARLIST_UPLOAD_KEYSTORE_PASSWORD or add it to the Keychain (docs/PLAY_TESTING.md)"
    UPLOAD_PASSWORD=$(security find-generic-password -a "$KEYCHAIN_ACCOUNT" -s "$KEYCHAIN_SERVICE" -w)
  fi
}

artifact() { echo "$CLEARLIST_RELEASES_DIR/ClearList-$VERSION-build$BUILD-android-$1.aab"; }

module_for() {
  case "$1" in
    phone) echo app ;;
    watch) echo wear ;;
    *) die "say 'phone' or 'watch'" ;;
  esac
}

# The checks are quoted so that check() and note() evaluate them.
# shellcheck disable=SC2016
doctor() {
  local bad=0
  check() { if eval "$2" >/dev/null 2>&1; then echo "  ok       $1"; else echo "  MISSING  $1"; bad=1; fi; }
  note() { if eval "$2" >/dev/null 2>&1; then echo "  ok       $1"; else echo "  not set  $1 ($3)"; fi; }
  echo "Version $VERSION, build $BUILD, ClearList V2 offered to testers: $OFFER_V2"
  echo "Needed to build:"
  check "Java 21 (JAVA_HOME)" '[[ -x "${JAVA_HOME:-}/bin/java" ]]'
  check "Android SDK (ANDROID_HOME)" '[[ -d "${ANDROID_HOME:-}/platforms" ]]'
  check "Upload keystore: $CLEARLIST_UPLOAD_KEYSTORE" '[[ -f "$CLEARLIST_UPLOAD_KEYSTORE" ]]'
  check "Signing password (environment or Keychain)" '[[ -n "$UPLOAD_PASSWORD" ]] || keychain_has_password'
  check "Google web client ID (sign-in)" '[[ -n "$(web_client_id)" ]]'
  echo "Needed to upload:"
  check "fastlane" 'command -v fastlane'
  check "Play service account key: $PLAY_JSON" '[[ -f "$PLAY_JSON" ]]'
  echo "Optional:"
  note "app/google-services.json" '[[ -f app/google-services.json ]]' "shared-list alerts are off without it"
  note "nothing uncommitted" '[[ -z "$(git status --porcelain)" ]]' "build and upload refuse uncommitted changes"
  return $bad
}

build() {
  local module file client commit
  module=$(module_for "$1")
  [[ -x "${JAVA_HOME:-}/bin/jarsigner" ]] || die "JAVA_HOME does not point at a JDK"
  [[ -d "${ANDROID_HOME:-}/platforms" ]] || die "no Android SDK: set ANDROID_HOME"
  [[ -f "$CLEARLIST_UPLOAD_KEYSTORE" ]] || die "no upload keystore at $CLEARLIST_UPLOAD_KEYSTORE"
  client=$(web_client_id)
  [[ -n "$client" ]] || die "no Google web client ID, so testers could not sign in (docs/PLAY_TESTING.md)"
  clean_tree || die "uncommitted changes: commit them first, so the bundle can be traced to its code"
  load_password
  commit=$(git rev-parse HEAD)
  # No configuration cache: it would keep the signing password on disk.
  # debugSignedRelease=false: a local setting must not swap the upload key for the debug key.
  CLEARLIST_UPLOAD_KEYSTORE_PASSWORD="$UPLOAD_PASSWORD" ./gradlew ":$module:bundleRelease" "-Pclearlist.v2Offered=$OFFER_V2" "-Pclearlist.googleWebClientId=$client" \
    -Pclearlist.debugSignedRelease=false --no-configuration-cache --console=plain
  { [[ "$(git rev-parse HEAD)" == "$commit" ]] && clean_tree; } || die "the code changed during the build: build it again"
  file=$(artifact "$1")
  mkdir -p "$CLEARLIST_RELEASES_DIR"
  cp "$module/build/outputs/bundle/release/$module-release.aab" "$file"
  local expected actual
  expected=$(key_fingerprint)
  actual=$(bundle_fingerprint "$file")
  [[ -n "$expected" && "$actual" == "$expected" ]] || { rm -f "$file"; die "the bundle is not signed with the upload key"; }
  echo "$commit" > "$file.commit"
  (cd "$CLEARLIST_RELEASES_DIR" && shasum -a 256 "$(basename "$file")" > "$(basename "$file").sha256")
  echo "Built and signed: $file"
}

upload() {
  local file track answer
  module_for "$1" >/dev/null
  file=$(artifact "$1")
  [[ -f "$file" ]] || die "build it first: $0 build $1"
  [[ -f "$PLAY_JSON" ]] || die "no Play service account key at $PLAY_JSON"
  clean_tree || die "uncommitted changes: commit them and build again"
  [[ -f "$file.commit" && "$(cat "$file.commit")" == "$(git rev-parse HEAD)" ]] ||
    die "that bundle was built from other code: run $0 build $1 again"
  # A private copy is what gets checked and sent, so another build can't replace it in between.
  local private copy
  private=$(mktemp -d)
  # shellcheck disable=SC2064 # Expanded now: `private` is local.
  trap "rm -rf '$private'" EXIT
  copy="$private/$(basename "$file")"
  cp "$file" "$copy"
  [[ "$(shasum -a 256 "$copy" | cut -d' ' -f1)" == "$(cut -d' ' -f1 "$file.sha256")" ]] ||
    die "the bundle does not match its checksum: build it again"
  # Testing tracks only: nothing here can reach production.
  if [[ "$1" == phone ]]; then track=internal; else track=wear:qa; fi
  if [[ "${2:-}" != --yes ]]; then
    read -r -p "Upload $(basename "$file") to Play's '$track' track as $RELEASE_STATUS? Type yes: " answer
    [[ "$answer" == yes ]] || die "nothing uploaded"
  fi
  # fastlane also takes settings from SUPPLY_* variables, and one of them (track_promote_to) would pass the build
  # on to a wider track. None is let through.
  local name
  for name in $(compgen -e | grep '^SUPPLY_' || true); do unset "$name"; done
  fastlane supply --skip_upload_aab false --aab "$copy" --package_name "$PACKAGE" --track "$track" --release_status "$RELEASE_STATUS" --json_key "$PLAY_JSON" \
    --skip_upload_apk true --skip_upload_metadata true --skip_upload_changelogs true \
    --skip_upload_images true --skip_upload_screenshots true
  if [[ "$RELEASE_STATUS" == draft ]]; then
    echo "Uploaded as a draft. Testers get it when you roll it out in Play Console."
  else
    echo "Released to the testers on Play's '$track' track."
  fi
}

bump() {
  local next=$((BUILD + 1)) version=$VERSION
  if [[ "$version" =~ ^(.*-alpha\.)([0-9]+)$ ]]; then version="${BASH_REMATCH[1]}$((BASH_REMATCH[2] + 1))"; fi
  local tmp
  tmp=$(mktemp)
  sed -e "s/^build=.*/build=$next/" -e "s/^version=.*/version=$version/" version.properties >"$tmp"
  cat "$tmp" >version.properties
  rm -f "$tmp"
  echo "Now version $version, build $next. Commit version.properties."
}

release() {
  local branch
  module_for "$1" >/dev/null
  case "${2:-}" in
    '') RELEASE_STATUS=completed ;;
    --draft) RELEASE_STATUS=draft ;;
    *) die "the only option is --draft" ;;
  esac
  # Everything that can be checked is checked before a build number is used up.
  branch=$(git symbolic-ref --quiet --short HEAD) || die "not on a branch"
  case "$branch" in
    main | alpha | beta | release-candidate) die "'$branch' is protected: release from a working branch" ;;
  esac
  clean_tree || die "uncommitted changes: commit them first"
  command -v fastlane >/dev/null || die "fastlane is not installed (docs/PLAY_TESTING.md)"
  [[ -f "$PLAY_JSON" ]] || die "no Play service account key at $PLAY_JSON (docs/PLAY_TESTING.md)"
  [[ -f "$CLEARLIST_UPLOAD_KEYSTORE" ]] || die "no upload keystore at $CLEARLIST_UPLOAD_KEYSTORE"
  [[ -n "$(web_client_id)" ]] || die "no Google web client ID (docs/PLAY_TESTING.md)"
  [[ -n "$UPLOAD_PASSWORD" ]] || keychain_has_password || die "no signing password (docs/PLAY_TESTING.md)"
  git fetch --quiet origin
  if git rev-parse --quiet --verify "refs/remotes/origin/$branch" >/dev/null; then
    git merge-base --is-ancestor "origin/$branch" HEAD || die "origin/$branch has newer commits: bring them in first"
  fi
  bump
  VERSION=$(prop version)
  BUILD=$(prop build)
  git commit --quiet -m "chore(android): version $VERSION (build $BUILD)" version.properties
  git push --quiet origin "HEAD:refs/heads/$branch"
  build "$1"
  upload "$1" --yes
}

case "${1:-}" in
  doctor) doctor ;;
  build) build "${2:-}" ;;
  upload) upload "${2:-}" "${3:-}" ;;
  bump) bump ;;
  release) release "${2:-}" "${3:-}" ;;
  *) sed -n '3,14p' "$0"; exit 2 ;;
esac
