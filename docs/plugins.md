# Native features

The website and the installed app can change independently. Before calling a custom plugin, the website checks `Capacitor.isPluginAvailable(name)`. An older installation can continue to use its previous behavior while a new one offers a native action. For example, a phone without `MediaSave` can still open the share panel.

[MainActivity](../android/app/src/main/java/com/core6529/app/MainActivity.java) registers the Android plugin. [AppBridgeViewController](../ios/App/App/AppBridgeViewController.swift) registers the iOS plugins and checks the frame and origin that send messages to Capacitor. See [Packages](packages.md) for the standard plugins.

## Moving a file out of the app

The website writes a file to `share-temp` in the Filesystem plugin's `Cache` directory. It then passes the file URI to the selected action. A successful save puts a copy outside the app's cache. Deleting the temporary file leaves that copy in the user's library or shared storage.

### Android · MediaSave

[`saveToDevice({ path, fileName, mimeType })`](../android/app/src/main/java/com/core6529/app/MediaSavePlugin.java) accepts the `file:` URI from Filesystem or a bare absolute path. It resolves links and `..` before checking that the source lies inside `share-temp`. This rule applies only to MediaSave. The Filesystem plugin can also read absolute file paths accessible to the app.

The [destination rules](../android/app/src/main/java/com/core6529/app/MediaSaveTarget.java) limit names to 200 UTF-8 bytes while keeping the extension. If the caller omits `mimeType` or supplies `application/octet-stream`, the extension determines the type. The method resolves with `{ uri, collection }`.

| Type | Folder | `collection` |
| --- | --- | --- |
| Image | `Pictures/6529` | `images` |
| Video | `Movies/6529` | `videos` |
| Other | `Download` | `downloads` |

From Android 10 onward, the plugin creates a pending MediaStore item without requesting storage permission. Android 8 and 9 require `WRITE_EXTERNAL_STORAGE` on the first write. The manifest limits that permission to API level 28.

An invalid request rejects with `INVALID_INPUT`. If the user refuses storage access on Android 8 or 9, the caller receives `DENIED`. Missing shared storage produces `UNAVAILABLE`, and a failed write produces `IO_ERROR`.

### iOS · ArtworkPhotos

[`saveImage({ path })`](../ios/App/App/ArtworkPhotosPlugin.swift) accepts a `file:` URI directly inside `share-temp`. The file must have a `.png` extension and contain a PNG. The plugin requests add-only access to Photos. It rejects an invalid URI or image with `INVALID_INPUT`, refused permission with `DENIED` and a failed import with `IO_ERROR`.

### iOS · MediaShare

[`shareFile({ path, title })`](../ios/App/App/MediaSharePlugin.swift) opens the share sheet for a `file:` URI directly inside `share-temp`. Supported images and playable MOV, MP4 and M4V files with a video track have an additional **Save to Photos** action. It imports the original with add-only access. Other files use the standard sheet.

| Outcome | What the caller receives |
| --- | --- |
| Photos imported the file | `{ savedToPhotos: true }` |
| Another share action completed | `{ savedToPhotos: false }` |
| Photos permission or import failed | `{ savedToPhotos: false }` and the app shows an alert |
| User dismissed the sheet without an action | Rejection with `SHARE_CANCELED`. Treat this as a dismissal. |
| Invalid cache file, unavailable sheet or failed share action | Rejection with `INVALID_INPUT`, `SHARE_UNAVAILABLE` or `SHARE_FAILED`, respectively |

The optional `title` sets the share subject. Pass `saveTitle` for the Photos action and alert title, `accessDeniedMessage` for the permission alert, `saveFailedMessage` for other import errors and `dismissTitle` for the dismiss button. The Photos text defaults to English.

## Storefront, notifications and haptics on iOS

[AppStorefront](../ios/App/App/AppStorefrontPlugin.swift) reports the current StoreKit storefront. Subscribe to `storefrontChanged` before the first call to `getCurrent()` and read again after each event. The method returns `{ countryCode }` with a three-letter code or `null` if StoreKit has no current storefront. A storefront update or a return to the foreground triggers the event.

To test this locally, choose a `.storekit` configuration under the scheme's Run options in Xcode. Use **Editor > Default Storefront** to select the United States and then another storefront. Verify both values through the bridge. The local selection leaves your App Store account unchanged. The website keeps first-party NFT purchase actions hidden in the iOS app across storefronts.

[NotificationSettings](../ios/App/App/NotificationSettingsPlugin.swift) exposes `open()` to show this app's notification settings. It rejects with `OPEN_FAILED` if iOS cannot open Settings. [PinnedRowHaptics](../ios/App/App/PinnedRowHapticsPlugin.swift) provides `impact()` for a light tap.
