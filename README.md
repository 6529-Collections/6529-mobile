# 6529 Mobile

6529 Mobile is the iOS and Android application for the [6529 network](https://6529.io).

Today, 6529 Mobile uses Capacitor to run the [6529 website](https://github.com/6529-Collections/6529seize-frontend) inside a native application. The website provides the user interface and communicates with the 6529 API. The native application provides access to device capabilities such as push notifications, secure storage and file sharing.

Our goal is to migrate 6529 Mobile towards a locally running client that can participate directly in the 6529 network, independently of infrastructure operated by 6529.io.

The proposed architecture builds on two other open-source projects.

- [6529 Client](https://github.com/6529-Collections/6529-client) provides the shared Rust implementation of the network's client-side functionality, including local storage, message verification, synchronization and encryption.
- [6529 P2P](https://github.com/6529-Collections/6529-p2p) explores how participants can communicate directly with one another and through independently operated relays.

Ultimately, the members of a Wave should be able to operate their own communications network, choose their own clients and infrastructure, and retain their identities, keys and conversation history if they change infrastructure providers.

Mobile introduces a particular constraint into this design. Unlike a desktop computer or a server, a phone cannot be assumed to remain online or to keep an application running in the background. Two people can participate in the same Wave every day without ever being online simultaneously. The architecture must accommodate this without requiring either participant to depend on a particular intermediary.

[How the app works](#how-the-app-works) · [Peer delivery](#peer-delivery-on-a-phone) · [Implementation status](#implementation-status) · [Build](#build-the-app) · [Tests](#tests) · [Source guide](#source-guide)

## How the app works

The installed app contains a Capacitor WebView, native plugins and a small [offline page](www/offline.html). The [Capacitor configuration](capacitor.config.json) tells the WebView which site to load. This lets a website update reach people running several versions of the app. It also means that the website has to work with whichever plugins that particular version of Mobile provides.

```mermaid
flowchart TB
    Web["Hosted website"] -->|HTML and JavaScript| View
    subgraph Phone["Installed app"]
        View["Website running in the WebView"] <-->|Capacitor| Native["Swift and Java plugins"]
        View -->|Page load fails| Retry["Local retry page"]
    end
    View <-->|Wave data| API["6529 API"]
    Native <--> OS["iOS or Android"]
```

Consider an app link such as `mobile6529://navigate/messages`. If the app is closed, [iOS](ios/App/App/AppLinkDestination.swift) and [Android](android/app/src/main/java/com/core6529/app/AppLinkDestination.java) can extract `/messages` before the WebView loads its first document. The build chooses the host, so the link can select a page on that site without choosing which site runs inside the app. If the native parser cannot resolve the link, the app loads its usual start page and leaves navigation to the website. The website also handles links while the app is running.

### Native capabilities

| Operation | What the website does | What Mobile does |
| --- | --- | --- |
| Open a notification | Resolves the destination in the signed-in session. | Registers for push and passes notification events to the site. |
| Share artwork | Writes a temporary file and requests a share or save action. | Presents the system sheet or copies the file to Photos or shared storage with the appropriate permission. |
| Use device services | Requests an operation through Capacitor. | Provides the installed plugins for storage, scanning, the keyboard, haptics and device information. |

The [plugin reference](docs/plugins.md) gives the arguments, return values and failure cases for each custom plugin. The [package guide](docs/packages.md) covers the standard Capacitor interfaces.

## Peer delivery on a phone

In the [proposed 6529 P2P design](https://github.com/6529-Collections/6529-p2p/blob/main/docs/6529-integration.md), the author signs a message once. Other members can receive it directly from the author or pick up a copy from a relay they choose. Since the signature travels with the message, changing the route leaves the evidence of authorship intact.

In the proposed Mobile app, [6529 Client](https://github.com/6529-Collections/6529-client) would keep the Wave history and check incoming messages. Its Rust libraries can run inside the app. The native app would manage the account, the device’s storage and the times when the operating system lets it connect.

```mermaid
flowchart LR
    subgraph Phone["Proposed Mobile app"]
        UI["Wave view"] <--> C["6529 Client"]
        C <--> DB["Local Wave history"]
    end
    C <-->|Direct delivery| Peer["Another member"]
    C <-->|Collect missed messages| Relay["Relay chosen by members"]
    Peer <-->|Leave a copy| Relay
```

Suppose Alice sends a drop while Bob's phone is asleep. A relay can hold a copy until Bob reconnects. If Alice also sends it directly when he comes online, Bob's phone should recognize the same signed drop over both connections and show it once. Bob also needs to know whether Alice had permission to post at the time. A valid signature answers who signed the drop. The Wave's membership rules determine whether to accept it.

### Constraints and open questions

[Apple may delay or discard background notifications](https://developer.apple.com/documentation/usernotifications/pushing-background-updates-to-your-app), and [Android Doze limits network access](https://developer.android.com/training/monitoring-device-state/doze-standby). A phone must be able to catch up when the app reopens even if it never received a push. A design that depends on an always-on connection would also spend battery and mobile data keeping idle Waves current.

Three decisions affect whether this works in practice.

- How much history should a phone keep, and how can a new phone recover it after the old one is lost?
- How should a phone check a membership change it missed while offline, especially if messages arrive out of order?
- How long should a relay hold undelivered messages, and how can members switch relays while some of them are offline?

## Implementation status

The store app uses the hosted website. The offline page lets you retry a failed load. Reading saved Wave history, exchanging drops with peers and collecting missed messages from a relay are proposed features.

The first place you can try linking Client to Mobile is a much smaller experiment. A notification can belong to a different account from the one currently open. The [staging Wave reader](docs/reader.md) asks Client to check whether the selected account can open that destination. If the check succeeds and the user consents, the website still displays the Wave. The experiment requires a native account provider and runs only in a staging debug build.

### Security and privacy

The hosted page can call native plugins, so a review of an installed app alone cannot establish what code ran during a particular session. Record the website version alongside the app version when reproducing a problem. A plugin that copies a file into the photo library also changes which other apps can see that file. The [review guide](REVIEWING.md) covers these boundaries and the [security policy](SECURITY.md) explains how to report a problem privately.

## Build the app

Use a simulator or a spare phone. A local build has the same identifier as the corresponding store app and can interfere with an existing installation.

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

The production variant connects to the live website. You can compile staging without site access. The two variants have separate identifiers and can coexist. The public Firebase samples cannot deliver official notifications. On iOS the app skips Firebase startup with a sample project and reports push registration as unavailable.

## Tests

Run `npm run test:build-tools` with Java 21. After preparing Android, run both JVM suites from the `android` directory.

```sh
./gradlew :app:testProductionDebugUnitTest :app:testStagingDebugUnitTest
```

The [build and test guide](docs/release-builds.md) explains what the iOS simulator, Android emulator and unsigned builds verify, and which tests need an official build on a device.

## Source guide

| Directory | What lives here |
| --- | --- |
| [ios/App](ios/App) | Xcode workspace, Swift application, bridge and notification extension |
| [android/app](android/app) | Android application, product flavors, Java plugins and staging reader adapter |
| [www](www) | Local files available when the site cannot load |
| [scripts](scripts) | Project preparation, environment and version checks, and platform tests |
| [.github/workflows](.github/workflows) | Public build and regression checks |

## Contributing

Start with [Contributing](CONTRIBUTING.md) to decide whether a change belongs in Mobile, Web or Client. Use [Reviewing](REVIEWING.md) to check its effect on existing installations. The maintainers handle [store distribution](docs/release-builds.md#official-distribution) separately from changes to this repository.

## License

The source uses the [Apache License 2.0](LICENSE). See [NOTICE](NOTICE) for trademarks and third-party components.
