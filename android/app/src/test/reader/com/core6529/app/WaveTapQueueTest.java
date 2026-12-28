package com.core6529.app;

import static org.junit.Assert.*;

import com.core6529.app.FirstDocument.Step;
import java.util.UUID;
import org.junit.Test;

public class WaveTapQueueTest {
    private Object session = new Object();
    private Object scene = new Object();
    private int began, shown, released;
    private long document, receivedAt;
    private NativeWaveInbox.Origin deliveredOrigin;
    private Runnable closing = () -> {};
    private final WaveReader.Selection expected = new WaveReader.Selection(
        42, "0x0000000000000000000000000000000000000001", "viewer", 23,
        UUID.fromString("12345678-1234-4234-8234-123456789abc"), 17L);
    private byte[] frame = expected.route();
    private final WaveTapQueue.Source provider = new WaveTapQueue.Source() {
        public Object session() { return session; }
        public Object current() { return scene; }
    };
    private final NativeWaveInbox inbox = new NativeWaveInbox(provider, new NativeWaveInbox.Screen() {
        public void revoke() {}
        public long documentRevision() { return document; }
        public NativeWaveInbox.Window captureDirectAccount(Runnable revoke) {
            return new NativeWaveInbox.Window() {
                public boolean live() { return true; }
                public void openVerifiedNotification(WaveReader.Selection s, long received, NativeWaveInbox.Origin origin) {
                    receivedAt = received;
                    deliveredOrigin = origin;
                    shown++;
                    assertEquals(42, s.operation);
                    assertArrayEquals(expected.route(), s.route());
                }
            };
        }
    });
    private final WaveTapQueue queue = new WaveTapQueue(provider);
    private WaveTapQueue.Handle open() {
        began++;
        return new WaveTapQueue.Handle() {
            public long operation() { return 42; }
            public byte[] frame() { return frame; }
            public boolean current() { return true; }
            public void close() { released++; closing.run(); }
        };
    }

    @Test public void sameProcessColdLaunchWaitsForNewSceneAndConsumesOnlyOnce() {
        String action = queue.reserve(this::open);
        scene = null;
        assertEquals(NativeWaveInbox.Route.NATIVE, queue.arrive(inbox, true, action, 0));
        assertEquals(0, began);
        scene = new Object();
        queue.resume(inbox, 1);
        queue.resume(inbox, 1);
        queue.arrive(inbox, true, action, 2);
        queue.resume(inbox, 3);
        assertEquals(1, shown);
        assertEquals(1, released);
    }

    @Test public void unspentActionSurvivesRecreationButNeedsFreshDelivery() {
        String action = queue.reserve(this::open);
        queue.pause(inbox);
        scene = new Object();
        document++;
        // Neither an ordinary launch nor the action of an older notification
        // can cancel the reservation. A restored launch never counts as a tap.
        assertFalse(queue.matchesPosted(null));
        assertFalse(queue.matchesPosted("different-action"));
        assertTrue(queue.matchesPosted(action));
        queue.resume(inbox, 1);
        assertEquals(0, began);
        queue.arrive(inbox, true, action, 2);
        queue.resume(inbox, 3);
        queue.arrive(inbox, true, action, 4);
        queue.resume(inbox, 5);
        assertEquals(1, began);
        assertEquals(1, shown);
        assertEquals(1, released);
        assertFalse(queue.matchesPosted(action));
    }

    @Test public void oldTapCannotConsumeReplacement() {
        String old = queue.reserve(this::open);
        String next = queue.reserve(this::open);
        assertNotEquals(old, next);
        queue.arrive(inbox, true, old, 0);
        queue.resume(inbox, 1);
        assertEquals(0, began);
        queue.arrive(inbox, true, next, 2);
        queue.resume(inbox, 3);
        assertEquals(1, shown);
    }

    @Test public void unownedIntentStaysWebEvenWithMatchingAction() {
        String action = queue.reserve(this::open);
        assertEquals(NativeWaveInbox.Route.WEB, queue.arrive(inbox, false, action, 0));
        queue.resume(inbox, 1);
        assertEquals(0, began);
    }

    @Test public void processRestartRejectsUnknownLocalActionWithoutFallback() {
        String action = queue.reserve(this::open);
        WaveTapQueue restarted = new WaveTapQueue(provider);
        assertEquals(NativeWaveInbox.Route.NATIVE, restarted.arrive(inbox, true, action, 0));
        restarted.resume(inbox, 1);
        assertEquals(0, began);
    }

