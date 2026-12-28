# Native features

## Included Capacitor Plugins

- `@capacitor/app`
- `@capacitor/barcode-scanner`
- `@capacitor/device`
- `@capacitor/filesystem`
- `@capacitor/keyboard`
- `@capacitor/push-notifications`
- `@capacitor/share`
- `capacitor-secure-storage-plugin`

The website at `https://6529.io` calls these plugins for push notifications, file storage and keyboard control. Add a plugin only when the site calls it. The app loads JavaScript from the website. Push notifications use the native Firebase Messaging SDK on both platforms.
## App plugins

The shell also registers its own plugins. The website checks
`Capacitor.isPluginAvailable(name)` before using one, so app versions
without it keep their previous behavior.

- `MediaSave` (Android; `MediaSavePlugin`, registered in `MainActivity`): `saveToDevice({ path, fileName, mimeType })` copies a file from the app cache into shared storage and resolves `{ uri, collection }`. Images go to `Pictures/6529` and videos to `Movies/6529`, where gallery apps show them (`collection` is `images` or `videos`); every other file goes to `Download` (`downloads`). `path` is the `file:` URI that the Filesystem plugin returns for the file, or its bare absolute path. The website writes these files to the `share-temp` folder of the Filesystem `Cache` directory, and MediaSave itself copies only files inside that folder, after resolving links and `..`. This is defence in depth: it does not stop the website reading other app files, because the Filesystem plugin in the same app can read any absolute `file:` path. File names are limited to 200 bytes in UTF-8, with the extension kept. `mimeType` is optional; without it, or with `application/octet-stream`, the file name's extension decides. Android 10 and later write through MediaStore as a pending item, which needs no permission. Android 8 and 9 write to the public folder and ask for storage access the first time (`WRITE_EXTERNAL_STORAGE`, declared with `maxSdkVersion="28"`). Errors reject with `INVALID_INPUT`, `DENIED` (storage access refused on Android 8 or 9), `UNAVAILABLE` (shared storage missing) or `IO_ERROR`. iOS does not register this plugin, so the website keeps its share panel there.
- `PinnedRowHaptics` (iOS; `PinnedRowHapticsPlugin`, registered in `AppBridgeViewController`): `impact()` plays a light haptic tap.
- `AppStorefront` (iOS; `AppStorefrontPlugin`, registered in `AppBridgeViewController`): `getCurrent()` resolves `{ countryCode }`. `countryCode` is the three-letter StoreKit code or `null` when StoreKit has no current storefront. Subscribe to `storefrontChanged` before the first read and repeat the read after each event. The event fires when StoreKit updates the storefront or the app becomes active. For local testing, select a `.storekit` configuration under the scheme's Run options in Xcode. Use **Editor > Default Storefront** to run once with the United States and again with another storefront. Verify the values through the WebView bridge. The local configuration keeps the personal App Store account unchanged.
- `NotificationSettings` (iOS; `NotificationSettingsPlugin`, registered in `AppBridgeViewController`): `open()` opens this app's notification settings in iOS Settings. It rejects with `OPEN_FAILED` if iOS cannot open Settings.
- `ArtworkPhotos` (iOS; `ArtworkPhotosPlugin`, registered in `AppBridgeViewController`): `saveImage({ path })` takes the `file:` URI of a file directly inside the app cache's `share-temp` folder. The file must have a `.png` extension and contain a PNG image. The method adds the image to Photos with add-only access. It rejects with `INVALID_INPUT` for an invalid URI or PNG, `DENIED` when Photos access is off, and `IO_ERROR` when import fails.
- `MediaShare` (iOS; `MediaSharePlugin`, registered in `AppBridgeViewController`): `shareFile({ path, title })` opens the iOS share sheet for a `file:` URI directly inside `share-temp`. Supported images and playable MOV, MP4, and M4V files with a video track get a **Save to Photos** action. Photos imports the original file with add-only access. Other files use the standard sheet.

  The optional `title` sets the share subject. Pass `saveTitle` for the Photos action and alert title, `accessDeniedMessage` for the permission alert, `saveFailedMessage` for other Photos import failures, and `dismissTitle` for the alert's dismiss button. Photos copy defaults to English.

  The method resolves with `{ savedToPhotos: true }` after a successful Photos import. It resolves with `{ savedToPhotos: false }` after another share action completes, Photos access is denied, or the Photos import fails. The app shows an alert for Photos permission and import failures.

  It rejects with `INVALID_INPUT` for an invalid cache file, `SHARE_UNAVAILABLE` when the sheet cannot open, `SHARE_FAILED` when a share action fails, and `SHARE_CANCELED` when the user dismisses the sheet without completing an action. Treat `SHARE_CANCELED` as a dismissal.
