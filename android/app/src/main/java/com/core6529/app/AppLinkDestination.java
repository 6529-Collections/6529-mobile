package com.core6529.app;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

/**
 * Maps an app link (mobile6529://navigate/<path> or
 * mobile6529://share-connection?...) to a path on the app's own site, so a
 * cold start can load that page directly.
 *
 * It follows the website's deep link handler (getNativeLinkDestination and
 * getMobileDestination in the website repository) but is stricter: anything
 * unusual returns null, the app then starts at its normal URL, and the
 * website's handler still navigates once it has loaded. The result is always
 * a root-relative path; the caller puts it after the app's own origin, so a
 * link can never choose the host.
 */
final class AppLinkDestination {

    static final String SCHEME = BuildConfig.APP_URL_SCHEME;
    private static final String NAVIGATE = "navigate";
    private static final String SHARE_CONNECTION = "share-connection";
    private static final String SHARE_CONNECTION_PATH = "/accept-connection-sharing";

    // Routes the website never sends app links to (MOBILE_APP_EXCLUDED_ROUTES in its
    // helpers/mobileAppLinks.ts). Left to the website's handler.
    private static final String[] EXCLUDED_ROUTES = {
        "/open-mobile",
        "/access",
        "/restricted",
        "/accept-connection-sharing",
        "/app-wallets",
        "/tools/app-wallets",
        "/auth",
        "/api",
        "/tools/api",
    };

    // RFC 3986 path, query and fragment characters, percent escapes included.
    private static final Pattern PATH = Pattern.compile("(?:/(?:[A-Za-z0-9\\-._~!$&'()*+,;=:@]|%[0-9A-Fa-f]{2})*)+");
    private static final Pattern QUERY_OR_FRAGMENT = Pattern.compile("(?:[A-Za-z0-9\\-._~!$&'()*+,;=:@/?]|%[0-9A-Fa-f]{2})*");

    private AppLinkDestination() {}

    /**
     * @param link the link the app was opened with
     * @return the root-relative path, query and fragment to open, or null to
     *     leave the link to the website
     */
    static String resolve(String link) {
        if (link == null) {
            return null;
        }
        URI uri;
        try {
            uri = new URI(link);
        } catch (URISyntaxException e) {
            return null;
        }
        if (uri.isOpaque() || !SCHEME.equalsIgnoreCase(uri.getScheme())) {
            return null;
        }

        // The whole authority must be the scope: no user info, no port.
        String scope = uri.getRawAuthority();
        String rawPath = uri.getRawPath();
        String path;
        if (NAVIGATE.equals(scope)) {
            path = rawPath == null || rawPath.isEmpty() ? "/" : rawPath;
            if (!PATH.matcher(path).matches()) {
                return null;
            }
            String decodedPath = decode(path);
            if (decodedPath == null || !isSafePath(decodedPath) || isExcluded(decodedPath)) {
                return null;
            }
        } else if (SHARE_CONNECTION.equals(scope)) {
            if (rawPath != null && !rawPath.isEmpty() && !rawPath.equals("/")) {
                return null;
            }
            path = SHARE_CONNECTION_PATH;
        } else {
            return null;
        }

        String query = uri.getRawQuery();
        String fragment = uri.getRawFragment();
        if (!isValidQueryOrFragment(query) || !isValidQueryOrFragment(fragment)) {
            return null;
        }

        StringBuilder destination = new StringBuilder(path);
        if (query != null && !query.isEmpty()) {
            destination.append('?').append(query);
        }
        if (fragment != null && !fragment.isEmpty()) {
            destination.append('#').append(fragment);
        }
        return destination.toString();
    }

    private static boolean isValidQueryOrFragment(String value) {
        return value == null || (QUERY_OR_FRAGMENT.matcher(value).matches() && decode(value) != null);
    }

    // The decoded path must still be a single-slash, root-relative path
    // without backslashes, control characters or dot segments.
    private static boolean isSafePath(String path) {
        if (!path.startsWith("/") || path.startsWith("//") || path.indexOf('\\') >= 0) {
            return false;
        }
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                return false;
            }
        }
        for (String segment : path.split("/", -1)) {
            if (segment.equals(".") || segment.equals("..")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isExcluded(String path) {
        for (String route : EXCLUDED_ROUTES) {
            if (path.equals(route) || path.startsWith(route + "/")) {
                return true;
            }
        }
        return false;
    }

    /** Percent-decodes as UTF-8 ("+" stays "+"); null for malformed input. */
    private static String decode(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) {
                    return null;
                }
                int high = Character.digit(value.charAt(i + 1), 16);
                int low = Character.digit(value.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    return null;
                }
                bytes.write((high << 4) | low);
                i += 2;
            } else if (c < 0x80) {
                bytes.write(c);
            } else {
                return null;
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray()))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }
}
