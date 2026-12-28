package com.core6529.app;

import android.Manifest;
import android.app.DownloadManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import androidx.annotation.RequiresApi;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Saves a file that the website wrote to the app cache into the phone's
 * shared storage: images to Pictures/6529 and videos to Movies/6529, where
 * gallery apps show them, and every other file to Download.
 *
 * <p>JavaScript: {@code MediaSave.saveToDevice({ path, fileName, mimeType })}
 * resolves {@code { uri, collection }}, where collection is "images",
 * "videos" or "downloads". {@code path} is the {@code file:} URI (or the
 * absolute path) of a file the website wrote to the cache's share-temp
 * folder with the Filesystem plugin. Failures reject with one of the codes
 * below.
 *
 * <p>Android 10 and later write through MediaStore, which needs no
 * permission for files the app adds. Android 8 and 9 write to the public
 * folders directly and ask for storage access the first time; the manifest
 * declares that permission only up to API 28.
 */
@CapacitorPlugin(
    name = "MediaSave",
    permissions = { @Permission(strings = { Manifest.permission.WRITE_EXTERNAL_STORAGE }, alias = MediaSavePlugin.STORAGE) }
)
public class MediaSavePlugin extends Plugin {

    static final String STORAGE = "storage";

    /** The path is missing, or the file is not in the cache's share-temp folder. */
    static final String ERROR_INVALID_INPUT = "INVALID_INPUT";
    /** Android 8 or 9: the user did not allow storage access. */
    static final String ERROR_DENIED = "DENIED";
    /** Shared storage is not available (for example, not mounted). */
    static final String ERROR_UNAVAILABLE = "UNAVAILABLE";
    /** Writing the copy failed. */
    static final String ERROR_IO = "IO_ERROR";

    private static final String MEDIA_SUBFOLDER = "6529";

    /** Copies run here, not on the thread shared by all plugin calls. */
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private static final class SaveFailure extends Exception {

        final String code;

        SaveFailure(String code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }
    }

    private static final class Request {

        final File source;
        final String fileName;
        final String mimeType;
        final MediaSaveTarget.Collection collection;

        Request(File source, String fileName, String mimeType) {
            this.source = source;
            this.fileName = fileName;
            this.mimeType = mimeType;
            this.collection = MediaSaveTarget.collectionFor(mimeType);
        }
    }

    @PluginMethod
    public void saveToDevice(PluginCall call) {
        Request request = readRequestOrReject(call);
        if (request == null) {
            return;
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && getPermissionState(STORAGE) != PermissionState.GRANTED) {
            requestPermissionForAlias(STORAGE, call, "storagePermissionCallback");
            return;
        }
        startSave(call, request);
    }

    @PermissionCallback
    private void storagePermissionCallback(PluginCall call) {
        if (getPermissionState(STORAGE) != PermissionState.GRANTED) {
            call.reject("Storage access was not allowed", ERROR_DENIED);
            return;
        }
        Request request = readRequestOrReject(call);
        if (request != null) {
            startSave(call, request);
        }
    }

    @Override
    protected void handleOnDestroy() {
        executor.shutdown();
        super.handleOnDestroy();
    }

    private Request readRequestOrReject(PluginCall call) {
        try {
            return readRequest(call);
        } catch (SaveFailure failure) {
            call.reject(failure.getMessage(), failure.code, failure);
            return null;
        }
    }

