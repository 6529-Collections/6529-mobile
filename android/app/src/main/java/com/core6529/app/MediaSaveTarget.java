package com.core6529.app;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Decisions for {@link MediaSavePlugin} that do not need Android: which
 * shared collection a file belongs in, its saved name and the cache file it
 * is copied from. Kept separate so they can be unit tested on the JVM.
 */
final class MediaSaveTarget {

    /** Where a saved file lands; the name is what the website receives. */
    enum Collection {
        IMAGES("images"),
        VIDEOS("videos"),
        DOWNLOADS("downloads");

        final String jsName;

        Collection(String jsName) {
            this.jsName = jsName;
        }
    }

    static final String OPAQUE_MIME_TYPE = "application/octet-stream";
    static final String DEFAULT_FILE_NAME = "download";

    /**
     * The folder of the app cache where the website writes the files it
     * shares or saves (SHARE_CACHE_FOLDER in its capacitorBlobDownload
     * helpers). MediaSave copies files only from here.
     */
    static final String SHARE_FOLDER = "share-temp";

    /**
     * Android file names are limited to 255 bytes. This leaves room for an
     * added extension and the " (1)" MediaStore appends to a taken name.
     */
    static final int MAX_FILE_NAME_BYTES = 200;

    private static final String SVG_MIME_TYPE = "image/svg+xml";

    private MediaSaveTarget() {}

    /**
     * Gallery apps show raster images and videos. SVG is markup that most
     * gallery apps cannot show, so it and every other type go to Downloads.
     */
    static Collection collectionFor(String mimeType) {
        if (mimeType == null) {
            return Collection.DOWNLOADS;
        }
        if (mimeType.startsWith("image/") && !SVG_MIME_TYPE.equals(mimeType)) {
            return Collection.IMAGES;
        }
        if (mimeType.startsWith("video/")) {
            return Collection.VIDEOS;
        }
        return Collection.DOWNLOADS;
    }

    /**
     * The declared type without parameters, lower case, or null when it says
     * nothing about the format (missing, malformed or octet-stream), so the
     * caller can fall back to the file name's extension.
     */
    static String normalizeMimeType(String declared) {
        if (declared == null) {
            return null;
        }
        int parameters = declared.indexOf(';');
        String type = (parameters >= 0 ? declared.substring(0, parameters) : declared).trim().toLowerCase(Locale.ROOT);
        int slash = type.indexOf('/');
        if (slash <= 0 || slash == type.length() - 1 || type.indexOf('/', slash + 1) >= 0 || OPAQUE_MIME_TYPE.equals(type)) {
            return null;
        }
        return type;
    }

