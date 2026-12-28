# Dependencies and compatibility

The app and the website have separate dependency trees. [package.json](../package.json) lists the JavaScript interfaces and native integrations installed with Mobile. [package-lock.json](../package-lock.json) fixes the npm versions used by `npm ci --ignore-scripts`. The website supplies the JavaScript that calls the installed bridge.

## What runs on the phone

| Package | Role |
| --- | --- |
| `@capacitor/core`, `@capacitor/ios`, `@capacitor/android` | Connect the WebView to native code on each platform. |
| `@capacitor/app`, `@capacitor/device` | Report app state, link events and device information. |
| `@capacitor/barcode-scanner`, `@capacitor/keyboard` | Open the scanner and handle the on-screen keyboard. |
| `@capacitor/filesystem`, `@capacitor/share` | Read and write files and present the system share sheet. The [custom plugins](plugins.md) add platform-specific save actions. |
| `capacitor-secure-storage-plugin` | Store values in the iOS Keychain or encrypted Android storage. |
| `@capacitor/push-notifications` | Expose registration, delivery and tap events to the website. |

Both platforms use Firebase Messaging. [Apple delivers Firebase messages through APNs](https://firebase.google.com/docs/cloud-messaging/ios/receive). A working bridge with the public sample configuration cannot demonstrate delivery through the official projects.

## How to review a dependency change

1. Compare the manifest and lockfile changes. Use [Podfile.lock](../ios/App/Podfile.lock) for iOS and the [app build file](../android/app/build.gradle) and [shared versions](../android/variables.gradle) for Android.
2. Run the [preparation step](../README.md#build-the-app) for each affected platform and inspect the native changes. The CLI synchronizes the plugins. The asset tool generates icons and splash artwork. The Android [build script](../scripts/build-android.js) uses `dotenv` to read signing settings.
3. Check the [unsigned builds and platform suites](release-builds.md). If the website calls a new method, also test with an older installation that lacks it.

The optional [staging reader](reader.md) links a separate Rust archive from 6529 Client. The npm install and the normal native builds do not fetch that archive.
