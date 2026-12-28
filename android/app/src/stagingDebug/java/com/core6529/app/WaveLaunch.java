package com.core6529.app;

import android.app.KeyguardManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityNodeInfo;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.FrameLayout;
import androidx.lifecycle.Lifecycle;
import com.core6529.app.FirstDocument.Step;

/** Native continuation for the first home navigation. Never initiates a load. */
final class WaveLaunch {
    private final StageWaveReader reader;
    private final MainActivity activity;
    private final WebView web;
    private final FirstDocument gate;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable expire = () -> close(true);
    private Button button;
    private boolean closed;

    WaveLaunch(StageWaveReader reader, MainActivity activity, WebView web, FirstDocument gate) {
        this.reader = reader;
        this.activity = activity;
        this.web = web;
        this.gate = gate;
    }

    private boolean interactive() {
        KeyguardManager lock = activity.getSystemService(KeyguardManager.class);
        return reader.interactive() && lock != null && !lock.isKeyguardLocked() &&
            FirstDocument.home(activity.getBridge().getServerUrl());
    }

    void start() {
        long remaining = gate.remaining(SystemClock.elapsedRealtime());
        String url = web.getUrl();
        if (remaining == 0 || !interactive() || web.copyBackForwardList().getSize() != 0 ||
                (url != null && !FirstDocument.home(url)) || !ui.postDelayed(expire, remaining)) {
            close(true);
        }
    }

    private boolean focused() {
        return activity.hasWindowFocus() && web.hasWindowFocus() && web.isAttachedToWindow() &&
            web.isShown() && activity.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED;
    }

    void resume() {
        if (!gate.bindScene()) close(true);
    }

    void observe(Step step, WebView view, String url) {
        if (closed) return;
        boolean complete = url != null && url.equals(web.getUrl()) && web.getProgress() == 100;
        if (view != web || !gate.observe(step, url, focused(), interactive(), complete,
                SystemClock.elapsedRealtime())) {
            close(true);
            return;
        }
        if (closed) return;
        if (gate.needsVisual()) {
            // A page finish alone cannot establish which document is on screen.
            web.postVisualStateCallback(1, new WebView.VisualStateCallback() {
                @Override public void onComplete(long id) {
                    if (closed) return;
                    if (id != 1) {
                        close(true);
                        return;
                    }
                    observe(Step.VISUAL, web, web.getUrl());
                    if (!closed) web.postOnAnimation(() -> {
                        if (!closed) observe(Step.CHECK, web, web.getUrl());
                    });
                }
            });
        } else if (step == Step.CHECK) {
            showContinuation();
        } else if (step == Step.CONTINUE) {
            close(false);
        }
    }

    private void showContinuation() {
        // Retire Continue when it can no longer lead to a usable decision.
        long remaining = gate.remaining(SystemClock.elapsedRealtime());
        if (remaining < FirstDocument.MIN_CONTINUE_MS ||
                !ui.postDelayed(expire, remaining - WaveReader.MIN_CONFIRM_MS + 1)) {
            close(true);
            return;
        }
        button = new Button(activity);
        // A touch should click even if the WebView reclaimed input focus.
        // Use ordinary Button touch behavior and request keyboard and
        // accessibility focus separately after attachment.
        button.setText(R.string.reader_continue);
        button.setOnClickListener(view -> {
            if (view != button || !view.hasWindowFocus() || !view.isShown()) {
                close(false);
                return;
            }
            observe(Step.CONTINUE, web, web.getUrl());
        });
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        int margin = (int) (16 * activity.getResources().getDisplayMetrics().density);
        layout.bottomMargin = margin;
        button.setOnApplyWindowInsetsListener((view, insets) -> {
            if (view == button) {
                int bottom = insets.getSystemWindowInsetBottom();
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    bottom = insets.getInsets(WindowInsets.Type.systemBars() |
                        WindowInsets.Type.systemGestures() | WindowInsets.Type.ime()).bottom;
                }
                int left = insets.getSystemWindowInsetLeft();
                int right = insets.getSystemWindowInsetRight();
                if (layout.leftMargin != left || layout.rightMargin != right || layout.bottomMargin != bottom + margin) {
                    layout.setMargins(left, 0, right, bottom + margin);
                    view.setLayoutParams(layout);
                }
            }
            return insets;
        });
        Button added = button;
        activity.addContentView(added, layout);
        added.requestApplyInsets();
        added.post(() -> {
            if (closed || button == null) return;
            if (!interactive() || !focused() || !gate.sameViewer() ||
                    gate.remaining(SystemClock.elapsedRealtime()) < FirstDocument.MIN_CONTINUE_MS) {
                close(true);
                return;
            }
            added.requestFocus();
            if (!closed && button == added) {
                added.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
            }
        });
    }

    void close(boolean notify) {
        if (closed) return;
        closed = true;
        reader.finished(this);
        ui.removeCallbacks(expire);
        if (button != null) {
            button.setOnApplyWindowInsetsListener(null);
            button.setOnClickListener(null);
            if (button.getParent() instanceof ViewGroup) ((ViewGroup) button.getParent()).removeView(button);
            button = null;
        }
        gate.cancel();
        if (notify && interactive() && gate.sameViewer()) {
            int text = gate.remaining(SystemClock.elapsedRealtime()) == 0
                ? R.string.reader_expired : R.string.reader_unavailable;
            reader.showRetry(text);
        }
    }
}