    @Test public void cancelledDuringPreviousCloseDoesNotRearm() {
        queue.arrive(inbox, true, queue.reserve(this::open), 0);
        queue.resume(inbox, 1);
        closing = queue::cancel;
        queue.arrive(inbox, true, queue.reserve(this::open), 2);
        queue.resume(inbox, 3);
        assertEquals(1, began);
        assertEquals(1, released);
    }

    @Test public void navigationBeforeForegroundCancelsEvenOnSameUrl() {
        queue.arrive(inbox, true, queue.reserve(this::open), 0);
        document++;
        queue.resume(inbox, 1);
        assertEquals(0, began);
    }

    @Test public void cancelInterruptionAndExpiryArePermanent() {
        for (int i = 0; i < 6; i++) {
            String action = queue.reserve(this::open);
            if (i == 0) queue.cancel();
            queue.arrive(inbox, true, action, 0);
            if (i == 1) queue.pause(inbox);
            if (i == 2) session = new Object();
            if (i == 3) queue.arrive(inbox, false, null, 1);
            if (i == 4) queue.reserve(this::open);
            queue.resume(inbox, i == 5 ? 10000 : 2);
            queue.resume(inbox, 3);
            assertEquals(0, began);
        }
    }

    @Test public void corruptNativeFrameNeverOpensAndReleasesOnce() {
        for (int i : new int[]{0, 1, 18, 60, 97, 223}) {
            frame = expected.route();
            frame[i] = (byte) 255;
            String action = queue.reserve(this::open);
            queue.arrive(inbox, true, action, 0);
            queue.resume(inbox, 1);
        }
        assertEquals(6, released);
        assertEquals(0, shown);
    }

    @Test public void postingDoesNotCancelConsentButTheNextTapDoes() {
        queue.arrive(inbox, true, queue.reserve(this::open), 0);
        queue.resume(inbox, 1);
        WaveReader.Selection original = inbox.selected();
        assertNotNull(original);
        String second = queue.reserve(this::open);
        assertSame(original, inbox.selected());
        assertEquals(0, released);
        queue.arrive(inbox, true, second, 2);
        assertNull(inbox.selected());
        assertEquals(1, released);
        queue.resume(inbox, 3);
        assertEquals(2, shown);
    }

    @Test public void failedPostingDoesNotRetireVisibleConsent() {
        queue.arrive(inbox, true, queue.reserve(this::open), 0);
        queue.resume(inbox, 1);
        WaveReader.Selection original = inbox.selected();
        assertNotNull(original);
        assertNull(queue.reserve(null));
        assertSame(original, inbox.selected());
        assertEquals(1, shown);
        queue.cancel();
        assertNull(inbox.selected());
    }

    @Test public void replacementBeforeFocusRequiresAFreshTap() {
        String arrived = queue.reserve(this::open);
        queue.arrive(inbox, true, arrived, 0);
        String replacement = queue.reserve(this::open);
        queue.resume(inbox, 1);
        queue.arrive(inbox, true, arrived, 2);
        queue.resume(inbox, 3);
        assertEquals(0, began);
        queue.arrive(inbox, true, replacement, 4);
        queue.resume(inbox, 5);
        assertEquals(1, shown);
        assertNotNull(inbox.selected());
        queue.arrive(inbox, true, replacement, 6);
        queue.resume(inbox, 7);
        assertEquals(1, began);
        assertEquals(1, released);
    }

    private static final String HOME = "https://staging.6529.io/";

    private FirstDocument launch(long stamp) {
        String action = queue.reserve(this::open);
        queue.arrive(inbox, true, action, stamp);
        FirstDocument gate = new FirstDocument(queue, provider, inbox, stamp);
        assertTrue(gate.live());
        assertTrue(gate.bindScene());
        return gate;
    }

    private boolean send(FirstDocument gate, Step step, long time) {
        if (step == Step.START || step == Step.HISTORY) document++;
        return gate.observe(step, HOME, true, true, true, time);
    }

    private void ready(FirstDocument gate, boolean finishedFirst) {
        visual(gate, finishedFirst);
        assertTrue(send(gate, Step.CHECK, 26));
        queue.resume(inbox, 27);
    }

