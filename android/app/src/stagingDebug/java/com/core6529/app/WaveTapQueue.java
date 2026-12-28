package com.core6529.app;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/** One local notification slot per native owner, confined to the main thread. */
final class WaveTapQueue {
    interface Source extends NativeWaveInbox.Accounts {
        // Opaque persisted account revision. Null on pending save, logout or switch.
        // current() is the separate, shorter-lived foreground scene identity.
        Object session();
    }

    /** A retained Core Delivery in the same native library as the two JNI methods. */
    interface Handle extends AutoCloseable {
        long operation();
        byte[] frame();
        boolean current();
        @Override void close();
    }

    private static final class Reservation {
        final String action = "com.core6529.app.WAVE." + UUID.randomUUID();
        final Object session;
        final Supplier<Handle> open;

        Reservation(Object session, Supplier<Handle> open) {
            this.session = session;
            this.open = open;
        }
    }

    private final Thread lane = Thread.currentThread();
    private final Source source;
    private Reservation parked;
    private Reservation posted;
    private Reservation waiting;
    private NativeWaveInbox recipient;
    private long received;
    private long revision;
    private long posting;
    private long document;

    WaveTapQueue(Source source) { this.source = Objects.requireNonNull(source); }

    private void checkThread() {
        if (Thread.currentThread() != lane) throw new IllegalStateException("Wrong owner lane");
    }

    String reserve(Supplier<Handle> open) {
        cancelPosted();
        long attempt = posting;
        Object session = source.session();
        if (session == null || open == null || attempt != posting) return null;
        posted = new Reservation(session, open);
        return posted.action;
    }

    boolean matchesPosted(String action) {
        checkThread();
        return posted != null && posted.action.equals(action);
    }

    // Posting does not express intent to interrupt a reader. Actual taps,
    // account changes and scene revocation still retire that delivery.
    void cancelPosted() {
        checkThread();
        posting++;
        posted = waiting = parked = null;
        recipient = null;
    }

    void cancel() {
        cancelPosted();
        revision++;
    }

    void pause(NativeWaveInbox inbox) {
        checkThread();
        revision++;
        if (recipient == inbox) {
            waiting = parked = null;
            recipient = null;
        }
        inbox.revoke();
    }

    // No notification payload is read from Android. A web event can cancel an
    // outstanding reader but can never exercise a local reservation.
    NativeWaveInbox.Route arrive(NativeWaveInbox inbox, boolean owned, String action, long now) {
        checkThread();
        long attempt = ++revision;
        long reserved = posting;
        long original = inbox.documentRevision();
        waiting = parked = null;
        recipient = null;
        Reservation prior = posted;
        boolean matched = owned && matchesPosted(action);
        if (matched) posted = null;
        inbox.revoke();
        if (!owned) return NativeWaveInbox.Route.WEB;
        if (matched && prior.session == source.session() && attempt == revision && reserved == posting) {
            waiting = prior;
            recipient = inbox;
            received = now;
            document = original;
        }
        return NativeWaveInbox.Route.NATIVE;
    }

    // The reservation itself is the ticket. Two launches may have the same timestamp.
    Object park(NativeWaveInbox inbox) {
        checkThread();
        if (recipient != inbox || parked != null) return null;
        parked = waiting;
        return parked;
    }

    boolean pending(NativeWaveInbox inbox, Object saved, long start, Object ticket) {
        checkThread();
        return recipient == inbox && waiting != null && waiting == ticket && waiting == parked &&
            waiting.session == saved && received == start;
    }

    void discard(NativeWaveInbox inbox, Object ticket) {
        checkThread();
        if (recipient == inbox && ticket != null && waiting == ticket && waiting == parked)
            pause(inbox);
    }

    // Only this first verified navigation may advance the recorded document.
    boolean continueLaunch(NativeWaveInbox inbox, Object saved, Object scene, long start,
                           long now, long verified, Object ticket) {
        checkThread();
        if (scene == null || source.current() != scene || source.session() != saved ||
                !pending(inbox, saved, start, ticket) || verified != inbox.documentRevision()) {
            discard(inbox, ticket);
            return false;
        }
        parked = null;
        document = verified;
        resume(inbox, now, scene);
        return inbox.selected() != null;
    }

    // Called once at focused resume. Neither a later resume nor a fresh account
    // can recover an interrupted, expired or previously delivered action.
    void resume(NativeWaveInbox inbox, long now) {
        resume(inbox, now, null);
    }

    private void resume(NativeWaveInbox inbox, long now, Object expectedScene) {
        checkThread();
        if (recipient != inbox || waiting == null || waiting == parked) return;
        long reserved = posting;
        Reservation tap = waiting;
        long attempt = revision;
        waiting = null;
        recipient = null;
        if (document != inbox.documentRevision() || now < received || now - received >= WaveReader.TIMEOUT_MS ||
                tap.session != source.session()) return;
        Object scene = source.current();
        if (scene == null || (expectedScene != null && scene != expectedScene) ||
                revision != attempt || reserved != posting) return;
        // Only continueLaunch supplies a required scene after the first document.
        NativeWaveInbox.Origin origin = expectedScene == null
            ? NativeWaveInbox.Origin.DIRECT : NativeWaveInbox.Origin.FIRST_DOCUMENT;
        inbox.receive(new NativeWaveInbox.Claim(scene, received, origin, () -> {
            if (tap.session != source.session() || scene != source.current() || revision != attempt ||
                    reserved != posting || document != inbox.documentRevision()) return null;
            Handle handle = tap.open.get();
            if (handle == null) return null;
            boolean accepted = false;
            try {
                WaveReader.Selection selection = decode(handle.operation(), handle.frame());
                if (posting != reserved) return null;
                if (selection == null) return null;
                NativeWaveInbox.Delivery delivery = new NativeWaveInbox.Delivery() {
                    public WaveReader.Selection current() {
                        return tap.session == source.session() && handle.current() &&
                            revision == attempt ? selection : null;
                    }
                    public void close() { handle.close(); }
                };
                accepted = true;
                return delivery;
            } finally {
                if (!accepted) handle.close();
            }
        }));
    }

    // Inverse of Selection.route. No decoder can issue an operation; the native
    // reader still compares every byte to the armed job before showing consent.
    private static WaveReader.Selection decode(long id, byte[] frame) {
        if (frame == null || frame.length != 224 || frame[0] != 1) return null;
        int length = Byte.toUnsignedInt(frame[1]);
        if (length < 1 || length > 128) return null;
        ByteBuffer input = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN);
        long notification = input.getLong(2);
        long hint = input.getLong(10);
        String address = new String(frame, 18, 42, StandardCharsets.US_ASCII);
        String profile = new String(frame, 96, length, StandardCharsets.US_ASCII);
        UUID wave;
        try {
            wave = UUID.fromString(new String(frame, 60, 36, StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        WaveReader.Selection selection = new WaveReader.Selection(id, address, profile,
            notification, wave, hint == 0 ? null : hint);
        return Arrays.equals(frame, selection.route()) ? selection : null;
    }
}
