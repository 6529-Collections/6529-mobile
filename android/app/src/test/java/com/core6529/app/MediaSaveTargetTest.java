package com.core6529.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNoException;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.After;
import org.junit.Test;

public class MediaSaveTargetTest {

    private final List<Path> tempFolders = new ArrayList<>();

    private File newTempFolder(String prefix) throws IOException {
        Path folder = Files.createTempDirectory(prefix);
        tempFolders.add(folder);
        return folder.toFile();
    }

    /** Deletes the test folders; links are removed without following them. */
    @After
    public void deleteTempFolders() throws IOException {
        for (Path folder : tempFolders) {
            try (Stream<Path> paths = Files.walk(folder)) {
                paths.sorted(Comparator.reverseOrder()).forEach((path) -> path.toFile().delete());
            }
        }
        tempFolders.clear();
    }

    @Test
    public void imagesAndVideosGoToTheGalleryAndEverythingElseToDownloads() {
        assertEquals(MediaSaveTarget.Collection.IMAGES, MediaSaveTarget.collectionFor("image/png"));
        assertEquals(MediaSaveTarget.Collection.IMAGES, MediaSaveTarget.collectionFor("image/gif"));
        assertEquals(MediaSaveTarget.Collection.VIDEOS, MediaSaveTarget.collectionFor("video/mp4"));
        assertEquals(MediaSaveTarget.Collection.DOWNLOADS, MediaSaveTarget.collectionFor("image/svg+xml"));
        assertEquals(MediaSaveTarget.Collection.DOWNLOADS, MediaSaveTarget.collectionFor("text/csv"));
        assertEquals(MediaSaveTarget.Collection.DOWNLOADS, MediaSaveTarget.collectionFor("application/octet-stream"));
        assertEquals(MediaSaveTarget.Collection.DOWNLOADS, MediaSaveTarget.collectionFor(null));
        assertEquals("images", MediaSaveTarget.Collection.IMAGES.jsName);
        assertEquals("videos", MediaSaveTarget.Collection.VIDEOS.jsName);
        assertEquals("downloads", MediaSaveTarget.Collection.DOWNLOADS.jsName);
    }

    @Test
    public void normalizesDeclaredTypesAndIgnoresOpaqueOrMalformedOnes() {
        assertEquals("image/jpeg", MediaSaveTarget.normalizeMimeType(" Image/JPEG "));
        assertEquals("text/csv", MediaSaveTarget.normalizeMimeType("text/csv; charset=utf-8"));
        assertNull(MediaSaveTarget.normalizeMimeType("application/octet-stream"));
        assertNull(MediaSaveTarget.normalizeMimeType(""));
        assertNull(MediaSaveTarget.normalizeMimeType("image"));
        assertNull(MediaSaveTarget.normalizeMimeType("image/"));
        assertNull(MediaSaveTarget.normalizeMimeType("a/b/c"));
        assertNull(MediaSaveTarget.normalizeMimeType(null));
    }

    @Test
    public void readsTheLastExtension() {
        assertEquals("png", MediaSaveTarget.extensionOf("photo.final.PNG"));
        assertNull(MediaSaveTarget.extensionOf("photo"));
        assertNull(MediaSaveTarget.extensionOf("photo."));
        assertNull(MediaSaveTarget.extensionOf(".hidden"));
        assertNull(MediaSaveTarget.extensionOf("archive.tar-gz"));
    }

    @Test
    public void keepsFileNamesToOneSafeName() {
        assertEquals("a_b_c.png", MediaSaveTarget.sanitizeFileName("a/b\\c.png"));
        assertEquals("evil.jpg", MediaSaveTarget.sanitizeFileName("..evil.jpg"));
        assertEquals("name.jpg", MediaSaveTarget.sanitizeFileName("na\u0000me\u202e.jpg"));
        assertEquals("download", MediaSaveTarget.sanitizeFileName(" . "));
        assertEquals("download", MediaSaveTarget.sanitizeFileName(null));
    }