    private void visual(FirstDocument gate, boolean finishedFirst) {
        assertTrue(send(gate, Step.START, 21));
        assertTrue(send(gate, Step.HISTORY, 22));
        assertTrue(send(gate, finishedFirst ? Step.FINISH : Step.COMMIT, 23));
        assertFalse(gate.needsVisual());
        assertTrue(send(gate, finishedFirst ? Step.COMMIT : Step.FINISH, 24));
        assertTrue(gate.needsVisual());
        assertTrue(send(gate, Step.VISUAL, 25));
    }

    @Test public void slowHomeNeverFlashesContinueOrMintsMoreTime() {
        FirstDocument late = launch(20);
        visual(late, false);
        assertFalse(send(late, Step.CHECK, 3_021));
        assertFalse(send(late, Step.CONTINUE, 3_022));
        queue.resume(inbox, 3_023);
        assertEquals(0, began);

        FirstDocument onTime = launch(20);
        visual(onTime, true);
        assertTrue(send(onTime, Step.CHECK, 3_020));
        assertTrue(send(onTime, Step.CONTINUE, 6_020));
        assertEquals(1, began);
        assertEquals(20, receivedAt);
    }

    @Test public void laterDirectTapHasItsOwnOriginEvenAtTheSameTimestamp() {
        FirstDocument gate = launch(20);
        ready(gate, true);
        assertTrue(send(gate, Step.CONTINUE, 30));
        assertEquals(NativeWaveInbox.Origin.FIRST_DOCUMENT, deliveredOrigin);
        assertEquals(20, receivedAt);

        String action = queue.reserve(this::open);
        queue.arrive(inbox, true, action, 20);
        queue.resume(inbox, 31);
        assertEquals(2, shown);
        assertEquals(1, released);
        assertEquals(NativeWaveInbox.Origin.DIRECT, deliveredOrigin);
        assertEquals(20, receivedAt);
    }

    @Test public void lateContinueDoesNotStartAnOperation() {
        FirstDocument gate = launch(20);
        ready(gate, true);
        assertFalse(send(gate, Step.CONTINUE, 6_021));
        queue.resume(inbox, 6_022);
        assertEquals(0, began);
    }

    @Test public void eitherCompositorOrderStillRequiresANativeContinue() {
        for (int i = 0; i < 2; i++) {
            FirstDocument gate = launch(20);
            ready(gate, i == 0);
            assertEquals(i, began);
            assertTrue(send(gate, Step.CONTINUE, 30));
            assertEquals(20, receivedAt);
            assertEquals(i + 1, shown);
            assertEquals(NativeWaveInbox.Origin.FIRST_DOCUMENT, deliveredOrigin);
            assertFalse(send(gate, Step.CONTINUE, 31));
            queue.pause(inbox);
            assertEquals(i + 1, released);
        }
    }

    @Test public void noMissingDuplicateOrLateSignalCanResume() {
        for (Step first : new Step[] { Step.COMMIT, Step.FINISH }) {
            for (Step second : new Step[] { first, Step.HISTORY, Step.START, Step.VISUAL,
                    Step.CHECK, Step.CONTINUE }) {
                FirstDocument gate = launch(20);
                assertTrue(send(gate, Step.START, 21));
                assertTrue(send(gate, Step.HISTORY, 22));
                assertTrue(send(gate, first, 23));
                assertFalse(send(gate, second, 24));
                assertFalse(gate.live());
                queue.resume(inbox, 25);
                assertEquals(0, began);
            }
        }
    }

    @Test public void replacedDocumentSessionOrSceneCannotContinue() {
        for (int i = 0; i < 7; i++) {
            FirstDocument gate = launch(20);
            ready(gate, true);
            if (i == 0) document++;
            if (i == 1) session = new Object();
            if (i == 2) scene = new Object();
            if (i == 3) queue.pause(inbox);
            if (i == 4) queue.cancel();
            long now = i == 5 ? 10_020 : i == 6 ? 25 : 28;
            assertFalse(send(gate, Step.CONTINUE, now));
            assertFalse(send(gate, Step.CONTINUE, 29));
            queue.resume(inbox, 30);
            assertEquals(0, shown);
            assertEquals(0, began);
        }
    }

    @Test public void staleVisualCallbackCannotTakeNewTicketInTheSameMillisecond() {
        FirstDocument old = launch(20);
        assertTrue(send(old, Step.START, 20));
        assertTrue(send(old, Step.HISTORY, 20));
        assertTrue(send(old, Step.FINISH, 20));
        assertTrue(send(old, Step.COMMIT, 20));
        assertTrue(old.needsVisual());
        FirstDocument current = launch(20);
        assertFalse(send(old, Step.VISUAL, 21));
        old.cancel();
        ready(current, false);
        assertTrue(send(current, Step.CONTINUE, 28));
        assertEquals(1, shown);
    }

