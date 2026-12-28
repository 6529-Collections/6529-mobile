package com.core6529.app;

import static org.junit.Assert.*;

import java.util.UUID;
import org.junit.Test;

public final class NativeWaveInboxTest {
    private final WaveReader.Selection selection = new WaveReader.Selection(
        9, "0x0000000000000000000000000000000000000001", "viewer", 23,
        UUID.fromString("12345678-1234-4234-8234-123456789abc"), 17L);
    private Object account = new Object();
    private boolean visible = true;
    private int requests, presentations, releases;
    private Runnable revoke;
    private Runnable onStart = () -> {};
    private Runnable onRelease = () -> {};
    private Runnable onOpen = () -> {};
    private final NativeWaveInbox inbox = new NativeWaveInbox(() -> account, new NativeWaveInbox.Screen() {
        public void revoke() {
            Runnable old = revoke;
            revoke = null;
            if (old != null) old.run();
        }

        public NativeWaveInbox.Window captureDirectAccount(Runnable invalidate) {
            if (!visible) return null;
            revoke = invalidate;
            return new NativeWaveInbox.Window() {
                public boolean live() { return visible && revoke == invalidate; }
                public void openVerifiedNotification(WaveReader.Selection value, long received, NativeWaveInbox.Origin origin) {
                    assertSame(NativeWaveInbox.Origin.DIRECT, origin);
                    assertSame(selection, value);
                    onOpen.run();
                    presentations++;
                }
            };
        }
    });

    private NativeWaveInbox.Claim claim() {
        return new NativeWaveInbox.Claim(account, 0, NativeWaveInbox.Origin.DIRECT, () -> {
            requests++;
            onStart.run();
            return new NativeWaveInbox.Delivery() {
                public WaveReader.Selection current() { return selection; }
                public void close() { releases++; onRelease.run(); }
            };
        });
    }

    @Test public void unclaimedActionStaysWithWebAndCancelsPendingWork() {
        assertEquals(NativeWaveInbox.Route.WEB, inbox.receive(null));
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim()));
        assertSame(selection, inbox.selected());
        assertEquals(NativeWaveInbox.Route.WEB, inbox.receive(null));
        assertNull(inbox.selected());
        assertEquals(1, releases);
    }

    @Test public void noOwnerOrForegroundNeverStartsAndNeverFallsThrough() {
        Object original = account;
        account = null;
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim()));
        account = original;
        visible = false;
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim()));
        assertEquals(0, requests);
    }

    @Test public void oldAccountCannotClaimOrReplayAfterSwitch() {
        var claim = claim();
        Object old = account;
        account = new Object();
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim));
        account = old;
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim));
        assertEquals(0, requests);
    }

    @Test public void cancellationIsImmediateAndOneUse() {
        var claim = claim();
        inbox.receive(claim);
        inbox.revoke();
        inbox.revoke();
        assertNull(inbox.selected());
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim));
        assertEquals(1, presentations);
        assertEquals(1, releases);
    }

    @Test public void staleWindowCallbackCannotRetireReplacement() {
        inbox.receive(claim());
        Runnable stale = revoke;
        inbox.receive(claim());
        stale.run();
        assertEquals(1, releases);
        assertSame(selection, inbox.selected());
        revoke.run();
        assertEquals(2, releases);
        assertNull(inbox.selected());
    }

    @Test public void accountChangedInDeliveryNeverPresents() {
        onStart = () -> account = new Object();
        inbox.receive(claim());
        assertEquals(0, presentations);
        assertNull(inbox.selected());
        assertEquals(1, releases);
    }

    @Test public void bridgeExceptionStillDropsTheDeliveryOnce() {
        onOpen = () -> { throw new IllegalStateException("closed screen"); };
        var claim = claim();
        assertThrows(IllegalStateException.class, () -> inbox.receive(claim));
        assertEquals(1, releases);
        assertNull(inbox.selected());
        assertEquals(NativeWaveInbox.Route.NATIVE, inbox.receive(claim));
        assertEquals(1, releases);
    }

    @Test public void revokeDuringStartDiscardsLateDelivery() {
        onStart = inbox::revoke;
        inbox.receive(claim());
        assertEquals(0, presentations);
        assertEquals(1, releases);
    }

    @Test public void aReentrantReplacementWinsOverAnOlderClaim() {
        inbox.receive(claim());
        onRelease = () -> {
            onRelease = () -> {};
            inbox.receive(claim());
        };
        inbox.receive(claim());
        assertEquals(2, requests);
        assertEquals(2, presentations);
        assertSame(selection, inbox.selected());
    }

    @Test public void invalidationDuringReleasePreventsRestart() {
        inbox.receive(claim());
        onRelease = inbox::revoke;
        inbox.receive(claim());
        assertEquals(1, requests);
        assertNull(inbox.selected());
    }

    @Test public void invalidReplacementCancelsBeforeParsing() {
        inbox.receive(claim());
        inbox.receive(new NativeWaveInbox.Claim(account, 0, NativeWaveInbox.Origin.DIRECT, () -> {
            assertNull(inbox.selected());
            assertEquals(1, releases);
            return null;
        }));
        assertNull(inbox.selected());
        assertEquals(1, presentations);
    }

    @Test public void wrongOriginCannotDeliverAndNewGenerationCannotAdopt() {
        inbox.receive(claim());
        visible = false;
        assertNull(inbox.selected());
        visible = true;
        assertNull(inbox.selected());
        inbox.receive(claim());
        account = new Object();
        assertNull(inbox.selected());
        assertEquals(2, releases);
    }

    @Test public void routeRoundTripsThroughActualAppLinkPolicy() {
        assertEquals("https://staging.6529.io/waves/" + selection.wave + "?serialNo=17",
            selection.destination(17));
        assertNull(selection.destination(18));
        assertNull(selection.destination(0));
    }
}