    @Test
    public void limitsFileNamesByBytesWithoutSplittingCharacters() {
        String ascii = MediaSaveTarget.sanitizeFileName(repeat("x", 300) + ".mp4");
        assertEquals(MediaSaveTarget.MAX_FILE_NAME_BYTES, MediaSaveTarget.utf8Length(ascii));
        assertTrue(ascii.endsWith("x.mp4"));

        // Three bytes per character: 120 characters would be 360 bytes.
        String cjk = MediaSaveTarget.sanitizeFileName(repeat("\u5199", 120) + ".png");
        assertTrue(MediaSaveTarget.utf8Length(cjk) <= MediaSaveTarget.MAX_FILE_NAME_BYTES);
        assertTrue(cjk.endsWith("\u5199.png"));
        assertEquals(cjk, new String(cjk.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));

        // Four bytes and two UTF-16 units per emoji; none may be cut in half.
        String emoji = MediaSaveTarget.sanitizeFileName(repeat("\uD83D\uDE00", 80) + ".gif");
        assertTrue(MediaSaveTarget.utf8Length(emoji) <= MediaSaveTarget.MAX_FILE_NAME_BYTES);
        assertTrue(emoji.endsWith("\uD83D\uDE00.gif"));
        assertEquals(emoji, new String(emoji.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));

        assertEquals("caf\u00e9.txt", MediaSaveTarget.sanitizeFileName("caf\u00e9.txt"));
    }

    @Test
    public void addsAnExtensionOnlyWhenTheNameHasNone() {
        assertEquals("photo.jpg", MediaSaveTarget.withExtension("photo", "jpg"));
        assertEquals("photo.png", MediaSaveTarget.withExtension("photo.png", "jpg"));
        assertEquals("photo", MediaSaveTarget.withExtension("photo", null));
    }