    private void startSave(PluginCall call, Request request) {
        executor.execute(() -> {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    call.resolve(saveWithMediaStore(request));
                } else {
                    saveToPublicFolder(call, request);
                }
            } catch (SaveFailure failure) {
                call.reject(failure.getMessage(), failure.code, failure);
            } catch (RuntimeException error) {
                call.reject("The file could not be saved", ERROR_IO, error);
            }
        });
    }

    private Request readRequest(PluginCall call) throws SaveFailure {
        File source;
        try {
            File shareFolder = new File(getContext().getCacheDir(), MediaSaveTarget.SHARE_FOLDER);
            source = MediaSaveTarget.resolveCacheFile(call.getString("path"), shareFolder);
        } catch (IOException error) {
            throw new SaveFailure(ERROR_INVALID_INPUT, error.getMessage(), error);
        }
        String fileName = MediaSaveTarget.sanitizeFileName(call.getString("fileName"));
        MimeTypeMap mimeTypes = MimeTypeMap.getSingleton();
        String mimeType = MediaSaveTarget.normalizeMimeType(call.getString("mimeType"));
        if (mimeType == null) {
            String extension = MediaSaveTarget.extensionOf(fileName);
            mimeType = extension == null ? null : mimeTypes.getMimeTypeFromExtension(extension);
        }
        if (mimeType == null) {
            mimeType = MediaSaveTarget.OPAQUE_MIME_TYPE;
        }
        fileName = MediaSaveTarget.withExtension(fileName, mimeTypes.getExtensionFromMimeType(mimeType));
        return new Request(source, fileName, mimeType);
    }

    private static String relativeFolder(MediaSaveTarget.Collection collection) {
        switch (collection) {
            case IMAGES:
                return Environment.DIRECTORY_PICTURES + File.separator + MEDIA_SUBFOLDER;
            case VIDEOS:
                return Environment.DIRECTORY_MOVIES + File.separator + MEDIA_SUBFOLDER;
            default:
                return Environment.DIRECTORY_DOWNLOADS;
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static Uri collectionUri(MediaSaveTarget.Collection collection) {
        switch (collection) {
            case IMAGES:
                return MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            case VIDEOS:
                return MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
            default:
                return MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        }
    }

    /**
     * Adds the item as pending, so other apps do not see a partial file,
     * copies the bytes and then publishes it. A failed copy removes the item.
     */
    @RequiresApi(Build.VERSION_CODES.Q)
    private JSObject saveWithMediaStore(Request request) throws SaveFailure {
        ContentResolver resolver = getContext().getContentResolver();
        MediaSaveTarget.Collection collection = request.collection;
        Uri item;
        try {
            item = insertPending(resolver, request, collection);
        } catch (IllegalArgumentException rejected) {
            // MediaStore refuses types it does not accept as images or
            // videos; such a file is still saved, to Downloads.
            if (collection == MediaSaveTarget.Collection.DOWNLOADS) {
                throw new SaveFailure(ERROR_IO, "MediaStore did not accept the file", rejected);
            }
            collection = MediaSaveTarget.Collection.DOWNLOADS;
            item = insertPending(resolver, request, collection);
        }
        if (item == null) {
            throw new SaveFailure(ERROR_UNAVAILABLE, "Shared storage is not available", null);
        }
        try {
            try (InputStream input = MediaSaveTarget.openSource(request.source); OutputStream output = resolver.openOutputStream(item)) {
                if (output == null) {
                    throw new IOException("Shared storage could not be opened");
                }
                copy(input, output);
            }
            ContentValues published = new ContentValues();
            published.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(item, published, null, null);
        } catch (IOException | RuntimeException error) {
            deleteQuietly(resolver, item);
            throw new SaveFailure(ERROR_IO, "The file could not be saved", error);
        }
        return result(item, collection);
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static Uri insertPending(ContentResolver resolver, Request request, MediaSaveTarget.Collection collection) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, request.fileName);
        values.put(MediaStore.MediaColumns.MIME_TYPE, request.mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativeFolder(collection));
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        return resolver.insert(collectionUri(collection), values);
    }

    private static void deleteQuietly(ContentResolver resolver, Uri item) {
        try {
            resolver.delete(item, null, null);
        } catch (RuntimeException ignored) {
            // The pending item expires on its own.
        }
    }

    /**
     * Android 8 and 9: copies into the public folder, then registers the
     * file so it shows in the Downloads app or gallery apps.
     */
    @SuppressWarnings("deprecation")
    private void saveToPublicFolder(PluginCall call, Request request) throws SaveFailure {
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            throw new SaveFailure(ERROR_UNAVAILABLE, "Shared storage is not available", null);
        }
        File folder = Environment.getExternalStoragePublicDirectory(relativeFolder(request.collection));
        File target = null;
        try {
            if (!folder.isDirectory() && !folder.mkdirs()) {
                throw new IOException("The folder could not be created");
            }
            target = MediaSaveTarget.createUniqueFile(folder, request.fileName);
            try (InputStream input = MediaSaveTarget.openSource(request.source); OutputStream output = new FileOutputStream(target)) {
                copy(input, output);
            }
        } catch (IOException error) {
            if (target != null) {
                // A partial copy is of no use; remove it if possible.
                //noinspection ResultOfMethodCallIgnored
                target.delete();
            }
            throw new SaveFailure(ERROR_IO, "The file could not be saved", error);
        }

        Context context = getContext();
        if (request.collection == MediaSaveTarget.Collection.DOWNLOADS) {
            DownloadManager downloads = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
            if (downloads != null) {
                long id;
                try {
                    id = downloads.addCompletedDownload(
                        target.getName(),
                        target.getName(),
                        true,
                        request.mimeType,
                        target.getAbsolutePath(),
                        target.length(),
                        false
                    );
                } catch (RuntimeException error) {
                    // Not listed in Downloads, so the copy would be hard to
                    // find; remove it and report the failure.
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    throw new SaveFailure(ERROR_IO, "The file could not be added to Downloads", error);
                }
                Uri uri = downloads.getUriForDownloadedFile(id);
                call.resolve(result(uri != null ? uri : Uri.fromFile(target), request.collection));
                return;
            }
        }
        File saved = target;
        MediaScannerConnection.scanFile(
            context,
            new String[] { saved.getAbsolutePath() },
            new String[] { request.mimeType },
            (path, uri) -> call.resolve(result(uri != null ? uri : Uri.fromFile(saved), request.collection))
        );
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        output.flush();
    }

    private static JSObject result(Uri uri, MediaSaveTarget.Collection collection) {
        JSObject result = new JSObject();
        result.put("uri", uri.toString());
        result.put("collection", collection.jsName);
        return result;
    }
}
