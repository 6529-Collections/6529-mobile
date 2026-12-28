package com.core6529.app;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewTreeObserver;
import android.webkit.WebView;
import androidx.core.util.Consumer;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import com.getcapacitor.Bridge;
import java.util.function.Supplier;

/**
 * Native service-owned staging tap slot. Ordinary Firebase actions and links
 * always take their existing Capacitor path. This class never posts a notification.
 */
final class StageWaveTaps {
    private static final String ALIAS = "com.core6529.app.NativeWaveTap";
    private final WaveTapQueue.Source accounts;
    private final WaveTapQueue queue;
    private PendingIntent posted;
    private Screen screen;

    StageWaveTaps(WaveTapQueue.Source accounts) {
        main();
        this.accounts = accounts;
        this.queue = new WaveTapQueue(accounts);
    }

    private static void main() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
    }

    // Only for a notification already owned by the native publisher. Never
    // create a second notification for an action delegated to the web plugin.
    PendingIntent reserve(Supplier<WaveTapQueue.Handle> source) {
        main();
        cancelPosted();
        if (screen == null) return null;
        String action = queue.reserve(source);
        if (action == null) return null;
        MainActivity activity = screen.activity;
        Intent intent = new Intent(action)
            .setComponent(new ComponentName(activity, ALIAS))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            posted = PendingIntent.getActivity(activity, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
            return posted;
        } finally {
            if (posted == null) queue.cancelPosted();
        }
    }

    // Before a change in the persisted account generation, logout or lock.
    void cancel() {
        main();
        queue.cancel();
        cancelPosted();
        if (screen != null) screen.inbox.revoke();
    }

    void discardRestored(MainActivity activity) {
        main();
        Intent old = activity.getIntent();
        if (old != null && new ComponentName(activity, ALIAS).equals(old.getComponent()) &&
                queue.matchesPosted(old.getAction())) cancelPosted();
    }

    void detach() {
        main();
        Screen previous = screen;
        screen = null;
        if (previous != null) {
            previous.reader.cancelLaunch();
            queue.pause(previous.inbox);
        }
    }

    private void cancelPosted() {
        if (screen != null) screen.reader.cancelLaunch();
        queue.cancelPosted();
        PendingIntent old = posted;
        posted = null;
        if (old != null) old.cancel();
    }

    // After the normal client is installed. Supply the launch intent only
    // on a fresh launch, not when restoring saved activity state.
    boolean attach(MainActivity activity, Intent launch, long createdAt) {
        main();
        if (screen != null) return false;
        StageWaveReader reader = StageWaveReader.connect(activity, accounts);
        if (reader == null) return false;
        screen = new Screen(activity, reader);
        screen.listen(launch, createdAt);
        return true;
    }

    private final class Screen {
        final MainActivity activity;
        final StageWaveReader reader;
        final NativeWaveInbox inbox;
        final View decor;
        private String initialHome;
        final Consumer<Intent> listener = this::arrived;
        final ViewTreeObserver.OnWindowFocusChangeListener focus = gained -> {
            if (gained) resume(); else cancelLaunch();
        };

        Screen(MainActivity activity, StageWaveReader reader) {
            this.activity = activity;
            this.reader = reader;
            this.inbox = reader.inbox;
            decor = activity.getWindow().getDecorView();
        }

        void cancelLaunch() {
            reader.cancelLaunch();
        }

        void listen(Intent launch, long createdAt) {
            activity.addOnNewIntentListener(listener);
            decor.getViewTreeObserver().addOnWindowFocusChangeListener(focus);
            activity.getLifecycle().addObserver((LifecycleEventObserver) (owner, event) -> {
                if (event == Lifecycle.Event.ON_RESUME) {
                    reader.resumeLaunch();
                    resume();
                }
                if (event == Lifecycle.Event.ON_PAUSE) {
                    cancelLaunch();
                    queue.pause(inbox);
                }
                if (event == Lifecycle.Event.ON_DESTROY) {
                    cancelLaunch();
                    activity.removeOnNewIntentListener(listener);
                    ViewTreeObserver tree = decor.getViewTreeObserver();
                    if (tree.isAlive()) tree.removeOnWindowFocusChangeListener(focus);
                    if (screen == this) screen = null;
                    queue.pause(inbox);
                }
            });
            if (launch != null) receive(launch, true, createdAt);
        }

        void arrived(Intent intent) {
            cancelLaunch();
            receive(intent, false, SystemClock.elapsedRealtime());
        }

        private String home(boolean focused) {
            Bridge bridge = activity.getBridge();
            if (bridge == null || !FirstDocument.home(bridge.getServerUrl())) return null;
            WebView web = bridge.getWebView();
            if (web == null || web.getProgress() != 100) return null;
            // onStart can precede attachment. Only the first focused resume
            // can grant access, and only to the same already-loaded document.
            if (focused && (!web.isAttachedToWindow() || !web.isShown())) return null;
            String url = web.getUrl();
            return FirstDocument.home(url) ? url : null;
        }

        private void receive(Intent intent, boolean launch, long received) {
            if (screen != this) return;
            boolean local = new ComponentName(activity, ALIAS).equals(intent.getComponent());
            boolean valid = local && intent.getExtras() == null &&
                intent.getData() == null && intent.getType() == null &&
                intent.getSelector() == null && intent.getClipData() == null &&
                (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0;
            // Observer only. No mutation, re-forwarding or plugin invocation.
            initialHome = launch && valid ? home(false) : null;
            queue.arrive(inbox, local, local ? intent.getAction() : null, received);
            if (local && !valid) queue.pause(inbox);
            if (launch && valid && initialHome == null) {
                reader.awaitHome(queue, accounts, received);
                return;
            }
            if (local) resume();
        }

        void resume() {
            if (screen == this && activity.hasWindowFocus() &&
                    activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED) {
                String required = initialHome;
                initialHome = null;
                if (required != null && !required.equals(home(true))) {
                    queue.pause(inbox);
                    return;
                }
                reader.presentRetry();
                queue.resume(inbox, SystemClock.elapsedRealtime());
            }
        }
    }
}
