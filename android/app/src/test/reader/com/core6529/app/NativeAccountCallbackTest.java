package com.core6529.app;

import static org.junit.Assert.*;
import org.junit.Test;

public final class NativeAccountCallbackTest implements NativeAccountSlot.Owner {
    private final NativeAccountSlot slot = new NativeAccountSlot(this);
    private Object saved = new Object();
    private Object scene = new Object();
    private Runnable callback = () -> {};
    private int interrupted;

    @Override public Object saved() { return saved; }
    @Override public Object scene() {
        Object candidate = scene;
        callback.run();
        return candidate;
    }
    @Override public void interrupt() { interrupted++; }

    @Test public void returnToSameAccountNeverReacquiresPriorOffer() {
        slot.attached();
        slot.resume();
        var prior = slot.take(new NativeAccountSlot.OwnedTap(saved, () -> {
            throw new AssertionError("Stale delivery opened");
        }));
        Object first = slot.current();
        Object firstGeneration = saved;
        for (String profile : new String[]{"B", "A"}) {
            slot.interrupt(() -> {}, false, true);
            slot.resume();
            assertNull(slot.session());
            saved = new Object();
            scene = new Object();
            assertNotSame(profile, firstGeneration, slot.session());
            assertNotSame(profile, first, slot.current());
            assertSame(profile, scene, slot.current());
        }
        assertNull(prior.get());
        assertEquals(2, interrupted);
    }

    @Test public void retiredInSceneLookupCannotBeReturned() {
        slot.attached();
        slot.resume();
        assertSame(scene, slot.current());
        callback = () -> slot.interrupt(() -> {}, false, false);
        assertNull(slot.current());
        callback = () -> {};
        slot.resume();
        assertNull(slot.current());
        scene = new Object();
        assertSame(scene, slot.current());
        assertEquals(1, interrupted);
    }

    @Test public void lostInvalidationCallbackCannotRestoreOnUnlock() {
        slot.attached();
        slot.resume();
        assertSame(scene, slot.current());
        slot.interrupt(() -> { throw new IllegalStateException(); }, false, true);
        assertEquals(1, interrupted);
        slot.resume();
        saved = new Object();
        scene = new Object();
        assertNull(slot.session());
        assertNull(slot.current());
    }
}
