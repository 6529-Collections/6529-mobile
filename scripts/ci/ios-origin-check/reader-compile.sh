#!/bin/bash
# Compile only. Never install, publish or link this denial-only stub into a release.
set -euo pipefail
test "$VARIANT" = guarded
test -d "$RUNNER_TEMP"
work=$(mktemp -d "$RUNNER_TEMP/reader-compile.XXXXXXXX")
arch=$(uname -m)
case "$arch" in arm64|x86_64) ;; *) exit 1 ;; esac
root="$PWD/ios/App/App"
xcrun --sdk macosx swiftc -target "$arch-apple-macosx13.0" -D DEBUG -D STAGING_DIRECT_READER \
  "$root/ReaderConsentState.swift" "$PWD/scripts/ci/ios-origin-check/reader-consent-tests.swift" \
  -o "$work/reader-consent-tests"
"$work/reader-consent-tests"
cat >"$work/deny.c" <<'END'
#include "DirectReader.h"
_Static_assert(sizeof(Core6529RouteV1) == 224, "unexpected reader route layout");
int64_t core6529_reader_v2(int64_t id, int32_t op) { return -1; }
int32_t core6529_reader_matches_v1(int64_t id, Core6529RouteV1 route) { return 0; }
END
xcrun --sdk iphonesimulator clang -target "$arch-apple-ios16.4-simulator" -I"$root" \
  -c "$work/deny.c" -o "$work/deny.o"
xcrun libtool -static -o "$work/deny.a" "$work/deny.o"
xcodebuild -workspace ios/App/App.xcworkspace -scheme mobileStaging6529 \
  -configuration Debug-Staging -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath "$work/build" ARCHS="$arch" CODE_SIGNING_ALLOWED=NO ENABLE_DEBUG_DYLIB=NO \
  SEIZE_STAGING_READER=YES READER_ARCHIVE_YES="$work/deny.a" build | tail -n 40
bin="$work/build/Build/Products/Debug-Staging-iphonesimulator/mobileStaging6529.app/mobileStaging6529"
test -f "$bin"
xcrun nm -gU "$bin" >"$work/names"
grep -E ' T _core6529_reader_matches_v1$' "$work/names"
grep -E ' T _core6529_reader_v2$' "$work/names"
