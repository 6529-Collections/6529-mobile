# Checking the native builds

A pull request to main builds iOS and Android on GitHub-hosted runners. The checks use sample Firebase files. A successful build confirms that the apps compile and select the expected environment. It cannot verify push delivery, store signatures or account access.

Start with the [build prerequisites](../README.md#build-the-app) and [environment table](../README.md#environments). Run preparation and tests in sequence. Capacitor rewrites generated project files during sync, so a simultaneous build can read an incomplete project.

## iOS

The [unsigned build](../.github/workflows/store-builds.yml) installs the pinned dependencies, checks the CocoaPods lock file, archives the production app and compiles the staging app with signing disabled. It verifies the bundle, extension, link scheme, launch assets, website and Firebase selection.

The [origin checks](../.github/workflows/ios-origin-check.yml) run three simulator variants against a local site. The stock variant records Capacitor behavior. The guarded variants check the app controller with and without extra navigation permissions. CI compiles the [optional staging reader](reader.md#ios-build-settings) against a stub that denies requests. To verify a real integration, record the Client revision, Apple target and whether the app linked the corresponding archive.

## Android

The unsigned build validates the Gradle wrapper, builds the production app bundle and checks debug APKs for both environments. The [unit tests](../.github/workflows/android-unit-tests.yml) run on the JVM. They verify that the staging reader tests run and stay out of the production suite.

Android disables app backups and excludes app data from device transfers. Test a fresh sign-in on a new device. The source check verifies the manifest and both sets of exclusions.

After Android preparation, run the JVM checks from the Android directory.

```sh
cd android
./gradlew :app:testProductionDebugUnitTest :app:testStagingDebugUnitTest
./gradlew :app:assembleProductionDebugAndroidTest :app:assembleStagingDebugAndroidTest
```

The first command runs the JVM tests. The second compiles the instrumentation APKs for a device or emulator. To check which APK includes the real Rust library, follow the [Android reader build](reader.md#build-the-android-bridge).

## WebView checks

The [WebView workflow](../.github/workflows/e2ee-webview-check.yml) runs on changes to its test files or by manual dispatch. It checks browser capabilities for encrypted messages and verifies cold and warm deep links on Android emulators and the iOS simulator. The test opens the existing link to `/messages/encrypted` and checks that the website redirects to the unified inbox at `/messages`. A cold Android launch also needs the original native URL. It uses the live website without signing in or sending messages. A failed check can depend on the website or the runtime. Include both versions when reporting it.

To check the test runners themselves without starting an emulator, run these commands from the repository root.

```sh
node --test scripts/ci/e2ee-webview-check/android_run.test.mjs
python3 -m unittest discover -s scripts/ci/e2ee-webview-check -p 'test_*.py'
```

## Official distribution

The maintainers review the source revision and carry approved changes into the restricted release project. That process supplies the official Firebase configuration and signing materials. Verify real push delivery, links, account switching, updates over the installed version and store identities on devices before submitting to Apple or Google. Public CI has no store publishing step.