    /** The lower-case extension after the last dot, or null. */
    static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0 || dot == fileName.length() - 1) {
            return null;
        }
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return extension.matches("[a-z0-9]{1,10}") ? extension : null;
    }

    /**
     * A single safe file name: no folders, control or reserved characters,
     * no leading dots, at most {@link #MAX_FILE_NAME_BYTES} bytes in UTF-8
     * with the extension kept. Shortening never splits a character.
     */
    static String sanitizeFileName(String fileName) {
        String cleaned = fileName == null
            ? ""
            : fileName
                .replaceAll("[\\p{Cc}\\p{Cf}]", "")
                .replaceAll("[/\\\\:*?\"<>|]", "_")
                .trim()
                .replaceAll("^[.\\s]+", "")
                .replaceAll("[.\\s]+$", "");
        if (cleaned.isEmpty()) {
            return DEFAULT_FILE_NAME;
        }
        if (utf8Length(cleaned) <= MAX_FILE_NAME_BYTES) {
            return cleaned;
        }
        String extension = extensionOf(cleaned);
        // An extension is at most ten ASCII letters or digits.
        String suffix = extension == null ? "" : "." + extension;
        String base = extension == null ? cleaned : cleaned.substring(0, cleaned.length() - suffix.length());
        int budget = MAX_FILE_NAME_BYTES - suffix.length();
        StringBuilder kept = new StringBuilder();
        int used = 0;
        for (int index = 0; index < base.length(); ) {
            int codePoint = base.codePointAt(index);
            int bytes = utf8Length(codePoint);
            if (used + bytes > budget) {
                break;
            }
            kept.appendCodePoint(codePoint);
            used += bytes;
            index += Character.charCount(codePoint);
        }
        String shortened = kept.toString().replaceAll("[.\\s]+$", "");
        return (shortened.isEmpty() ? DEFAULT_FILE_NAME : shortened) + suffix;
    }

    static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static int utf8Length(int codePoint) {
        if (codePoint < 0x80) {
            return 1;
        }
        if (codePoint < 0x800) {
            return 2;
        }
        return codePoint < 0x10000 ? 3 : 4;
    }

    /** Adds {@code extension} unless the name already has an extension. */
    static String withExtension(String fileName, String extension) {
        if (extension == null || extension.isEmpty() || extensionOf(fileName) != null) {
            return fileName;
        }
        return fileName + "." + extension;
    }

    /**
     * The file the website asks to save, as a {@code file:} URI or an
     * absolute path. MediaSave itself copies only regular files inside
     * {@code folder} (the cache's {@link #SHARE_FOLDER}), after resolving
     * links and {@code ..}. This is defence in depth, not an app boundary:
     * other plugins in the app, such as Filesystem, can read files elsewhere.
     */
    static File resolveCacheFile(String path, File folder) throws IOException {
        if (path == null || path.isEmpty()) {
            throw new IOException("No file path was given");
        }
        Path candidate;
        try {
            if (path.startsWith("/")) {
                candidate = new File(path).toPath();
            } else {
                URI uri = new URI(path);
                if (!"file".equalsIgnoreCase(uri.getScheme())) {
                    throw new IOException("Only file paths can be saved");
                }
                if (
                    uri.isOpaque() ||
                    uri.getRawAuthority() != null ||
                    uri.getRawQuery() != null ||
                    uri.getRawFragment() != null ||
                    uri.getPath() == null
                ) {
                    throw new IOException("Only plain file paths can be saved");
                }
                // getPath() decodes %-escapes as UTF-8 and keeps characters
                // that were not escaped, for both file:///data/... (what the
                // Filesystem plugin returns) and file:/data/... URIs.
                // Paths.get(URI) mishandles unescaped non-ASCII names.
                candidate = new File(uri.getPath()).toPath();
            }
        } catch (URISyntaxException | IllegalArgumentException error) {
            throw new IOException("The file path is not valid", error);
        }
        // Real paths follow every link and remove "." and "..", so the
        // comparison sees where the file actually is.
        Path file;
        Path root;
        try {
            file = candidate.toRealPath();
            root = folder.toPath().toRealPath();
        } catch (IOException error) {
            throw new IOException("The file to save does not exist", error);
        }
        // Compares whole path segments, so "share-temp-x" is not inside.
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IOException("Only files in the app's share folder can be saved");
        }
        if (!Files.isRegularFile(file)) {
            throw new IOException("The file to save does not exist");
        }
        return file.toFile();
    }

    /**
     * Opens a file returned by {@link #resolveCacheFile} for copying without
     * following a link, so a link swapped in after the check is refused.
     */
    static InputStream openSource(File source) throws IOException {
        return Files.newInputStream(source.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /**
     * Claims a new file named {@code fileName} in {@code directory}, adding
     * " (1)", " (2)" and so on before the extension when the name is taken,
     * the way MediaStore names duplicates.
     */
    static File createUniqueFile(File directory, String fileName) throws IOException {
        String extension = extensionOf(fileName);
        String suffix = extension == null ? "" : "." + extension;
        String base = fileName.substring(0, fileName.length() - suffix.length());
        for (int attempt = 0; attempt < 1000; attempt++) {
            String candidate = attempt == 0 ? fileName : base + " (" + attempt + ")" + suffix;
            File file = new File(directory, candidate);
            if (file.createNewFile()) {
                return file;
            }
        }
        throw new IOException("No free file name for " + fileName);
    }
}
