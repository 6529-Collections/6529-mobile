package com.core6529.app;

import android.app.Activity;
import android.app.Application;
import android.app.PendingIntent;
import android.os.Bundle;
import android.os.Looper;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import java.util.function.Supplier;

/**
 * Staging debug only. A native account service may bind once before activity
 * creation. No service means no interception and no reader library load.
 */
public final class StageWaveApplication extends Application implements Application.ActivityLifecycleCallbacks {
    private NativeAccountSlot slot;
    private StageWaveTaps taps;
    private MainActivity first;
    private boolean created;
    private boolean attached;
    private boolean newLaunch;
    private long createdAt;
    private boolean disabled;

    @Override public void onCreate() {
        super.onCreate();
        registerActivityLifecycleCallbacks(this);
    }

    private static void main() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Main thread required");
    }

    boolean bind(NativeAccountSlot.Owner owner) {
        main();
        if (created || slot != null || owner == null) return false;
        slot = new NativeAccountSlot(owner);
        taps = new StageWaveTaps(slot);
        return true;
    }

    // Only the service that owns this notification may call this. Declined
    // native actions are never re-sent to Firebase or to a website.
    PendingIntent reserve(NativeAccountSlot.OwnedTap tap) {
        main();
        if (slot == null) return null;
        Supplier<WaveTapQueue.Handle> open = slot.take(tap);
        return open == null ? null : taps.reserve(open);
    }

    // The native owner calls this before logout, lock, renewal or a switch.
    void changing() {
        main();
        if (slot != null) slot.interrupt(taps::cancel, false, true);
    }

    // A saved replacement also needs fresh foreground authorization. Calling
    // this never creates a scene, changes the viewer or replays a spent tap.
    void committed() {
        main();
        if (attached && first != null && first.getLifecycle().getCurrentState() == Lifecycle.State.RESUMED)
            slot.resume();
    }

    @Override public void onActivityCreated(Activity activity, Bundle state) {
        if (!(activity instanceof MainActivity) || disabled) return;
        created = true;
        if (slot == null) return;
        if (first != null) {
            // Ambiguous ownership. Keep all existing web handlers.
            disabled = true;
            first = null;
            attached = false;
            slot.disable(taps::cancel);
            return;
        }
        first = (MainActivity) activity;
        newLaunch = state == null;
        createdAt = android.os.SystemClock.elapsedRealtime();
    }

    @Override public void onActivityStarted(Activity activity) {
        if (disabled || activity != first || attached) return;
        MainActivity host = first;
        // onCreate has finished installing the normal Capacitor client.
        boolean launch = newLaunch;
        // Never deliver a restored launch as a fresh tap. A different,
        // unspent notification still belongs to the saved account.
        if (!launch) taps.discardRestored(host);
        newLaunch = false;
        if (host.isFinishing() || host.isDestroyed()) return;
        // Register before the tap observer. Resume publishes availability
        // first, while pause runs the tap observer's revocation first.
        host.getLifecycle().addObserver((LifecycleEventObserver) (source, event) -> {
            if (first != host || !attached) return;
            if (event == Lifecycle.Event.ON_RESUME) slot.resume();
            if (event == Lifecycle.Event.ON_PAUSE) slot.interrupt(() -> {}, false, false);
        });
        slot.attached();
        attached = taps.attach(host, launch ? host.getIntent() : null, createdAt);
        if (!attached) {
            slot.interrupt(taps::cancel, true, false);
            first = null;
        }
    }

    @Override public void onActivityDestroyed(Activity activity) {
        if (activity != first) return;
        first = null;
        attached = false;
        newLaunch = false;
        // Detach the scene and revoke delivered or waiting work. An unspent
        // notification belongs to the saved account, not the destroyed window.
        slot.interrupt(taps::detach, true, false);
    }

    @Override public void onActivityResumed(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
}
