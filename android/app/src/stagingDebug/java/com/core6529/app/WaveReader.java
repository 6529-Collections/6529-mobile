package com.core6529.app;

import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Single-use main-thread state machine. Only the native owner can supply a selection. */
final class WaveReader implements AutoCloseable {
    static final long TIMEOUT_MS = 10_000;
    static final long MIN_CONFIRM_MS = 4_000;
    static final long MAX_SERIAL = 9_007_199_254_740_991L;

    // Each selection is a new object, even on a switch back to the same profile.
    // Retain the fields from the exact NativeTap that created this operation.
    static final class Selection {
        final long operation;
        final String address;
        final String profile;
        final long notification;
        final UUID wave;
        final Long hint;

        Selection(long operation, String address, String profile, long notification, UUID wave, Long hint) {
            this.operation = operation;
            this.address = address;
            this.profile = profile;
            this.notification = notification;
            this.wave = wave;
            this.hint = hint;
        }

        String destination(long confirmed) {
            if (route() == null || confirmed < 1 || confirmed > MAX_SERIAL ||
                    hint != null && hint != confirmed) return null;
            String path = "/waves/" + wave + (hint == null ? "" : "?serialNo=" + confirmed);
            String resolved = AppLinkDestination.resolve(AppLinkDestination.SCHEME + "://navigate" + path);
            return path.equals(resolved) ? "https://staging.6529.io" + resolved : null;
        }

        // Must match Core RouteV1. A missing hint is distinct from a zero hint.
        byte[] route() {
            if (operation < 1 || notification < 1 || notification >= MAX_SERIAL ||
                    wave == null || address == null || !address.matches("0x[0-9a-f]{40}") ||
                    profile == null || !profile.matches("[A-Za-z0-9_-]{1,128}") ||
                    hint != null && (hint < 1 || hint > MAX_SERIAL)) return null;
            return ByteBuffer.allocate(224).order(ByteOrder.LITTLE_ENDIAN)
                .put((byte)1).put((byte)profile.length()).putLong(notification)
                .putLong(hint == null ? 0L : hint)
                .put(address.getBytes(StandardCharsets.US_ASCII))
                .put(wave.toString().getBytes(StandardCharsets.US_ASCII))
                .put(profile.getBytes(StandardCharsets.US_ASCII)).array();
        }
    }

    interface Host {
        long elapsed();
        boolean current(Selection selection);
        boolean focused();
        long step(long operation, int action);
        void pollLater();
        void prompt(Long hint);
        void clear();
        void navigate(String url);
        // Release the native Delivery only after the final synchronous owner check.
        default void finished() {}
        default void expired() {}
        default void unavailable() {}
    }

    private enum Phase { PREPARE, PROMPT, TAPPED, REFOCUS, CONFIRM, CLOSED }

    private final Host host;
    private final Selection selection;
    private final long started;
    private final boolean continued;
    private long serial;
    private long tappedAt;
    private static final long REFOCUS_MS = 750;
    private Phase phase = Phase.PREPARE;

    WaveReader(Host host, Selection selection) {
        this(host, selection, host.elapsed());
    }

    // Waiting for the initial document and deciding share one deadline.
    WaveReader(Host host, Selection selection, long received) {
        this(host, selection, received, false);
    }

    WaveReader(Host host, Selection selection, long received, boolean continued) {
        this.host = host;
        this.selection = selection;
        started = received;
        this.continued = continued;
    }

    long timeLeft() {
        long now = host.elapsed();
        return started < 0 || now < started ? 0 : Math.max(0, TIMEOUT_MS - (now - started));
    }

    static boolean staging(String url) {
        if (url == null) return false;
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) &&
                ("staging.6529.io".equals(uri.getRawAuthority()) ||
                 "staging.6529.io:443".equals(uri.getRawAuthority()));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private boolean current() {
        // Reading the native owner can itself cross the deadline.
        return phase != Phase.CLOSED && selection.operation > 0 &&
            selection.notification > 0 && selection.notification < MAX_SERIAL &&
            selection.profile != null &&
            !selection.profile.trim().isEmpty() && selection.wave != null &&
            (selection.hint == null || selection.hint > 0 && selection.hint <= MAX_SERIAL) &&
            timeLeft() > 0 && host.current(selection) && timeLeft() > 0;
    }

    void tap(boolean ownFocusedDialog) {
        if (phase != Phase.PROMPT || !ownFocusedDialog || !current()) {
            close();
            return;
        }
        tappedAt = host.elapsed();
        phase = Phase.TAPPED;
    }

    void dismissed() {
        if (phase != Phase.TAPPED || !current()) {
            close();
            return;
        }
        phase = Phase.REFOCUS;
        host.pollLater();
    }

    void poll() {
        if (!current()) {
            close();
            return;
        }
        if (phase == Phase.REFOCUS) {
            // The activity can still lack focus after its own dialog disappears.
            // Wait only for this transition and never extend the original deadline.
            if (host.elapsed() - tappedAt >= REFOCUS_MS) {
                close();
            } else if (!host.focused()) {
                host.pollLater();
            } else if (timeLeft() > 0 && host.step(selection.operation, 2) == serial && current() && host.focused()) {
                phase = Phase.CONFIRM;
                host.pollLater();
            } else {
                close();
            }
            return;
        }
        if ((phase != Phase.PREPARE && phase != Phase.CONFIRM) || !host.focused()) {
            close();
            return;
        }
        long result = host.step(selection.operation, phase == Phase.PREPARE ? 1 : 3);
        if (result == 0) {
            host.pollLater();
        } else if (result < 1 || result > MAX_SERIAL || !current() || !host.focused() ||
                selection.hint != null && selection.hint != result) {
            close();
        } else if (phase == Phase.PREPARE) {
            if (continued && timeLeft() < MIN_CONFIRM_MS) {
                close();
                return;
            }
            serial = result;
            phase = Phase.PROMPT;
            host.prompt(selection.hint);
        } else {
            finish(result == serial ? selection.destination(result) : null);
        }
    }

    @Override
    public void close() {
        finish(null);
    }

    private void finish(String target) {
        if (phase == Phase.CLOSED) return;
        // Approval is still pending while the dialog closes, the window
        // regains focus and Core confirms. None starts a new deadline.
        Phase last = phase;
        phase = Phase.CLOSED;
        try {
            try {
                host.clear();
            } finally {
                if (selection.operation > 0) host.step(selection.operation, 0);
            }
            long now = host.elapsed();
            boolean expired = (continued || last != Phase.PREPARE) && (now - started >= TIMEOUT_MS ||
                last == Phase.REFOCUS && now - tappedAt >= REFOCUS_MS);
            if (expired && host.current(selection)) host.expired();
            if (continued && last == Phase.PREPARE && !expired && host.current(selection)) host.unavailable();
            if (!expired && target != null && host.current(selection) && host.focused() && timeLeft() > 0) host.navigate(target);
        } finally {
            host.finished();
        }
    }
}
