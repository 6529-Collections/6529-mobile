package com.core6529.app;

/**
 * One native launch, one document, one user decision. WebView may report
 * onPageFinished before the compositor posts onPageCommitVisible.
 */
final class FirstDocument {
    // Allow three seconds to reach Continue and reserve four for confirmation.
    static final long MIN_CONTINUE_MS = 3_000 + WaveReader.MIN_CONFIRM_MS;
    enum Step { START, HISTORY, COMMIT, FINISH, VISUAL, CHECK, CONTINUE }

    private final NativeWaveInbox inbox;
    private final WaveTapQueue.Source source;
    private final WaveTapQueue queue;
    private final Object saved;
    private final Object ticket;
    private final long start;
    private long last;
    private long revision;
    private Step next = Step.START;
    private boolean finishedFirst;
    private Object scene;
    private String exact;

    FirstDocument(WaveTapQueue queue, WaveTapQueue.Source source, NativeWaveInbox inbox, long start) {
        this.queue = queue;
        this.source = source;
        this.inbox = inbox;
        this.start = last = start;
        ticket = queue.park(inbox);
        saved = source.session();
        if (start < 0 || saved == null || !queue.pending(inbox, saved, start, ticket)) cancel();
    }

    static boolean home(String url) {
        return "https://staging.6529.io/".equals(url) || "https://staging.6529.io".equals(url);
    }

    boolean live() { return next != null; }
    boolean needsVisual() { return next == Step.VISUAL; }

    boolean bindScene() {
        if (!live() || source.session() != saved) return false;
        Object active = source.current();
        if (active == null || (scene != null && scene != active) ||
                !queue.pending(inbox, saved, start, ticket)) return false;
        scene = active;
        return true;
    }

    boolean sameViewer() {
        return saved != null && source.session() == saved &&
            (scene == null || scene == source.current());
    }

    long remaining(long now) {
        return now < last ? 0 : Math.max(0, WaveReader.TIMEOUT_MS - (now - start));
    }

    void cancel() {
        if (!live()) return;
        next = null;
        queue.discard(inbox, ticket);
    }

    boolean observe(Step event, String url, boolean focused, boolean interactive, boolean complete, long now) {
        if (!live()) return false;
        Step expected = next;
        boolean earlyFinish = event == Step.FINISH && expected == Step.COMMIT && !finishedFirst;
        boolean valid = (expected == event || earlyFinish) && interactive && remaining(now) > 0 &&
            home(url) && (exact == null || exact.equals(url)) && source.session() == saved;
        if (valid && event.ordinal() >= Step.VISUAL.ordinal()) {
            valid = scene != null && scene == source.current() && focused && complete &&
                source.session() == saved;
        }
        if (event == Step.CHECK) valid &= remaining(now) >= MIN_CONTINUE_MS;
        if (event == Step.CONTINUE) valid &= remaining(now) >= WaveReader.MIN_CONFIRM_MS;
        if (!valid || next != expected || !queue.pending(inbox, saved, start, ticket) ||
                (event.ordinal() >= Step.COMMIT.ordinal() && revision != inbox.documentRevision())) {
            cancel();
            return false;
        }
        last = now;
        exact = url;
        if (event == Step.HISTORY) revision = inbox.documentRevision();
        if (earlyFinish) {
            finishedFirst = true;
        } else if (event == Step.COMMIT && finishedFirst) {
            next = Step.VISUAL;
        } else if (event == Step.CONTINUE) {
            next = null;
            return queue.continueLaunch(inbox, saved, scene, start, now, revision, ticket);
        } else {
            next = Step.values()[event.ordinal() + 1];
        }
        return true;
    }
}
