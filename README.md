# 6529 Mobile

6529 Mobile runs [6529.io](https://6529.io) in a Capacitor app for iOS and Android. This repository contains the native projects, plugins, launch artwork and offline page. The [website](https://github.com/6529-Collections/6529seize-frontend) supplies the live interface.

Use a simulator or a separate test device. A local build uses the same app identifiers as the store builds. Installing it on a phone with the official app can conflict with that installation. The public Firebase samples cannot deliver official push notifications. With a sample project, iOS skips Firebase startup and reports that push registration is unavailable.

## Build the app

Install Node.js 22.12 or later, npm and Python 3. For iOS, use a Mac with Xcode 26 or later and CocoaPods. For Android, use Java 21 and Android SDK 36. Set `JAVA_HOME` and `ANDROID_HOME` to your installations.

From the repository root, install dependencies and check the version and sample configuration.

```sh
npm ci --ignore-scripts
npm run check:version
python3 scripts/check-public-build.py
```

If the version check fails, compare the user agent in `capacitor.config.json`, Android’s `versionName` and the Xcode project’s `MARKETING_VERSION`. Keep the existing build numbers unless preparing a new release.

### iOS

Run `npm run prepare:ios` to sync the native project and install pods. If preparation stops at CocoaPods, verify that `pod --version` works in the same shell. Open `ios/App/App.xcworkspace` in Xcode. Choose the **mobile6529** scheme and an iPhone simulator, then run the app.

### Android

Run `npm run prepare:android` to sync the project. Open the `android` directory in Android Studio. Choose the **productionDebug** variant and start an emulator. For a debug APK from the command line, run `npm run build:android:debug:production`. The older `build:android:debug` command requests a signed release build.

## Environments

| Setting | Production | Staging |
| --- | --- | --- |
| Website | [6529.io](https://6529.io) | Staging site with restricted access |
| App identifier | `com.core6529.app` | `com.core6529staging.app` |
| URL scheme | `mobile6529://` | `mobileStaging6529://` |
| iOS scheme | `mobile6529` | `mobileStaging6529` |
| Android debug variant | `productionDebug` | `stagingDebug` |
| Firebase sample | `demo-6529-production` | `demo-6529-staging` |

The production variant connects to the live website. You can compile staging without site access. The two variants have separate identifiers and can coexist. The optional native Wave reader requires a separate Core library and a staging debug build. Regular builds and public tests work without that library.

## Work on Mobile

- [Contributing](CONTRIBUTING.md) explains how to run tests and submit a change.
- [Reviewing](REVIEWING.md) lists the checks for app behavior and account safety.
- [Native features](docs/plugins.md) describes the plugins and their return values.
- [Packages](docs/packages.md) lists the main dependencies.
- [Build checks and distribution](docs/release-builds.md) explains the public CI checks and the separate store release process.
- [Security](SECURITY.md) explains how to report an issue privately.

## License

The source uses the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for trademarks and third-party components.
