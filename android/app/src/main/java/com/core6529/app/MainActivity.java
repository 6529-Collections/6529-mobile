package com.core6529.app;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import com.getcapacitor.BridgeActivity;

public class MainActivity extends BridgeActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // App plugins must be registered before the bridge starts.
        registerPlugin(MediaSavePlugin.class);
        super.onCreate(savedInstanceState);
        if (bridge != null) {
            // Replaces Capacitor's client before the first page load reports
            // back; see AppWebViewClient.
            bridge.setWebViewClient(new AppWebViewClient(bridge));
        }
        if (bridge != null && savedInstanceState == null) {
            loadLaunchLink(getIntent());
        }
    }

    /**
     * Opened from an app link: start at the linked page instead of the home
     * page. The bridge has already started loading its server URL; this load
     * replaces it before it completes. The website's handler still receives
     * the link through the App plugin. Links that arrive while the app is
     * running (onNewIntent) and push taps stay with the website's handlers.
     */
    private void loadLaunchLink(Intent intent) {
        if (
            intent == null ||
            !Intent.ACTION_VIEW.equals(intent.getAction()) ||
            intent.getData() == null ||
            (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        ) {
            return;
        }
        String destination = AppLinkDestination.resolve(intent.getData().toString());
        String serverUrl = bridge.getServerUrl();
        if (destination == null || serverUrl == null) {
            return;
        }
        // Only the scheme and host of server.url are used, so the link can
        // never choose the host.
        Uri server = Uri.parse(serverUrl);
        if (server.getScheme() == null || server.getEncodedAuthority() == null) {
            return;
        }
        bridge.getWebView().loadUrl(server.getScheme() + "://" + server.getEncodedAuthority() + destination);
    }
}
