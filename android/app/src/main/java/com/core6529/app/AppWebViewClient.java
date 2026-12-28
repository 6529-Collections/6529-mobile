package com.core6529.app;

import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import com.getcapacitor.Bridge;
import com.getcapacitor.BridgeWebViewClient;

/**
 * Shows the bundled offline page (server.errorPath) only when the web view
 * could not connect.
 *
 * Capacitor's client also loads the error page when the main frame gets any
 * HTTP error status. That would replace the site's own pages for those
 * statuses (for example "not found" for a removed item) with the offline page.
 */
public class AppWebViewClient extends BridgeWebViewClient {

    public AppWebViewClient(Bridge bridge) {
        super(bridge);
    }

    @Override
    public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
        // For the main frame, keep the page the server sent. Only Capacitor's
        // own handling is skipped: no WebViewListener in this app reacts to
        // HTTP errors.
        if (!request.isForMainFrame()) {
            super.onReceivedHttpError(view, request, errorResponse);
        }
    }

    @Override
    public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
        // A load that another load replaced is not a connection failure.
        CharSequence description = error.getDescription();
        if (description != null && description.toString().contains("ERR_ABORTED")) {
            return;
        }
        super.onReceivedError(view, request, error);
    }
}