    @Test
    public void acceptsOnlyExistingFilesInsideTheShareFolder() throws IOException {
        File root = newTempFolder("media-save");
        File cache = new File(root, "cache");
        File shareFolder = new File(cache, MediaSaveTarget.SHARE_FOLDER);
        assertTrue(shareFolder.mkdirs());
        File cached = write(new File(shareFolder, "1700000000000-photo \u00e9.png"), "png");
        File outside = write(new File(root, "secrets.xml"), "secret");
        File elsewhereInCache = write(new File(cache, "other.png"), "png");

        File real = cached.toPath().toRealPath().toFile();
        assertEquals(real, MediaSaveTarget.resolveCacheFile(cached.toURI().toString(), shareFolder));
        // A bare absolute path is accepted too (Android paths start with "/").
        if (cached.getAbsolutePath().startsWith("/")) {
            assertEquals(real, MediaSaveTarget.resolveCacheFile(cached.getAbsolutePath(), shareFolder));
            assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(outside.getAbsolutePath(), shareFolder));
        }
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(outside.toURI().toString(), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(elsewhereInCache.toURI().toString(), shareFolder));
        File escape = new File(shareFolder, ".." + File.separator + ".." + File.separator + "secrets.xml");
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(escape.toURI().toString(), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(new File(shareFolder, "missing.png").toURI().toString(), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(shareFolder.toURI().toString(), shareFolder));
        String encodedEscape = shareFolder.toURI().toString() + "%2e%2e/%2e%2e/secrets.xml";
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(encodedEscape, shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(cached.toURI().toString() + "%00.txt", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile("/data/x\u0000.png", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile("file://host/data/photo.png", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(fileUri(outside, false), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(fileUri(elsewhereInCache, true), shareFolder));
        String tripleSlashEscape = fileUri(shareFolder, false) + "/%2e%2e/%2e%2e/secrets.xml";
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(tripleSlashEscape, shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(fileUri(cached, true) + "?x=1", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(fileUri(cached, true) + "#x", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile("file:relative/photo.png", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile("content://media/external/images/1", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile("", shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(null, shareFolder));
    }

    @Test
    public void acceptsNonAsciiNamesInEitherFileUriForm() throws IOException {
        File root = newTempFolder("media-save-cjk");
        File shareFolder = new File(new File(root, "cache"), MediaSaveTarget.SHARE_FOLDER);
        assertTrue(shareFolder.mkdirs());
        // U+5199 is E5 86 99 in UTF-8.
        File cjk = write(new File(shareFolder, "1700000000000-\u5199.png"), "png");
        File real = cjk.toPath().toRealPath().toFile();

        // The Filesystem plugin returns file:/// URIs with names escaped.
        String encoded = fileUri(cjk, true);
        assertTrue(encoded.startsWith("file:///"));
        assertTrue(encoded.endsWith("-%E5%86%99.png"));
        assertEquals(real, MediaSaveTarget.resolveCacheFile(encoded, shareFolder));

        // The same URI with the name left unescaped.
        String raw = fileUri(cjk, false);
        assertTrue(raw.endsWith("-\u5199.png"));
        assertEquals(real, MediaSaveTarget.resolveCacheFile(raw, shareFolder));

        // And the file:/ form that File.toURI() produces.
        assertEquals(real, MediaSaveTarget.resolveCacheFile(cjk.toURI().toString(), shareFolder));
    }

    @Test
    public void refusesSiblingFoldersThatShareTheNamePrefix() throws IOException {
        File root = newTempFolder("media-save-sibling");
        File cache = new File(root, "cache");
        File shareFolder = new File(cache, MediaSaveTarget.SHARE_FOLDER);
        assertTrue(shareFolder.mkdirs());
        File shareSibling = new File(cache, MediaSaveTarget.SHARE_FOLDER + "-x");
        File cacheSibling = new File(new File(root, "cache-x"), MediaSaveTarget.SHARE_FOLDER);
        assertTrue(shareSibling.mkdirs());
        assertTrue(cacheSibling.mkdirs());
        File inShareSibling = write(new File(shareSibling, "photo.png"), "png");
        File inCacheSibling = write(new File(cacheSibling, "photo.png"), "png");

        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(inShareSibling.toURI().toString(), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(inCacheSibling.toURI().toString(), shareFolder));
    }

    @Test
    public void refusesLinksInTheShareFolderThatPointOutsideIt() throws IOException {
        File root = newTempFolder("media-save-link");
        File shareFolder = new File(new File(root, "cache"), MediaSaveTarget.SHARE_FOLDER);
        assertTrue(shareFolder.mkdirs());
        File secret = write(new File(root, "secrets.xml"), "secret");
        File linkedFolder = newTempFolder("media-save-link-target");
        File link = new File(shareFolder, "photo.png");
        File folderLink = new File(shareFolder, "nested");
        try {
            Files.createSymbolicLink(link.toPath(), secret.toPath());
            Files.createSymbolicLink(folderLink.toPath(), linkedFolder.toPath());
        } catch (IOException | UnsupportedOperationException | SecurityException error) {
            // Creating links needs extra rights on some systems (Windows).
            assumeNoException(error);
        }
        File throughFolderLink = write(new File(linkedFolder, "photo.png"), "png");

        assertTrue(Files.isSymbolicLink(link.toPath()));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(link.toURI().toString(), shareFolder));
        assertThrows(IOException.class, () -> MediaSaveTarget.resolveCacheFile(fileUri(link, true), shareFolder));
        // A link swapped in after the check is not followed when copying.
        assertThrows(IOException.class, () -> MediaSaveTarget.openSource(link).close());
        assertThrows(
            IOException.class,
            () -> MediaSaveTarget.resolveCacheFile(new File(folderLink, throughFolderLink.getName()).toURI().toString(), shareFolder)
        );
    }

    @Test
    public void numbersDuplicateNamesBeforeTheExtension() throws IOException {
        File folder = newTempFolder("media-save-unique");

        assertEquals("clip.mp4", MediaSaveTarget.createUniqueFile(folder, "clip.mp4").getName());
        assertEquals("clip (1).mp4", MediaSaveTarget.createUniqueFile(folder, "clip.mp4").getName());
        assertEquals("clip (2).mp4", MediaSaveTarget.createUniqueFile(folder, "clip.mp4").getName());
        assertEquals("notes", MediaSaveTarget.createUniqueFile(folder, "notes").getName());
        assertEquals("notes (1)", MediaSaveTarget.createUniqueFile(folder, "notes").getName());
    }

    /**
     * A file:/// URI like the ones the Filesystem plugin returns, with
     * non-ASCII bytes, spaces and "%" escaped or, when {@code escape} is
     * false, left as they are.
     */
    private static String fileUri(File file, boolean escape) {
        String path = file.getAbsolutePath().replace(File.separatorChar, '/');
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        if (!escape) {
            return "file://" + path;
        }
        StringBuilder uri = new StringBuilder("file://");
        for (byte value : path.getBytes(StandardCharsets.UTF_8)) {
            int unsigned = value & 0xff;
            if (unsigned >= 0x80 || unsigned == ' ' || unsigned == '%') {
                uri.append(String.format("%%%02X", unsigned));
            } else {
                uri.append((char) unsigned);
            }
        }
        return uri.toString();
    }

    private static File write(File file, String content) throws IOException {
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static String repeat(String value, int times) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < times; i++) {
            builder.append(value);
        }
        return builder.toString();
    }
}
