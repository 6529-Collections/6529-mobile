package com.core6529.app;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.widget.Toast;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import com.core6529.app.FirstDocument.Step;
import com.getcapacitor.Bridge;

/**
 * Native account coordinator entry point. Never register as a plugin or call
 * from a WebView, link parser or raw notification receiver.
 */
final class StageWaveReader extends AppWebViewClient implements NativeWaveInbox.Screen {
    private static native long reader(long operation, int action);
    private static native boolean matchesRoute(long operation, byte[] frame);

    private static boolean bound(WaveReader.Selection selection) {
        byte[] route = selection.route();
        if (route == null) return false;
        try {
            return matchesRoute(selection.operation, route);
        } catch (UnsatisfiedLinkError incompatible) {
            return false;
        }
    }

    private final MainActivity activity;
    private final Bridge app;
    private final WebView web;
    final NativeWaveInbox inbox;
    private WaveLaunch launch;
    private AlertDialog retry;
    private final RetryNotice pendingRetry = new RetryNotice();
    private Request active;
    private Foreground foreground;
    private long documentRevision;

    private StageWaveReader(MainActivity activity, Bridge app, NativeWaveInbox.Accounts accounts) {
        super(app);
        this.activity = activity;
        this.app = app;
        this.web = app.getWebView();
        this.inbox = new NativeWaveInbox(accounts, this);
    }

