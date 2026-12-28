package com.core6529.app;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public final class WaveReaderTest implements WaveReader.Host {
    private static final UUID WAVE = UUID.fromString("12345678-1234-4234-8234-123456789abc");
    private static final String TARGET = "https://staging.6529.io/waves/" + WAVE;
    private static final String ADDRESS = "0x0000000000000000000000000000000000000001";
    private final List<Integer> calls = new ArrayList<>();
    private final List<String> routes = new ArrayList<>();
    private long now;
    private boolean focused = true;
    private boolean foreground = true;
    private boolean switchDuringConsume;
    private WaveReader.Selection selected;
    private long[] result = { -1, 17, 17, 17 };
    private int cleared;
    private int finished;
    private boolean failNavigation;
    private boolean failDismiss;
    private int prompts;
    private int expired;
    private int unavailable;
    public void unavailable() { unavailable++; }
    public void expired() { expired++; }
    private WaveReader flow;

    public long elapsed() { return now; }
    public boolean current(WaveReader.Selection s) { return foreground && selected == s; }
    public boolean focused() { return focused; }
    public long step(long handle, int action) {
        assertEquals(45L, handle);
        calls.add(action);
        if (action == 3 && switchDuringConsume) selected = null;
        return result[action];
    }
    public void pollLater() { /* manual clock */ }
    public void prompt(Long hint) { assertEquals(selected.hint, hint); prompts++; }
    public void clear() {
        cleared++;
        if (failDismiss) throw new IllegalStateException("lost window");
    }
    public void navigate(String url) {
        assertEquals(1, cleared);
        assertEquals(0, finished);
        if (failNavigation) throw new IllegalStateException("closed bridge");
        routes.add(url);
    }
    public void finished() { finished++; }

    private WaveReader.Selection selection(Long hint) {
        return new WaveReader.Selection(45, ADDRESS, "profile", 23, WAVE, hint);
    }
    private void start(Long hint) {
        selected = selection(hint);
        flow = new WaveReader(this, selected);
        flow.poll();
    }
    private void accept() {
        start(17L);
        flow.tap(true);
        flow.dismissed();
    }
    private void assertRevoked() {
        flow.poll();
        flow.poll();
        flow.tap(true);
        flow.dismissed();
        flow.poll();
        assertEquals(1, cleared);
        assertEquals(1, finished);
        assertTrue(routes.isEmpty());
        assertEquals(Integer.valueOf(0), calls.get(calls.size() - 1));
    }

    @Test public void navigationFailureReleasesOnceAndCannotReplay() {
        accept();
        flow.poll();
        failNavigation = true;
        assertThrows(IllegalStateException.class, flow::poll);
        failNavigation = false;
        assertRevoked();
    }

    @Test public void dismissFailureStillCancelsCoreAndReleasesOnce() {
        start(17L);
        failDismiss = true;
        assertThrows(IllegalStateException.class, flow::close);
        assertRevoked();
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void successfulNavigationPrecedesFinalRelease() {
        accept();
        flow.poll();
        flow.poll();
        flow.close();
        flow.poll();
        assertEquals(Arrays.asList(TARGET + "?serialNo=17"), routes);
        assertEquals(0, expired);
        assertEquals(1, finished);
    }

    @Test public void expiredPromptNeverApproves() {
        start(17L);
        now = 10_000;
        flow.tap(true);
        assertRevoked();
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void oversizedNativeNotificationNeverPrompts() {
        selected = new WaveReader.Selection(45, ADDRESS, "profile", WaveReader.MAX_SERIAL, WAVE, null);
        flow = new WaveReader(this, selected);
        flow.poll();
        assertRevoked();
        assertEquals(0, prompts);
        assertEquals(Arrays.asList(0), calls);
    }

    @Test public void sameDialogCanRegainFocusAndNavigateOnlyOnce() {
        accept();
        focused = false;
        now = 75;
        flow.poll();
        assertEquals(Arrays.asList(1), calls);
        now = 180;
        focused = true;
        flow.poll();
        flow.poll();
        flow.poll();
        flow.close();
        assertEquals(Arrays.asList(1, 2, 3, 0), calls);
        assertEquals(Arrays.asList(TARGET + "?serialNo=17"), routes);
    }

    @Test public void absentHintStaysWaveOnlyEvenWithBackendSerial() {
        result[1] = 0;
        start(null);
        assertEquals(0, prompts);
        result[1] = 17;
        flow.poll();
        flow.tap(true);
        flow.dismissed();
        flow.poll();
        result[3] = 0;
        flow.poll();
        assertTrue(routes.isEmpty());
        result[3] = 17;
        flow.poll();
        assertEquals(Arrays.asList(TARGET), routes);
    }

    @Test public void pendingApprovalExpiresEvenIfFocusedAgain() {
        accept();
        now = 750;
        assertRevoked();
        assertEquals(1, expired);
        assertFalse(calls.contains(2));
    }
    @Test public void noFreshDeadlineAtTap() {
        start(17L);
        now = 9990;
        flow.tap(true);
        flow.dismissed();
        now = 10000;
        assertRevoked();
        assertEquals(1, expired);
    }

    @Test public void expiresBetweenOpenAndDismissal() {
        start(17L);
        flow.tap(true);
        now = WaveReader.TIMEOUT_MS;
        flow.dismissed();
        assertRevoked();
        assertEquals(1, expired);
        assertFalse(calls.contains(2));
    }

    @Test public void expiryDuringConfirmationAnnouncesOnce() {
        accept();
        flow.poll();
        result[3] = 0;
        flow.poll();
        now = WaveReader.TIMEOUT_MS;
        flow.close();
        result[3] = 17;
        assertRevoked();
        assertEquals(Arrays.asList(1, 2, 3, 0), calls);
        assertEquals(1, expired);
    }

    @Test public void expiredConfirmationNeverAnnouncesToNewViewer() {
        accept();
        flow.poll();
        selected = selection(17L);
        now = WaveReader.TIMEOUT_MS;
        flow.poll();
        assertRevoked();
        assertEquals(0, expired);
    }

    @Test public void noWaitBeforeOwnDismissal() {
        focused = false;
        start(null);
        assertRevoked();
        assertEquals(0, prompts);
    }
    @Test public void dismissWithoutTap() {
        start(null);
        flow.dismissed();
        assertRevoked();
    }
    @Test public void unrelatedDialogCannotApprove() {
        start(null);
        flow.tap(false);
        assertRevoked();
    }
    @Test public void replaceSameProfileDuringWait() {
        accept();
        selected = selection(17L);
        assertRevoked();
        assertFalse(calls.contains(2));
    }
    @Test public void backgroundDuringWait() {
        accept();
        foreground = false;
        assertRevoked();
    }
    @Test public void explicitDocumentRevocationDuringWait() {
        accept();
        flow.close();
        assertRevoked();
    }
    @Test public void changedSessionDuringConsume() {
        accept();
        switchDuringConsume = true;
        assertRevoked();
    }
    @Test public void wrongInitialSerial() {
        start(18L);
        assertRevoked();
        assertEquals(0, prompts);
    }
    @Test public void changedSerialOnApproval() {
        accept();
        result[2] = 18;
        assertRevoked();
        assertFalse(calls.contains(3));
    }
    @Test public void changedSerialOnConsumeWithoutHint() {
        start(null);
        flow.tap(true);
        flow.dismissed();
        result[3] = 18;
        assertRevoked();
    }
    @Test public void unsafeSerial() {
        result[1] = WaveReader.MAX_SERIAL + 1;
        start(null);
        assertRevoked();
    }
    @Test public void lostFocusAfterApproval() {
        accept();
        flow.poll();
        focused = false;
        assertRevoked();
        assertFalse(calls.contains(3));
    }
    @Test public void stagingOriginOnly() {
        assertTrue(WaveReader.staging(TARGET));
        assertTrue(WaveReader.staging("https://staging.6529.io:443/"));
        for (String url : new String[] {null, "", "https://6529.io", "https://staging.6529.io.evil",
                "https://x@staging.6529.io", "https://staging.6529.io:80", "http://staging.6529.io",
                "https://staging.6529.io@evil", "https://staging.6529.io\\@evil", "//staging.6529.io"}) {
            assertFalse(WaveReader.staging(url));
        }
    }

    @Test public void exactBindingAndInvalidFrames() {
        byte[] bytes = new WaveReader.Selection(45, ADDRESS, "viewer", 23, WAVE, 17L).route();
        assertNotNull(bytes);
        assertEquals(224, bytes.length);
        assertEquals(1, bytes[0]);
        assertEquals(6, bytes[1]);
        assertEquals(23, bytes[2]);
        assertEquals(17, bytes[10]);
        assertEquals(ADDRESS + WAVE + "viewer",
            new String(bytes, 18, 84, java.nio.charset.StandardCharsets.US_ASCII));
        for (int i = 102; i < bytes.length; ++i) assertEquals(0, bytes[i]);
        assertEquals(0, selection(null).route()[10]);
        for (String id : new String[]{"", null, "invalid/name", "x" + (char)0 + "bad", "\u2603"}) {
            assertNull(new WaveReader.Selection(45, ADDRESS, id, 23, WAVE, null).route());
        }
        assertNull(new WaveReader.Selection(45, ADDRESS.toUpperCase(java.util.Locale.ROOT),
            "viewer", 23, WAVE, null).route());
        assertNull(selection(0L).route());
        assertNull(selection(WaveReader.MAX_SERIAL + 1).route());
    }

    @Test public void longestProfileAndHighSerialKeepEveryBit() {
        String longest = new String(new char[128]).replace((char)0, 'a');
        WaveReader.Selection s = new WaveReader.Selection(1, ADDRESS, longest,
            WaveReader.MAX_SERIAL - 1, WAVE, WaveReader.MAX_SERIAL);
        byte[] bytes = s.route();
        assertEquals(128, bytes[1] & 0xff);
        assertEquals(254, bytes[2] & 0xff);
        assertEquals(255, bytes[10] & 0xff);
        for (int offset : new int[]{2, 10}) {
            for (int i = 1; i < 6; i++) assertEquals(255, bytes[offset + i] & 0xff);
            assertEquals(31, bytes[offset + 6]);
            assertEquals(0, bytes[offset + 7]);
        }
        assertEquals('a', bytes[223]);
        assertNull(new WaveReader.Selection(1, ADDRESS, longest + "b", 1, WAVE, null).route());
    }

    @Test public void expiryClosesAndAnnouncesOnceWithoutReplaying() {
        start(null);
        now = WaveReader.TIMEOUT_MS;
        flow.close();
        assertRevoked();
        assertEquals(1, expired);
    }

    @Test public void expiryAfterLosingTheViewerNeverAnnounces() {
        start(null);
        foreground = false;
        now = WaveReader.TIMEOUT_MS;
        flow.close();
        assertRevoked();
        assertEquals(0, expired);
    }

    @Test public void continuedDialogSharesTheOriginalLaunchDeadline() {
        selected = selection(17L);
        now = 6_000;
        flow = new WaveReader(this, selected, 0, true);
        assertEquals(4_000, flow.timeLeft());
        flow.poll();
        assertEquals(1, prompts);
        now = 9_995;
        flow.tap(true);
        flow.dismissed();
        now = 10_000;
        assertEquals(0, flow.timeLeft());
        assertRevoked();
        assertEquals(1, expired);
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void slowNativePreparationOffersRetryInsteadOfFlashingConsent() {
        selected = selection(17L);
        flow = new WaveReader(this, selected, 0, true);
        now = 6_001;
        assertRevoked();
        assertEquals(0, prompts);
        assertEquals(1, unavailable);
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void expiringPendingContinuationReleasesBeforeRetryAndNeverApproves() {
        selected = selection(17L);
        flow = new WaveReader(this, selected, 0, true);
        result[1] = 0;
        flow.poll();
        now = 10_000;
        assertRevoked();
        assertEquals(0, prompts);
        assertEquals(1, expired);
        assertEquals(0, unavailable);
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void lateOwnerChangeSuppressesTheContinuationNotice() {
        selected = selection(17L);
        flow = new WaveReader(this, selected, 0, true);
        now = 6_001;
        foreground = false;
        assertRevoked();
        assertEquals(0, unavailable);
        assertEquals(0, expired);
        assertEquals(0, prompts);
    }

    @Test public void alreadyLoadedReaderRetainsItsOriginalDecisionWindow() {
        selected = selection(17L);
        now = 9_995;
        flow = new WaveReader(this, selected, 0);
        assertEquals(5, flow.timeLeft());
        flow.poll();
        assertEquals(1, prompts);
        flow.tap(true);
        flow.dismissed();
        now = 10_000;
        assertRevoked();
        assertEquals(1, expired);
        assertEquals(Arrays.asList(1, 0), calls);
    }

    @Test public void laterRenderingNeverRestartsAnExpiredReader() {
        selected = selection(17L);
        now = WaveReader.TIMEOUT_MS;
        flow = new WaveReader(this, selected, 0);
        assertRevoked();
        assertEquals(0, prompts);
        assertEquals(Arrays.asList(0), calls);
    }
}
