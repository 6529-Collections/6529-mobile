import Capacitor
import WebKit

/// Shows the bundled offline page (`server.errorPath`) only when the web view
/// could not connect.
///
/// Capacitor's navigation delegate loads the error page for every failed
/// navigation, including ones WebKit cancels because another navigation
/// replaced them (a link tapped while a page is still loading, or a page that
/// redirects itself). The error page would then interrupt the navigation the
/// person actually started. This delegate sits in front of Capacitor's, drops
/// failures that are not connection errors, and forwards everything else.
final class WebViewErrorFilter: NSObject, WKNavigationDelegate {
    private let capacitorDelegate: WKNavigationDelegate

    private init(forwardingTo capacitorDelegate: WKNavigationDelegate) {
        self.capacitorDelegate = capacitorDelegate
        super.init()
    }

    /// Puts a filter in front of the bridge's navigation delegate. The web
    /// view only keeps a weak reference to its delegate, so the caller must
    /// keep the returned filter alive.
    static func install(in viewController: UIViewController?) -> WebViewErrorFilter? {
        guard let bridgeViewController = viewController as? CAPBridgeViewController else {
            return nil
        }
        bridgeViewController.loadViewIfNeeded()
        guard let webView = bridgeViewController.webView,
              let capacitorDelegate = webView.navigationDelegate else {
            return nil
        }
        let filter = WebViewErrorFilter(forwardingTo: capacitorDelegate)
        webView.navigationDelegate = filter
        return filter
    }

    /// Connection failures (offline, DNS, TLS, timeouts) are URL loading
    /// errors. Cancelled loads and WebKit's own errors (for example a frame
    /// load interrupted by a policy decision) are not.
    static func isConnectionFailure(_ error: Error) -> Bool {
        let error = error as NSError
        return error.domain == NSURLErrorDomain && error.code != NSURLErrorCancelled
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        guard WebViewErrorFilter.isConnectionFailure(error) else {
            CAPLog.print("⚡️  WebView load stopped: \(error.localizedDescription)")
            return
        }
        capacitorDelegate.webView?(webView, didFail: navigation, withError: error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        guard WebViewErrorFilter.isConnectionFailure(error) else {
            CAPLog.print("⚡️  WebView load stopped: \(error.localizedDescription)")
            return
        }
        capacitorDelegate.webView?(webView, didFailProvisionalNavigation: navigation, withError: error)
    }

    // Every other navigation delegate method goes straight to Capacitor.

    override func responds(to aSelector: Selector!) -> Bool {
        return super.responds(to: aSelector) || capacitorDelegate.responds(to: aSelector)
    }

    override func forwardingTarget(for aSelector: Selector!) -> Any? {
        if capacitorDelegate.responds(to: aSelector) {
            return capacitorDelegate
        }
        return super.forwardingTarget(for: aSelector)
    }
}