    @Test public void wrongUrlLockIncompleteOrFocusLossClosesWaitingTicket() {
        for (int i = 0; i < 5; i++) {
            FirstDocument gate = launch(20);
            ready(gate, false);
            String url = i == 0 ? HOME + "?page=1" : i == 1 ? "https://staging.6529.io" : HOME;
            assertFalse(gate.observe(Step.CONTINUE, url, i != 2, i != 3, i != 4, 28));
            assertFalse(gate.live());
            queue.resume(inbox, 29);
            assertEquals(0, began);
        }
    }

    @Test public void accountMustBeReadyAtResumeAndCannotArriveLate() {
        String action = queue.reserve(this::open);
        queue.arrive(inbox, true, action, 0);
        FirstDocument gate = new FirstDocument(queue, provider, inbox, 0);
        scene = null;
        assertFalse(gate.bindScene());
        gate.cancel();
        scene = new Object();
        assertFalse(gate.bindScene());
        queue.resume(inbox, 5);
        assertEquals(0, began);
    }

    @Test public void bothSignalsMustReferToTheSameHistoryRevision() {
        for (Step first : new Step[] { Step.COMMIT, Step.FINISH }) {
            for (int i = 0; i < 3; i++) {
                FirstDocument gate = launch(20);
                assertTrue(send(gate, Step.START, 21));
                assertTrue(send(gate, Step.HISTORY, 22));
                assertTrue(send(gate, first, 23));
                if (i == 0) document++;
                Step other = first == Step.COMMIT ? Step.FINISH : Step.COMMIT;
                assertFalse(send(gate, other, i == 0 ? 24 : i == 1 ? 10_020 : 22));
                assertFalse(gate.needsVisual());
                assertFalse(send(gate, other, 25));
                queue.resume(inbox, 26);
                assertEquals(0, began);
            }
        }
    }

    @Test public void failureBeforeResumeWaitsForFirstAttachedFocusedWindow() {
        StageWaveReader.RetryNotice notice = new StageWaveReader.RetryNotice();
        notice.offer(1);
        assertEquals(0, notice.take(true, false, false, false));
        assertTrue(notice.keepFor(HOME, true));
        assertEquals(0, notice.take(true, true, false, false));
        assertEquals(0, notice.take(true, true, true, false));
        assertEquals(1, notice.take(true, true, true, true));
        assertEquals(0, notice.take(true, true, true, true));
    }

    @Test public void failureBeforeAttachCannotSurviveRevocationOrLock() {
        StageWaveReader.RetryNotice notice = new StageWaveReader.RetryNotice();
        notice.offer(2);
        assertEquals(0, notice.take(true, true, false, true));
        notice.clear();
        assertEquals(0, notice.take(true, true, true, true));
        notice.offer(2);
        assertEquals(0, notice.take(false, true, true, true));
        assertEquals(0, notice.take(true, true, true, true));
    }

    @Test public void detachAndNonHomeNavigationDiscardUnshownNotice() {
        for (String url : new String[] { null, HOME + "?next=1", HOME + "#home" }) {
            StageWaveReader.RetryNotice notice = new StageWaveReader.RetryNotice();
            notice.offer(1);
            assertFalse(notice.keepFor(url, true));
            assertEquals(0, notice.take(true, true, true, true));
        }
    }

    @Test public void visibleNoticeSurvivesHomeSignalsOnlyWhileInteractive() {
        StageWaveReader.RetryNotice notice = new StageWaveReader.RetryNotice();
        notice.offer(1);
        assertEquals(1, notice.take(true, true, true, true));
        // This predicate controls dismissal of an already shown dialog.
        assertTrue(notice.keepFor(HOME, true));
        assertTrue(notice.keepFor(HOME, true));
        assertEquals(0, notice.take(true, true, true, true));
        assertFalse(notice.keepFor(HOME, false));
        assertFalse(notice.keepFor(HOME + "waves", true));
    }

    @Test public void focusedRetryIsImmediateAndCannotReshowOnRefocus() {
        StageWaveReader.RetryNotice notice = new StageWaveReader.RetryNotice();
        notice.offer(3);
        assertEquals(3, notice.take(true, true, true, true));
        assertEquals(0, notice.take(true, true, true, false));
        assertEquals(0, notice.take(true, true, true, true));
    }
}
