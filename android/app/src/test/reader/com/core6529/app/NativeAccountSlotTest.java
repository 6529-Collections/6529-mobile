package com.core6529.app;

import static org.junit.Assert.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public final class NativeAccountSlotTest implements NativeAccountSlot.Owner {
    private final NativeAccountSlot slot = new NativeAccountSlot(this);
    private Object saved = new Object();
    private Object scene = new Object();
    private int opened;
    private int released;
    private int revoked;

    @Override public Object saved() { return saved; }
    @Override public Object scene() { return scene; }
    @Override public void interrupt() { revoked++; }

    private NativeAccountSlot.OwnedTap action(Runnable onOpen) {
        return new NativeAccountSlot.OwnedTap(saved, () -> {
            opened++;
            onOpen.run();
            return new WaveTapQueue.Handle() {
                @Override public long operation() { return 42; }
                @Override public byte[] frame() { return null; }
                @Override public boolean current() { return true; }
                @Override public void close() { released++; }
            };
        });
    }

    @Test public void detachedAndPendingCannotReserve() {
        assertNull(slot.take(action(() -> {})));
        slot.attached();
        slot.resume();
        NativeAccountSlot.OwnedTap tap = action(() -> {});
        saved = null;
        assertNull(slot.session());
        assertNull(slot.current());
        assertNull(slot.take(tap));
        assertEquals(0, opened);
    }

    @Test public void oneNativeEventIsSpentOnce() {
        slot.attached();
        slot.resume();
        var tap = action(() -> {});
        var open = slot.take(tap);
        assertNull(slot.take(tap));
        var delivery = open.get();
        assertNotNull(delivery);
        assertNull(open.get());
        delivery.close();
        assertEquals(1, opened);
        assertEquals(1, released);
    }

    @Test public void pauseCannotRevalidateOldScene() {
        slot.attached();
        slot.resume();
        assertSame(scene, slot.current());
        var open = slot.take(action(() -> {}));
        slot.interrupt(() -> {}, false, false);
        assertNull(slot.current());
        slot.resume();
        assertNull(slot.current());
        assertNull(open.get());
        scene = new Object();
        assertSame(scene, slot.current());
        assertNull(open.get());
        assertEquals(0, opened);
    }

    @Test public void switchRequiresNewPersistedGeneration() {
        slot.attached();
        slot.resume();
        var open = slot.take(action(() -> {}));
        slot.interrupt(() -> assertNull(slot.session()), false, true);
        slot.resume();
        assertNull(slot.session());
        saved = new Object();
        scene = new Object();
        assertSame(scene, slot.current());
        assertNull(open.get());
        assertEquals(0, opened);
    }

    @Test public void synchronousSwitchReleasesWithoutDispatch() {
        slot.attached();
        slot.resume();
        var open = slot.take(action(() -> slot.interrupt(() -> {}, false, true)));
        assertNull(open.get());
        assertNull(open.get());
        assertEquals(1, revoked);
        assertEquals(1, opened);
        assertEquals(1, released);
    }

    @Test public void unavailableOwnerStaysDisabledAfterRestart() {
        slot.attached();
        slot.resume();
        slot.interrupt(() -> { throw new IllegalStateException(); }, true, false);
        slot.attached();
        slot.resume();
        saved = new Object();
        scene = new Object();
        assertNull(slot.current());
        assertNull(slot.session());
        assertEquals(1, revoked);
    }

    @Test public void anotherActivityPermanentlyDisablesDelivery() {
        slot.attached();
        slot.resume();
        slot.disable(() -> {});
        slot.attached();
        slot.resume();
        assertNull(slot.take(action(() -> {})));
        assertNull(slot.session());
        assertEquals(1, revoked);
    }

    @Test public void providerCannotOpenFromWorker() throws Exception {
        slot.attached();
        slot.resume();
        var open = slot.take(action(() -> {}));
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread child = new Thread(() -> {
            try {
                open.get();
            } catch (Throwable error) {
                thrown.set(error);
            }
        });
        child.start();
        child.join(2000);
        assertFalse(child.isAlive());
        assertTrue(thrown.get() instanceof IllegalStateException);
        assertEquals(0, opened);
    }
}
