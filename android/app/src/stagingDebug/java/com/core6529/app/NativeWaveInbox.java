package com.core6529.app;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * One staging activity, owned by the native account service on its UI lane.
 * No links, renderer messages, raw notification fields or session setters.
 */
final class NativeWaveInbox {
    enum Route { WEB, NATIVE }
    enum Origin { DIRECT, FIRST_DOCUMENT }

    interface Accounts {
        // Fresh identity on every transition, even a return to the same account.
        // Null unless the native login/renewal and persistence have both committed.
        Object current();
    }

    interface Delivery extends AutoCloseable {
        // Same immutable object for the lifetime of one Core Delivery.binding().
        WaveReader.Selection current();
        @Override void close();
    }

    interface Window {
        boolean live();
        void openVerifiedNotification(WaveReader.Selection selection, long received, Origin origin);
    }

    interface Screen {
        void revoke();
        default long documentRevision() { return 0; }
        Window captureDirectAccount(Runnable onRevoke);
    }

    /** Created once by the native event owner. Claims are spent even on refusal. */
    static final class Claim {
        private final Object account;
        private final long received;
        private final Origin origin;
        private Supplier<Delivery> start;

        Claim(Object account, long received, Origin origin, Supplier<Delivery> start) {
            this.origin = Objects.requireNonNull(origin);
            this.received = received;
            this.account = account;
            this.start = Objects.requireNonNull(start);
        }

        private Supplier<Delivery> take() {
            Supplier<Delivery> pending = start;
            start = null;
            return pending;
        }
    }

    private final Accounts accounts;
    private final Screen screen;
    private final Thread ui = Thread.currentThread();
    private Pending active;
    private long revision;

    NativeWaveInbox(Accounts accounts, Screen screen) {
        this.accounts = Objects.requireNonNull(accounts);
        this.screen = Objects.requireNonNull(screen);
    }

    private void checkThread() {
        if (Thread.currentThread() != ui) throw new IllegalStateException("Native UI lane required");
    }

    long documentRevision() {
        checkThread();
        return screen.documentRevision();
    }

    private final class Pending {
        final Object account;
        Window window;
        Delivery delivery;
        WaveReader.Selection selection;

        Pending(Object account) { this.account = account; }

        boolean live() {
            return account != null && active == this && account == accounts.current()
                && window != null && window.live() && active == this;
        }

        void retired() {
            checkThread();
            if (active == this) active = null;
            Delivery old = delivery;
            delivery = null;
            if (old != null) old.close();
        }
    }

    /** Called before account changes, sign-out, lock and host teardown. */
    void revoke() {
        checkThread();
        revision++;
        Pending old = active;
        active = null;
        try {
            screen.revoke();
        } finally {
            if (old != null) old.retired();
        }
    }

    /**
     * Only null means an event that was never claimed, e.g. an ordinary web link.
     * For a claimed tap, defer parsing and Capture.tap until the old operation has
     * been cancelled and a focused document has been captured. Never dispatch to
     * the website after a native refusal, cancellation or timeout.
     */
    Route receive(Claim claim) {
        checkThread();
        Supplier<Delivery> start = claim == null ? null : claim.take();
        long expected = revision + 1;
        revoke();
        if (claim == null) return Route.WEB;
        if (start == null || claim.account == null || accounts.current() != claim.account ||
                revision != expected)
            return Route.NATIVE;

        Pending pending = new Pending(claim.account);
        active = pending;
        boolean opened = false;
        try {
            pending.window = screen.captureDirectAccount(pending::retired);
            if (!pending.live()) return Route.NATIVE;
            pending.delivery = start.get();
            if (!pending.live() || pending.delivery == null) return Route.NATIVE;
            pending.selection = pending.delivery.current();
            if (pending.selection == null || pending.selection.route() == null ||
                    selected() != pending.selection) return Route.NATIVE;
            pending.window.openVerifiedNotification(pending.selection, claim.received, claim.origin);
            opened = true;
            return Route.NATIVE;
        } finally {
            if (!opened) {
                if (active == pending) revoke();
                else pending.retired();
            }
        }
    }

    WaveReader.Selection selected() {
        checkThread();
        Pending p = active;
        if (p == null || p.selection == null) return null;
        if (p.live() && p.delivery.current() == p.selection && p.live()) return p.selection;
        if (active == p) revoke();
        return null;
    }
}
