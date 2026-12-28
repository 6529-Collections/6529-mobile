# Checking a Wave notification with 6529 Client

A notification can stay on a phone for hours. By the time the user taps it, they may have switched profiles or lost access to the Wave. The experimental reader checks whether the current account can open that particular destination and asks for consent before the app navigates.

The word *reader* refers to the native code that makes this decision. The website renders the conversation. Neither the experiment nor the ordinary app provides a local copy of a Wave for offline reading.

## Where the code lives

Mobile owns the notification, the active view and the consent prompt. [6529 Client](https://github.com/6529-Collections/6529-client/blob/c1be805ff131b29e73d0a2c3f17312bcb30ab2ef/docs/mobile.md) supplies the Rust library that tracks the account selection and checks access with the staging service. Its [client-mobile crate](https://github.com/6529-Collections/6529-client/blob/c1be805ff131b29e73d0a2c3f17312bcb30ab2ef/crates/mobile/Cargo.toml) depends on `client-core` in the same repository.

Client exports two C functions. `core6529_reader_matches_v1` compares the route to the pending tap. `core6529_reader_v2` lets the app poll for the prompt, confirm, collect the result or cancel. Both names retain their original prefix for compatibility.

```mermaid
sequenceDiagram
    participant App as Native app
    participant Rust as 6529 Client
    participant API as Staging service
    App->>Rust: Match the tap to the active account
    Rust->>API: Check access to the Wave and position
    API-->>Rust: Return the destination
    Rust-->>App: Ask for consent
    alt User agrees and the same view is active
        App->>Rust: Confirm
        Rust->>API: Recheck access
        API-->>Rust: Return the current decision
        Rust-->>App: Allow navigation only if both checks agree
    else Account changes or user declines
        App->>Rust: Cancel the operation
    end
```

The host must provide a saved account, a notification it owns and callbacks for changes to the foreground view and session. On Android, [StageWaveApplication](../android/app/src/stagingDebug/java/com/core6529/app/StageWaveApplication.java) accepts an account provider before the first activity starts. Without one, the app leaves taps on the usual path and never loads the library. Packaging the library gives the app no account or staging access.

### Time available for consent

Both platforms allow ten seconds from the tap for two network requests and the user's decision. [iOS](../ios/App/App/ReaderConsentState.swift) requires at least four seconds left to present the prompt. [Android](../android/app/src/stagingDebug/java/com/core6529/app/WaveReader.java) applies that minimum when the tap waits for the first page to load. On an already loaded page, [the Android test](../android/app/src/test/reader/com/core6529/app/WaveReaderTest.java) shows the prompt with five milliseconds left. A confirmation can expire even after the user agrees.

This is a limitation of the experiment. A production design needs to give people time to read and respond, including with a screen reader, and check account and destination freshness again when they finish.

## Build the Android bridge

This example targets an x86_64 emulator on a Linux x86_64 build host. It uses [Client revision c1be805](https://github.com/6529-Collections/6529-client/blob/c1be805ff131b29e73d0a2c3f17312bcb30ab2ef/docs/mobile.md) to reproduce the experiment. Mobile has no automatic dependency on this revision. The [ordinary build](../README.md#build-the-app) needs neither Rust nor a Client checkout.

Start in the Mobile repository with the Android prerequisites installed. Set `ANDROID_NDK_HOME` to the Android NDK directory (tested with 28.2.13676358). Install Rust through rustup and follow [Client's build instructions](https://github.com/6529-Collections/6529-client/blob/c1be805ff131b29e73d0a2c3f17312bcb30ab2ef/README.md#build-and-try-it). Use an empty sibling directory for the Client checkout.

The following script links the archive into the [JNI wrapper](../android/app/src/stagingDebug/cpp/reader.c) and checks both APKs. It runs in a separate shell so that a failed command stops the build and leaves your terminal open.

```sh
(
set -eu
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the NDK directory}"
mobile="$PWD"
npm ci --ignore-scripts
npm run prepare:android
git clone https://github.com/6529-Collections/6529-client.git ../6529-client
cd ../6529-client
git checkout --detach c1be805ff131b29e73d0a2c3f17312bcb30ab2ef
rustup target add x86_64-linux-android
toolchain="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CC_x86_64_linux_android="$toolchain/x86_64-linux-android26-clang"
export AR_x86_64_linux_android="$toolchain/llvm-ar"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$CC_x86_64_linux_android"
export CARGO_TARGET_DIR="$PWD/target"
cargo build --locked --release -p client-mobile --target x86_64-linux-android
archive="$CARGO_TARGET_DIR/x86_64-linux-android/release/libclient_mobile.a"

cd "$mobile/android"
cpp=app/src/stagingDebug/cpp
out=app/build/readerJni/x86_64
mkdir -p "$out"
"$CC_x86_64_linux_android" -shared -fPIC "$cpp/reader.c" "$archive" \
  -Wl,--version-script="$cpp/reader.map" -Wl,--no-undefined \
  -ldl -llog -lm -o "$out/libseize_reader.so"
"$toolchain/llvm-nm" -D --defined-only "$out/libseize_reader.so" | grep StageWaveReader
./gradlew -PstagingReader=true :app:assembleStagingDebug :app:assembleProductionDebug
python3 - <<'PY'
from pathlib import Path
from zipfile import ZipFile

for variant in ("staging", "production"):
    folder = Path("app/build/outputs/apk", variant, "debug")
    matches = sorted(folder.glob("*.apk"))
    if len(matches) != 1:
        raise SystemExit(f"Expected one APK in {folder}, found {matches}")
    apk = matches[0]
    with ZipFile(apk) as package:
        found = [name for name in package.namelist() if "libseize_reader" in name]
    print(variant, found)
    expected = ["lib/x86_64/libseize_reader.so"] if variant == "staging" else []
    if found != expected:
        raise SystemExit(f"Unexpected reader packaging in {apk}")
PY
) </dev/null
```

The staging APK should contain `lib/x86_64/libseize_reader.so`. Production should print an empty list. The [Gradle project](../android/app/build.gradle) limits the extra library directory to staging debug. Keep generated archives and shared libraries out of Git.

## iOS build settings

The [Xcode project](../ios/App/App.xcodeproj/project.pbxproj) uses [DirectReader.h](../ios/App/App/DirectReader.h) in `Debug-Staging` when `SEIZE_STAGING_READER=YES`. Build `client-mobile` for the intended Apple target. A device and an Apple silicon simulator require different targets even though both use Arm processors.

The [linker settings](https://github.com/6529-Collections/6529-mobile/blob/dc8e1764994781e51f46c595fe72ccf7a098ea63/ios/App/App.xcodeproj/project.pbxproj#L473-L478) expand `$(READER_ARCHIVE_$(SEIZE_STAGING_READER))` to `$(READER_ARCHIVE_YES)` when the switch is on. This setting defaults to `$(SRCROOT)/build/DirectReader/$(PLATFORM_NAME)/libclient_mobile.a`. Override `READER_ARCHIVE_YES` to use another path.

The [public compile check](../scripts/ci/ios-origin-check/reader-compile.sh) substitutes a library that refuses requests. A passing check confirms that the Swift code builds against the interface. Testing a real account still requires the matching Rust archive and a native account provider.

## What to test on a device

With a dedicated staging account, open a notification for an accessible Wave and check the position after consent. Repeat with the prompt open while you change profiles, sign out or put the app in the background. A cancelled or stale operation must never open the previous account's destination. Check that declining the prompt does not give the same tap to another handler.

See [Client's account and route tests](https://github.com/6529-Collections/6529-client/blob/c1be805ff131b29e73d0a2c3f17312bcb30ab2ef/docs/mobile.md#run-the-tests) for the corresponding library checks. The [Mobile test guide](release-builds.md) covers the platform suites that run without an account.