    // Only a native service with an exclusive event subscription may call this.
    // A null return leaves the website in charge of all incoming actions.
    static StageWaveReader connect(MainActivity activity, NativeWaveInbox.Accounts accounts) {
        main();
        Bridge app = activity.getBridge();
        if (accounts == null || app == null || !WaveReader.staging(app.getServerUrl()) ||
            !"com.core6529staging.app".equals(activity.getPackageName()) ||
            app.getWebView() == null || app.getWebView().getWebViewClient() == null ||
            app.getWebView().getWebViewClient().getClass() != AppWebViewClient.class) return null;
        try {
            System.loadLibrary("seize_reader");
        } catch (UnsatisfiedLinkError absent) {
            return null;
        }
        StageWaveReader client = new StageWaveReader(activity, app, accounts);
        app.setWebViewClient(client);
        client.web.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View view) { client.presentRetry(); }
            public void onViewDetachedFromWindow(View view) {
                client.cancelLaunch();
                client.documentChanged(null);
            }
        });
        activity.getLifecycle().addObserver((LifecycleEventObserver) (source, event) -> {
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_DESTROY) client.revoke();
        });
        return client;
    }

    private static void main() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
    }

    // Call before every native selection, lock, logout or tap change.
    public void revoke() {
        main();
        clearRetry();
        release();
    }

    private void release() {
        Foreground old = foreground;
        foreground = null;
        try {
            if (active != null) active.flow.close();
        } finally {
            if (old != null) old.onRevoke.run();
        }
    }

    // Capture the native window before asking Core for an operation. A
    // document replacement, even at the same URL, invalidates the capture.
    public Foreground captureDirectAccount(Runnable onRevoke) {
        revoke();
        if (onRevoke == null) return null;
        Foreground next = new Foreground(onRevoke);
        if (!next.current() || !focused()) return null;
        foreground = next;
        return next;
    }

    final class Foreground implements NativeWaveInbox.Window {
        private final String original = web.getUrl();
        private final Object window = web.getWindowToken();
        private final Runnable onRevoke;
        private boolean consumed;

        private Foreground(Runnable onRevoke) {
            this.onRevoke = onRevoke;
        }

        private boolean current() {
            return window != null && window == web.getWindowToken() && trusted(original);
        }

        public boolean live() {
            main();
            return this == foreground && current();
        }

        // Only accept the exact operation returned for the captured selection.
        public void openVerifiedNotification(WaveReader.Selection selected, long received, NativeWaveInbox.Origin origin) {
            main();
            if (selected == null || !live() || consumed || !focused() ||
                    inbox.selected() != selected || !bound(selected)) {
                if (this == foreground) revoke();
                if (selected != null && selected.operation > 0) reader(selected.operation, 0);
                return;
            }
            consumed = true;
            Request request = new Request(this, selected, received, origin == NativeWaveInbox.Origin.FIRST_DOCUMENT);
            active = request;
            // Polling stops while a prompt is visible. Close it at the same
            // deadline even when the user leaves it unanswered.
            long remaining = request.flow.timeLeft();
            if (remaining > 0 && request.ui.postDelayed(request.flow::close, remaining)) {
                request.flow.poll();
            } else {
                request.flow.close();
            }
        }
    }

    private boolean focused() {
        return activity.hasWindowFocus() && web.hasWindowFocus();
    }

    boolean interactive() {
        KeyguardManager lock = activity.getSystemService(KeyguardManager.class);
        UserManager user = activity.getSystemService(UserManager.class);
        PowerManager power = activity.getSystemService(PowerManager.class);
        return !activity.isFinishing() && !activity.isDestroyed() &&
            lock != null && !lock.isDeviceLocked() && user != null && user.isUserUnlocked() &&
            power != null && power.isInteractive() &&
            activity.getBridge() == app && app.getWebView() == web &&
            web.getWebViewClient() == this;
    }

    private boolean trusted(String original) {
        return interactive() && activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED &&
            web.isAttachedToWindow() &&
            web.isShown() && web.getProgress() == 100 && WaveReader.staging(app.getServerUrl()) &&
            WaveReader.staging(original) && original.equals(web.getUrl());
    }

    @Override
    public void onPageStarted(WebView view, String url, Bitmap favicon) {
        documentChanged(url);
        super.onPageStarted(view, url, favicon);
        if (launch != null) launch.observe(Step.START, view, url);
    }

    @Override
    public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
        documentChanged(url);
        super.doUpdateVisitedHistory(view, url, reload);
        if (reload) cancelLaunch();
        else if (launch != null) launch.observe(Step.HISTORY, view, url);
    }

    @Override public void onPageCommitVisible(WebView view, String url) {
        super.onPageCommitVisible(view, url);
        if (launch != null) launch.observe(Step.COMMIT, view, url);
    }

    @Override public void onPageFinished(WebView view, String url) {
        super.onPageFinished(view, url);
        if (launch != null) launch.observe(Step.FINISH, view, url);
    }

    @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        if (request.isForMainFrame()) cancelLaunch();
        super.onReceivedError(view, request, error);
    }

    @Override public void onReceivedHttpError(WebView view, WebResourceRequest request,
                                              WebResourceResponse response) {
        if (request.isForMainFrame()) cancelLaunch();
        super.onReceivedHttpError(view, request, response);
    }

    void awaitHome(WaveTapQueue queue, WaveTapQueue.Source accounts, long received) {
        main();
        FirstDocument gate = new FirstDocument(queue, accounts, inbox, received);
        if (!gate.live()) return;
        launch = new WaveLaunch(this, activity, web, gate);
        launch.start();
    }

    void resumeLaunch() {
        if (launch != null) launch.resume();
    }

    void cancelLaunch() {
        if (launch != null) launch.close(false);
    }

    void finished(WaveLaunch attempt) {
        if (launch == attempt) launch = null;
    }

    // Keep only a message resource. No account, link or approval can be
    // restored from a spent tap while waiting for the first focused window.
    static final class RetryNotice {
        private int pending;

        void offer(int message) { pending = message; }
        void clear() { pending = 0; }

        boolean keepFor(String url, boolean interactive) {
            if (interactive && FirstDocument.home(url)) return true;
            clear();
            return false;
        }

        int take(boolean interactive, boolean resumed, boolean attached, boolean focused) {
            if (!interactive) clear();
            if (!resumed || !attached || !focused) return 0;
            int message = pending;
            clear();
            return message;
        }
    }

    void showRetry(int message) {
        if (retry != null) return;
        pendingRetry.offer(message);
        presentRetry();
    }

    void presentRetry() {
        boolean available = interactive();
        if (!available && retry != null) clearRetry();
        int message = pendingRetry.take(available,
            activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED,
            web.isAttachedToWindow(), focused());
        if (message == 0) return;
        AlertDialog notice = new AlertDialog.Builder(activity)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener(d -> {
                if (retry == d) retry = null;
            }).create();
        retry = notice;
        try {
            notice.show();
        } catch (WindowManager.BadTokenException lostWindow) {
            retry = null;
        }
    }

    private void clearRetry() {
        pendingRetry.clear();
        AlertDialog old = retry;
        retry = null;
        if (old != null) old.dismiss();
    }

    public long documentRevision() { return documentRevision; }

    private void documentChanged(String url) {
        documentRevision++;
        // An initial home load may start after the tap has already failed.
        // Always retire the capture, even when preserving the inert notice.
        if (!pendingRetry.keepFor(url, interactive())) clearRetry();
        release();
    }

    private final class Request implements WaveReader.Host {
        final Handler ui = new Handler(Looper.getMainLooper());
        final Foreground captured;
        final WaveReader flow;
        final boolean continued;
        AlertDialog dialog;

        Request(Foreground captured, WaveReader.Selection selection, long received, boolean continued) {
            this.captured = captured;
            this.continued = continued;
            flow = new WaveReader(this, selection, received, continued);
        }

        public long elapsed() {
            return SystemClock.elapsedRealtime();
        }

        public boolean current(WaveReader.Selection selection) {
            return captured.live() && inbox.selected() == selection;
        }

        public boolean focused() {
            return StageWaveReader.this.focused();
        }

        public long step(long operation, int action) {
            return reader(operation, action);
        }

        public void pollLater() {
            if (!ui.postDelayed(flow::poll, 25)) flow.close();
        }

        public void prompt(Long hint) {
            dialog = new AlertDialog.Builder(activity)
                .setMessage(hint == null ? activity.getString(R.string.reader_wave) :
                    activity.getString(R.string.reader_post, hint.toString()))
                .setNegativeButton(android.R.string.cancel, (d, which) -> flow.close())
                .setOnCancelListener(d -> flow.close())
                .setOnDismissListener(d -> {
                    if (d == dialog) flow.dismissed();
                    else flow.close();
                })
                .setPositiveButton(R.string.reader_open, (d, which) -> flow.tap(
                    d == dialog && dialog.isShowing() && dialog.getWindow() != null &&
                    dialog.getWindow().getDecorView().hasWindowFocus()))
                .create();
            try {
                dialog.show();
            } catch (WindowManager.BadTokenException lostWindow) {
                flow.close();
            }
        }

        public void expired() {
            if (continued) {
                showRetry(R.string.reader_expired);
                return;
            }
            // A platform Toast is announced by TalkBack and cannot accept the
            // retired offer. Opening Notifications is a fresh user decision.
            Toast.makeText(activity, R.string.reader_expired, Toast.LENGTH_LONG).show();
        }

        public void unavailable() {
            showRetry(R.string.reader_unavailable);
        }

        public void clear() {
            ui.removeCallbacksAndMessages(null);
            if (active == this) active = null;
            AlertDialog old = dialog;
            dialog = null;
            if (old != null) {
                old.setOnDismissListener(null);
                old.dismiss();
            }
        }

        public void navigate(String target) {
            if (active == null && captured.live() && focused() && WaveReader.staging(target) && flow.timeLeft() > 0)
                web.loadUrl(target);
        }

        public void finished() {
            // Release the handle immediately. A retry notice has no operation.
            if (foreground == captured) release();
        }
    }
}
