package com.core6529.app;

import java.util.Objects;
import java.util.function.Supplier;

/** One app-owned direct session. No raw notification payload or account setter. */
final class NativeAccountSlot implements WaveTapQueue.Source {
    interface Owner {
        // Stable identity only after AccountOwner accepts the persisted selection.
        // Replacing or disconnecting an account retires that identity permanently.
        Object saved();
        // Fresh authenticated scene identity. Null while locked, pending or backgrounded.
        Object scene();
        // Synchronously interrupt Core. Re-entry requires a fresh foreground authorization.
        void interrupt();
    }

    /** Exactly one native event, already assigned to this publisher instead of the web. */
    static final class OwnedTap {
        private final Object saved;
        private Supplier<WaveTapQueue.Handle> open;

        OwnedTap(Object saved, Supplier<WaveTapQueue.Handle> open) {
            this.saved = Objects.requireNonNull(saved);
            this.open = Objects.requireNonNull(open);
        }
    }

    private final Owner owner;
    private final Thread lane = Thread.currentThread();
    private boolean attached;
    private boolean resumed;
    private boolean invalidating;
    private boolean disabled;
    private Object invalidated;
    private Object previousScene;
    private Object observedScene;
    private long revision;
    private long accountEpoch;

    NativeAccountSlot(Owner owner) { this.owner = Objects.requireNonNull(owner); }

    private void check() {
        if (lane != Thread.currentThread()) throw new IllegalStateException("Wrong owner lane");
    }

    void attached() {
        check();
        if (attached) throw new IllegalStateException("Invalid native attachment");
        attached = true;
    }

    void disable(Runnable revoke) {
        check();
        disabled = true;
        interrupt(revoke, true, true);
    }

    void resume() {
        check();
        if (!disabled && attached && !invalidating) resumed = true;
    }

    void interrupt(Runnable revoke, boolean detach, boolean changing) {
        check();
        if (detach) attached = false;
        resumed = false;
        revision++;
        if (changing) accountEpoch++;
        if (observedScene != null) previousScene = observedScene;
        observedScene = null;
        if (invalidating) {
            if (changing) disabled = true;
            return;
        }
        invalidating = true;
        try {
            try {
                if (changing) {
                    Object prior = owner.saved();
                    if (prior != null) invalidated = prior;
                }
            } finally {
                try {
                    revoke.run();
                } finally {
                    owner.interrupt();
                }
            }
        } catch (RuntimeException failure) {
            // Do not resume an owner whose invalidation could not be confirmed.
            disabled = true;
        } finally {
            invalidating = false;
        }
    }

    @Override public Object session() {
        check();
        long attempt = revision;
        if (!attached || disabled || invalidating) return null;
        Object saved;
        try {
            saved = owner.saved();
        } catch (RuntimeException failure) {
            disabled = true;
            return null;
        }
        return revision == attempt && saved != invalidated ? saved : null;
    }

    @Override public Object current() {
        check();
        long attempt = revision;
        Object saved = session();
        if (!resumed || saved == null) return null;
        Object scene;
        try {
            scene = owner.scene();
        } catch (RuntimeException failure) {
            disabled = true;
            return null;
        }
        if (scene == null || scene == previousScene || session() != saved || revision != attempt || !resumed)
            return null;
        observedScene = scene;
        return scene;
    }

    Supplier<WaveTapQueue.Handle> take(OwnedTap tap) {
        check();
        if (tap == null || tap.open == null) return null;
        Supplier<WaveTapQueue.Handle> open = tap.open;
        tap.open = null;
        if (session() != tap.saved) return null;
        long epoch = accountEpoch;
        return new Supplier<WaveTapQueue.Handle>() {
            private boolean spent;
            @Override public WaveTapQueue.Handle get() {
                check();
                if (spent) return null;
                spent = true;
                long attempt = revision;
                Object scene = current();
                if (epoch != accountEpoch || scene == null || session() != tap.saved || revision != attempt) return null;
                WaveTapQueue.Handle handle = open.get();
                if (handle == null) return null;
                boolean accepted = false;
                try {
                    accepted = scene == current() && tap.saved == session() && revision == attempt;
                    return accepted ? handle : null;
                } finally {
                    if (!accepted) handle.close();
                }
            }
        };
    }
}
