import Capacitor
import Foundation
import UIKit

/// Maps an app link (`mobile6529://navigate/<path>` or
/// `mobile6529://share-connection?...`) to a path on the app's own site, so a
/// cold start can load that page directly.
///
/// It follows the website's deep link handler (`getNativeLinkDestination` and
/// `getMobileDestination` in the website repository) but is stricter: anything
/// unusual returns nil, the app then starts at its normal URL, and the
/// website's handler still navigates once it has loaded. The result is always
/// a root-relative path that is put after the app's own origin, so a link can
/// never choose the host. Android has the same rules in
/// `AppLinkDestination.java`.
enum AppLinkDestination {
    // An explicit build setting avoids depending on URL-type ordering when
    // other plugins register schemes. Missing configuration fails closed.
    static let scheme = (Bundle.main.object(forInfoDictionaryKey: "AppURLScheme") as? String)?.lowercased()
    private static let navigate = "navigate"
    private static let shareConnection = "share-connection"
    private static let shareConnectionPath = "/accept-connection-sharing"

    /// Routes the website never sends app links to (`MOBILE_APP_EXCLUDED_ROUTES` in its
    /// `helpers/mobileAppLinks.ts`). Left to the website's handler.
    private static let excludedRoutes = [
        "/open-mobile",
        "/access",
        "/restricted",
        "/accept-connection-sharing",
        "/app-wallets",
        "/tools/app-wallets",
        "/auth",
        "/api",
        "/tools/api"
    ]

    // RFC 3986 path, query and fragment characters, percent escapes included.
    // The same patterns as on Android.
    private static let pathPattern = makePattern("\\A(?:/(?:[A-Za-z0-9\\-._~!$&'()*+,;=:@]|%[0-9A-Fa-f]{2})*)+\\z")
    private static let queryOrFragmentPattern = makePattern("\\A(?:[A-Za-z0-9\\-._~!$&'()*+,;=:@/?]|%[0-9A-Fa-f]{2})*\\z")

    /// The root-relative path, query and fragment to open, or nil to leave
    /// the link to the website.
    static func resolve(_ link: URL) -> String? {
        guard let scheme = scheme,
              let components = URLComponents(url: link, resolvingAgainstBaseURL: false),
              components.scheme?.lowercased() == scheme,
              components.user == nil,
              components.password == nil,
              components.port == nil,
              let scope = components.percentEncodedHost else {
            return nil
        }

        let rawPath = components.percentEncodedPath
        let path: String
        switch scope {
        case navigate:
            path = rawPath.isEmpty ? "/" : rawPath
            guard matches(pathPattern, path),
                  let decodedPath = path.removingPercentEncoding,
                  isSafePath(decodedPath),
                  !isExcluded(decodedPath) else {
                return nil
            }
        case shareConnection:
            guard rawPath.isEmpty || rawPath == "/" else {
                return nil
            }
            path = shareConnectionPath
        default:
            return nil
        }

        let query = components.percentEncodedQuery
        let fragment = components.percentEncodedFragment
        guard isValidQueryOrFragment(query), isValidQueryOrFragment(fragment) else {
            return nil
        }

        var destination = path
        if let query = query, !query.isEmpty {
            destination += "?" + query
        }
        if let fragment = fragment, !fragment.isEmpty {
            destination += "#" + fragment
        }
        return destination
    }

    /// The destination on the app's own origin (scheme, host and port of
    /// `server.url`).
    static func url(for destination: String, on serverURL: URL) -> URL? {
        guard destination.hasPrefix("/"), !destination.hasPrefix("//"),
              let server = URLComponents(url: serverURL, resolvingAgainstBaseURL: false),
              let serverScheme = server.scheme,
              let host = server.percentEncodedHost, !host.isEmpty else {
            return nil
        }
        let port = server.port.map { ":\($0)" } ?? ""
        return URL(string: "\(serverScheme)://\(host)\(port)\(destination)")
    }

    /// On a cold start from an app link, loads the linked page instead of
    /// the home page. The bridge view controller has already started loading
    /// its server URL; this load replaces it before it completes. Later links
    /// (the app already running) and push taps stay with the website's
    /// handlers.
    static func openLaunchLink(_ link: URL, in viewController: UIViewController?) {
        guard let destination = resolve(link),
              let bridgeViewController = viewController as? CAPBridgeViewController else {
            return
        }
        bridgeViewController.loadViewIfNeeded()
        guard let serverURL = bridgeViewController.bridge?.config.serverURL,
              let target = url(for: destination, on: serverURL),
              let webView = bridgeViewController.webView else {
            return
        }
        // The query can hold a connection share code; log the path only.
        CAPLog.print("⚡️  Opening launch link at \(target.path)")
        webView.load(URLRequest(url: target))
    }

    // MARK: - Private

    private static func makePattern(_ pattern: String) -> NSRegularExpression {
        // The patterns are constants; a failure here is a programming error.
        // swiftlint:disable:next force_try
        return try! NSRegularExpression(pattern: pattern)
    }

    private static func matches(_ pattern: NSRegularExpression, _ value: String) -> Bool {
        let range = NSRange(value.startIndex..<value.endIndex, in: value)
        return pattern.firstMatch(in: value, options: [], range: range) != nil
    }

    private static func isValidQueryOrFragment(_ value: String?) -> Bool {
        guard let value = value else {
            return true
        }
        return matches(queryOrFragmentPattern, value) && value.removingPercentEncoding != nil
    }

    /// The decoded path must still be a single-slash, root-relative path
    /// without backslashes, control characters or dot segments.
    private static func isSafePath(_ path: String) -> Bool {
        guard path.hasPrefix("/"), !path.hasPrefix("//"), !path.contains("\\") else {
            return false
        }
        if path.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7f }) {
            return false
        }
        return !path.split(separator: "/", omittingEmptySubsequences: false)
            .contains(where: { $0 == "." || $0 == ".." })
    }

    private static func isExcluded(_ path: String) -> Bool {
        return excludedRoutes.contains { path == $0 || path.hasPrefix($0 + "/") }
    }
}
