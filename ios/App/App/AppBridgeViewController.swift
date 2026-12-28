import Capacitor
import WebKit

/// Keep plugin calls and native prompts on the app's own main frame,
/// even when a build allows navigation to another origin. Capacitor 8.7
/// also checks frame origins. These guards keep the app's narrower trust
/// policy and let WebKit ask about capture access from other origins.
final class AppBridgeViewController: CAPBridgeViewController {
    // WKWebView holds its UI delegate weakly.
    private var uiDelegateGuard: AppUIDelegateGuard?
    #if DEBUG && STAGING_DIRECT_READER
    private var activeReader: ReaderSceneOwner?
    #endif

    override func instanceDescriptor() -> InstanceDescriptor {
        let descriptor = super.instanceDescriptor()
        if let serverURL = descriptor.serverURL,
           let url = URL(string: serverURL),
           url.path.isEmpty,
           url.query == nil,
           url.fragment == nil {
            descriptor.serverURL = serverURL + "/"
        }
        return descriptor
    }

    override func capacitorDidLoad() {
        super.capacitorDidLoad()

        guard let capacitorBridge = bridge as? CapacitorBridge,
              let appOrigin = AppOrigin(url: capacitorBridge.config.serverURL) else {
            return
        }

        let delegationHandler = capacitorBridge.webViewDelegationHandler
        let contentController = delegationHandler.contentController
        contentController.removeScriptMessageHandler(forName: AppOriginGuard.handlerName)
        contentController.add(
            AppOriginGuard(forwardingTo: delegationHandler, appOrigin: appOrigin),
            name: AppOriginGuard.handlerName
        )

        let uiGuard = AppUIDelegateGuard(forwardingTo: delegationHandler, appOrigin: appOrigin)
        uiDelegateGuard = uiGuard
        webView?.uiDelegate = uiGuard
        capacitorBridge.registerPluginInstance(PinnedRowHapticsPlugin())
        capacitorBridge.registerPluginInstance(AppStorefrontPlugin())
        capacitorBridge.registerPluginInstance(NotificationSettingsPlugin())
        capacitorBridge.registerPluginInstance(ArtworkPhotosPlugin())
        capacitorBridge.registerPluginInstance(MediaSharePlugin())
    }
}

/// A web origin: scheme, host and port, with the scheme's default port
/// stored as 0, the way `WKSecurityOrigin` reports it.
struct AppOrigin: Equatable {
    let scheme: String
    let host: String
    let port: Int

    init?(url: URL) {
        guard let scheme = url.scheme?.lowercased(),
              let host = url.host?.lowercased(),
              !host.isEmpty else {
            return nil
        }
        self.init(scheme: scheme, host: host, port: url.port ?? 0)
    }

    init(securityOrigin: WKSecurityOrigin) {
        self.init(
            scheme: securityOrigin.protocol.lowercased(),
            host: securityOrigin.host.lowercased(),
            port: securityOrigin.port
        )
    }

    private init(scheme: String, host: String, port: Int) {
        self.scheme = scheme
        self.host = host
        self.port = port == AppOrigin.defaultPort(for: scheme) ? 0 : port
    }

    private static func defaultPort(for scheme: String) -> Int {
        switch scheme {
        case "https":
            return 443
        case "http":
            return 80
        default:
            return 0
        }
    }
}

/// Forwards bridge messages to Capacitor only from the main frame of the
/// app's own origin and drops the rest.
final class AppOriginGuard: NSObject, WKScriptMessageHandler {
    static let handlerName = "bridge"

    // Weak: the delegation handler owns the content controller that retains
    // this guard.
    private weak var handler: WKScriptMessageHandler?
    private let appOrigin: AppOrigin

    init(forwardingTo handler: WKScriptMessageHandler, appOrigin: AppOrigin) {
        self.handler = handler
        self.appOrigin = appOrigin
        super.init()
    }

    func userContentController(_ userContentController: WKUserContentController,
                               didReceive message: WKScriptMessage) {
        let frame = message.frameInfo
        guard frame.isMainFrame, AppOrigin(securityOrigin: frame.securityOrigin) == appOrigin else {
            CAPLog.print("⚡️  Ignored a bridge message from outside the app's origin")
            return
        }
        handler?.userContentController(userContentController, didReceive: message)
    }
}

/// Sits in front of Capacitor's UI delegate. Capacitor's cookie and HTTP
/// prompts are answered only for the app's own origin, and capture and
/// motion permission is granted silently only to the app's own origin.
/// Everything else is forwarded to Capacitor unchanged.
final class AppUIDelegateGuard: NSObject, WKUIDelegate {
    private static let capacitorPromptTypes: Set<String> = [
        "CapacitorCookies.get",
        "CapacitorCookies.set",
        "CapacitorCookies.isEnabled",
        "CapacitorHttp"
    ]

    private weak var target: WebViewDelegationHandler?
    private let appOrigin: AppOrigin

    init(forwardingTo target: WebViewDelegationHandler, appOrigin: AppOrigin) {
        self.target = target
        self.appOrigin = appOrigin
        super.init()
    }

    override func responds(to aSelector: Selector!) -> Bool {
        return super.responds(to: aSelector) || (target?.responds(to: aSelector) ?? false)
    }

    override func forwardingTarget(for aSelector: Selector!) -> Any? {
        if let target = target, target.responds(to: aSelector) {
            return target
        }
        return super.forwardingTarget(for: aSelector)
    }

    private func isAppOrigin(_ origin: WKSecurityOrigin) -> Bool {
        return AppOrigin(securityOrigin: origin) == appOrigin
    }

    private static func isCapacitorPrompt(_ prompt: String) -> Bool {
        guard let data = prompt.data(using: .utf8),
              let payload = try? JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed) as? [String: Any],
              let type = payload["type"] as? String else {
            return false
        }
        return capacitorPromptTypes.contains(type)
    }

    func webView(_ webView: WKWebView,
                 runJavaScriptTextInputPanelWithPrompt prompt: String,
                 defaultText: String?,
                 initiatedByFrame frame: WKFrameInfo,
                 completionHandler: @escaping (String?) -> Void) {
        if AppUIDelegateGuard.isCapacitorPrompt(prompt),
           !(frame.isMainFrame && isAppOrigin(frame.securityOrigin)) {
            CAPLog.print("⚡️  Ignored a Capacitor prompt from outside the app's origin")
            completionHandler(nil)
            return
        }
        guard let target = target else {
            completionHandler(nil)
            return
        }
        target.webView(webView,
                       runJavaScriptTextInputPanelWithPrompt: prompt,
                       defaultText: defaultText,
                       initiatedByFrame: frame,
                       completionHandler: completionHandler)
    }

    func webView(_ webView: WKWebView,
                 requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(isAppOrigin(origin) ? .grant : .prompt)
    }

    func webView(_ webView: WKWebView,
                 requestDeviceOrientationAndMotionPermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(isAppOrigin(origin) ? .grant : .prompt)
    }
}

#if DEBUG && STAGING_DIRECT_READER
import UIKit
import WebKit
struct WaveInboxOffer {
    let revision: UUID
    let notification: Int64
    let waveID: UUID
    let activeProfileID: String
    let serialNo: Int64
    let hadHint: Bool
}

struct ReaderBinding: Equatable {
    let generation: UUID
    let profile: String
    let address: String
    let tap: UUID
    let notification: Int64
    let wave: UUID
    let serial: Int64?

    // The native operation owns the route. Confirm every field before a prompt.
    func matches(operation: Int64) -> Bool {
        guard operation > 0, notification > 0, notification < 9_007_199_254_740_991,
              serial.map({ $0 > 0 && $0 <= 9_007_199_254_740_991 }) ?? true,
              address.utf8.count == 42,
              address.range(of: "^0x[0-9a-f]{40}$", options: .regularExpression) != nil,
              (1...128).contains(profile.utf8.count),
              profile.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") })
        else { return false }
        var data: [UInt8] = [1, UInt8(profile.utf8.count)]
        withUnsafeBytes(of: notification.littleEndian) { data.append(contentsOf: $0) }
        withUnsafeBytes(of: (serial ?? 0).littleEndian) { data.append(contentsOf: $0) }
        data.append(contentsOf: address.utf8)
        data.append(contentsOf: wave.uuidString.lowercased().utf8)
        data.append(contentsOf: profile.utf8)
        data.append(contentsOf: repeatElement(UInt8(0), count: 128 - profile.utf8.count))
        var route = Core6529RouteV1()
        guard data.count == MemoryLayout<Core6529RouteV1>.size else { return false }
        withUnsafeMutableBytes(of: &route) { $0.copyBytes(from: data) }
        return core6529_reader_matches_v1(operation, route) == 1
    }
}

@MainActor protocol ReaderAuthority: AnyObject {
    // Return nil for guests, proxies, stale selections, untrusted documents or locked readers.
    func selection(in view: WKWebView) -> ReaderBinding?
    var receipt: ReaderReceipt { get }
    // Notice only. The operation may have already expired and been revoked.
    func stillViewing(_ binding: ReaderBinding, in view: WKWebView) -> Bool
    func observeInvalidation(_ revoke: @escaping () -> Void) -> () -> Void
    func prepare(notification: Int64) async -> WaveInboxOffer?
    // Must recheck the selected reader with Core and consume the tap once across all scenes.
    func confirm(_ offer: WaveInboxOffer, consumeConsent: @escaping @MainActor () -> Bool) async -> WaveInboxOffer?
    func revoke()
}

@MainActor private final class ReaderConsentPanel: UIView {
    var decline: (() -> Void)?
    let title = UILabel()

    static func make(in window: UIWindow, message: String, actions: [UIButton]) -> ReaderConsentPanel {
        let panel = ReaderConsentPanel(frame: window.bounds)
        let title = panel.title
        panel.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        panel.backgroundColor = .systemBackground
        panel.accessibilityViewIsModal = true
        title.font = .preferredFont(forTextStyle: .headline)
        title.adjustsFontForContentSizeCategory = true
        title.numberOfLines = 0
        title.textAlignment = .center
        title.text = message
        title.accessibilityTraits.insert(.header)
        for button in actions {
            button.titleLabel?.font = .preferredFont(forTextStyle: .body)
            button.titleLabel?.adjustsFontForContentSizeCategory = true
            button.titleLabel?.numberOfLines = 0
            button.titleLabel?.textAlignment = .center
            button.titleLabel?.lineBreakMode = .byWordWrapping
            button.setContentCompressionResistancePriority(.required, for: .vertical)
        }
        let stack = UIStackView(arrangedSubviews: [title])
        for button in actions { stack.addArrangedSubview(button) }
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        let scroll = UIScrollView()
        scroll.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(scroll)
        scroll.addSubview(stack)
        let safe = panel.safeAreaLayoutGuide
        let content = scroll.contentLayoutGuide
        let frame = scroll.frameLayoutGuide
        let center = stack.centerYAnchor.constraint(equalTo: frame.centerYAnchor)
        center.priority = .defaultLow
        NSLayoutConstraint.activate([
            scroll.leadingAnchor.constraint(equalTo: safe.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: safe.trailingAnchor),
            scroll.topAnchor.constraint(equalTo: safe.topAnchor),
            scroll.bottomAnchor.constraint(equalTo: safe.bottomAnchor),
            stack.widthAnchor.constraint(equalTo: frame.widthAnchor, constant: -48),
            stack.leadingAnchor.constraint(equalTo: content.leadingAnchor, constant: 24),
            stack.trailingAnchor.constraint(equalTo: content.trailingAnchor, constant: -24),
            stack.topAnchor.constraint(greaterThanOrEqualTo: content.topAnchor, constant: 24),
            stack.bottomAnchor.constraint(equalTo: content.bottomAnchor, constant: -24),
            center
        ] + actions.map { $0.heightAnchor.constraint(greaterThanOrEqualToConstant: 48) })
        return panel
    }

    override func accessibilityPerformEscape() -> Bool {
        guard let decline else { return false }
        decline()
        return true
    }
}

@MainActor final class ReaderSceneOwner: NSObject {
    private weak var web: WKWebView?
    private weak var scene: UIWindowScene?
    private let authority: ReaderAuthority
    private var epoch = UUID()
    private var pending: (ReaderBinding, UUID, Int64)?
    private var consent = ReaderConsentState.idle
    private var notice = ReaderNotice()
    func takeExpiryNotice() -> Bool { notice.take() }
    private var stop: (() -> Void)?
    private var loading: NSKeyValueObservation?
    private var route: NSKeyValueObservation?
    private var closed = false
    private var waiting: CheckedContinuation<Bool, Never>?
    private var cover: UIView?
    private var timeout: Task<Void, Never>?

    init?(web: WKWebView, authority: ReaderAuthority) {
        guard let active = web.window?.windowScene else { return nil }
        self.web = web
        self.scene = active
        self.authority = authority
        super.init()
        let center = NotificationCenter.default
        for name in [UIScene.willDeactivateNotification, UIScene.didEnterBackgroundNotification] {
            center.addObserver(self, selector: #selector(invalidate), name: name, object: active)
        }
        center.addObserver(self, selector: #selector(close), name: UIScene.didDisconnectNotification, object: active)
        center.addObserver(self, selector: #selector(invalidate),
                           name: UIApplication.protectedDataWillBecomeUnavailableNotification, object: nil)
        stop = authority.observeInvalidation { [weak self] in self?.invalidate() }
        // WebKit delivers UI observations on main. Stop trusting any reloaded document,
        // even one whose address matches the staging location again.
        loading = web.observe(\.isLoading, options: [.new]) { [weak self] _, change in
            guard change.newValue == true else { return }
            MainActor.assumeIsolated { self?.close() }
        }
        route = web.observe(\.url, options: [.new]) { [weak self] _, _ in
            MainActor.assumeIsolated { self?.invalidate() }
        }
    }

    @objc private func invalidate() {
        revoke()
    }
    func revoke() {
        epoch = UUID()
        pending = nil
        timeout?.cancel()
        timeout = nil
        consent = .idle
        finish(false)
        authority.revoke()
    }
    @objc func close() {
        guard !closed else { return }
        closed = true
        stop?()
        stop = nil
        loading?.invalidate()
        route?.invalidate()
        NotificationCenter.default.removeObserver(self)
        revoke()
    }

    private func foregroundWeb() -> WKWebView? {
        guard !closed, let web, let scene, web.window?.windowScene === scene,
              web.window?.isKeyWindow == true, scene.activationState == .foregroundActive,
              UIApplication.shared.applicationState == .active, UIApplication.shared.isProtectedDataAvailable,
              !web.isLoading, !web.isHidden, web.alpha > 0, !web.bounds.isEmpty,
              isStagingReaderURL(web.url) else { return nil }
        return web
    }
    private func current() -> ReaderBinding? {
        guard let web = foregroundWeb(), let selected = authority.selection(in: web),
              !selected.profile.isEmpty, selected.serial.map({ $0 > 0 && $0 <= 9_007_199_254_740_991 }) ?? true,
              selected.notification > 0, selected.notification < 9_007_199_254_740_991,
              selected.address.range(of: "^0x[0-9a-f]{40}$", options: .regularExpression) != nil
        else { return nil }
        return selected
    }
    func trusted(_ view: WKWebView) -> Bool { view === web && current() != nil }
    func prepare(notification: Int64) async -> WaveInboxOffer? {
        guard pending == nil, let viewer = current(), viewer.notification == notification else { return nil }
        let token = epoch
        consent = .preparing
        guard let proposal = await authority.prepare(notification: notification),
              current() == viewer, token == epoch, proposal.notification == notification,
              proposal.activeProfileID == viewer.profile, proposal.waveID == viewer.wave, proposal.serialNo > 0, proposal.serialNo <= 9_007_199_254_740_991,
              proposal.hadHint == (viewer.serial != nil), viewer.serial == nil || viewer.serial == proposal.serialNo,
              authority.receipt.isLive() else {
            if epoch == token { retire(viewer, expired: !authority.receipt.isLive()) }
            return nil
        }
        pending = (viewer, proposal.revision, proposal.serialNo)
        let deadline = authority.receipt.deadline
        timeout = Task { @MainActor [weak self] in
            do { try await ContinuousClock().sleep(until: deadline) } catch { return }
            guard let self, !Task.isCancelled, self.epoch == token else { return }
            self.retire(viewer, expired: true)
        }
        return proposal
    }
    private func retire(_ viewer: ReaderBinding, expired: Bool) {
        let sameViewer = foregroundWeb().map { authority.stillViewing(viewer, in: $0) } ?? false
        let notify = consent.retire(expired: expired, sameViewer: sameViewer)
        revoke()
        notice.record(notify)
    }
    func consume(_ offer: WaveInboxOffer) async -> WaveInboxOffer? {
        guard let (viewer, revision, serial) = pending, revision == offer.revision,
              viewer.notification == offer.notification, viewer.profile == offer.activeProfileID,
              viewer.wave == offer.waveID, offer.serialNo == serial, offer.hadHint == (viewer.serial != nil) else { return nil }
        pending = nil
        let token = epoch
        var allowed = false
        var confirmed = false
        defer {
            allowed = false
            if token == epoch {
                timeout?.cancel()
                timeout = nil
                if !confirmed { retire(viewer, expired: !authority.receipt.isLive()) }
            }
        }
        guard viewer == current(), token == epoch, authority.receipt.isLive(),
              await requestConsent(viewer), viewer == current(), token == epoch else { return nil }
        allowed = true
        let final = await authority.confirm(offer) { [weak self] in
            guard let self, allowed, self.current() == viewer, self.epoch == token,
                  self.authority.receipt.isLive() else { return false }
            allowed = false
            return true
        }
        guard !allowed, let final, final.revision != revision, final.waveID == viewer.wave, final.serialNo == serial, final.hadHint == offer.hadHint,
              final.notification == viewer.notification, final.activeProfileID == viewer.profile,
              token == epoch, current() == viewer, authority.receipt.isLive()
        else { return nil }
        confirmed = true
        return final
    }

    func finishNavigation(_ viewer: ReaderBinding, loaded: Bool) {
        guard !closed, consent != .idle, !loaded, !authority.receipt.isLive() else { return }
        retire(viewer, expired: true)
    }

    private func requestConsent(_ viewer: ReaderBinding) async -> Bool {
        guard let window = web?.window, cover == nil else { return false }
        let message = NSLocalizedString("wave_notification.consent.title",
            value: "Open this Wave with the current account? This request expires shortly.",
            comment: "Time-limited native Wave notification")
        let open = UIButton(type: .system)
        let cancel = UIButton(type: .system)
        open.setTitle(NSLocalizedString("wave_notification.consent.open",
            value: "Open Wave", comment: "Confirm opening a Wave"), for: .normal)
        cancel.setTitle(NSLocalizedString("wave_notification.consent.cancel",
            value: "Cancel", comment: "Decline opening a Wave"), for: .normal)
        open.addTarget(self, action: #selector(accept), for: .touchUpInside)
        cancel.addTarget(self, action: #selector(decline), for: .touchUpInside)
        let panel = ReaderConsentPanel.make(in: window, message: message, actions: [open, cancel])
        panel.decline = { [weak self] in self?.finish(false) }
        guard let view = foregroundWeb(), view.window === window, !Task.isCancelled,
              authority.selection(in: view) == viewer, !closed, consent == .preparing else { return false }
        guard authority.receipt.canPresentConsent() else {
            // Retire rather than flashing a dialog with no usable decision time.
            retire(viewer, expired: true)
            return false
        }
        return await withCheckedContinuation { continuation in
            waiting = continuation
            consent = .prompting
            cover = panel
            window.addSubview(panel)
            panel.layoutIfNeeded()
            if cover === panel {
                UIAccessibility.post(notification: .screenChanged, argument: panel.title)
            }
        }
    }
    @objc private func accept() { finish(true) }
    @objc private func decline() { finish(false) }
    private func finish(_ result: Bool) {
        let continuation = waiting
        if continuation != nil { consent = result ? .accepted : .idle }
        waiting = nil
        cover?.removeFromSuperview()
        cover = nil
        if continuation != nil, web?.window?.isKeyWindow == true {
            UIAccessibility.post(notification: .screenChanged, argument: web)
        }
        continuation?.resume(returning: result)
    }
}

import Foundation
import WebKit

/// Native only. The session coordinator associates this immutable snapshot with
/// the Rust operation it installed. No WebView or push field can mint a handle.
@MainActor final class ReaderCoreAdapter: ReaderAuthority {
    private weak var web: WKWebView?
    private let viewer: ReaderBinding
    private let handle: Int64
    private let active: @MainActor () -> ReaderBinding?
    private var invalidated: (() -> Void)?
    private var pending: WaveInboxOffer?
    private var requested = false
    private var closed = false
    let receipt: ReaderReceipt

    init?(web: WKWebView, viewer: ReaderBinding, handle: Int64,
          receipt: ReaderReceipt, active: @escaping @MainActor () -> ReaderBinding?) {
        // The synchronous owner and Core calls can consume the remaining time.
        guard handle > 0, receipt.isLive(), active() == viewer, viewer.matches(operation: handle),
              receipt.isLive() else {
            if handle > 0 { _ = core6529_reader_v2(handle, 0) }
            return nil
        }
        self.web = web
        self.viewer = viewer
        self.handle = handle
        self.receipt = receipt
        self.active = active
    }

    private var current: Bool {
        !closed && web != nil && active() == viewer && !Task.isCancelled &&
            receipt.isLive()
    }

    func stillViewing(_ binding: ReaderBinding, in view: WKWebView) -> Bool {
        web === view && viewer == binding && active() == viewer && !Task.isCancelled
    }

    func selection(in view: WKWebView) -> ReaderBinding? {
        guard web === view, current else { return nil }
        return viewer
    }

    func observeInvalidation(_ revoke: @escaping () -> Void) -> () -> Void {
        invalidated = revoke
        return { [weak self] in self?.invalidated = nil }
    }

    // Invoke synchronously from the native owner on a session / scene change.
    func ownerChanged() {
        let retire = invalidated
        invalidated = nil
        revoke()
        retire?()
    }

    func revoke() {
        guard !closed else { return }
        closed = true
        pending = nil
        _ = core6529_reader_v2(handle, 0)
    }

    private func poll(_ operation: Int32) async -> Int64? {
        while current {
            let n = core6529_reader_v2(handle, operation)
            guard n >= 0 else { break }
            if n > 0 {
                guard current, n <= 9_007_199_254_740_991,
                      viewer.serial == nil || viewer.serial == n else { break }
                return n
            }
            do { try await Task.sleep(nanoseconds: 25_000_000) }
            catch { break }
        }
        revoke()
        return nil
    }

    private func projection(_ n: Int64) -> WaveInboxOffer {
        WaveInboxOffer(revision: UUID(), notification: viewer.notification,
                       waveID: viewer.wave, activeProfileID: viewer.profile,
                       serialNo: n, hadHint: viewer.serial != nil)
    }

    func prepare(notification: Int64) async -> WaveInboxOffer? {
        guard current, !requested, viewer.notification == notification else { revoke(); return nil }
        requested = true
        guard let n = await poll(1), current else { revoke(); return nil }
        let offer = projection(n)
        pending = offer
        return offer
    }

    func confirm(_ offer: WaveInboxOffer, consumeConsent: @escaping @MainActor () -> Bool) async -> WaveInboxOffer? {
        guard current, let saved = pending else { revoke(); return nil }
        pending = nil
        guard saved.revision == offer.revision, saved.notification == offer.notification,
              saved.activeProfileID == offer.activeProfileID, saved.serialNo == offer.serialNo,
              saved.hadHint == offer.hadHint, saved.waveID == offer.waveID,
              consumeConsent(), current,
              core6529_reader_v2(handle, 2) == saved.serialNo,
              let n = await poll(3), n == saved.serialNo, current else { revoke(); return nil }
        return projection(n)
    }
}
#endif
#if DEBUG && STAGING_DIRECT_READER
import UIKit
import WebKit

/// Called on the shared native account lane, never by a script message.
/// An active selection is supplied by the ordinary account coordinator.
/// If the coordinator, OS action or reader grant is absent, do nothing.
extension AppBridgeViewController {
    @MainActor func endReader() {
        activeReader?.close()
        activeReader = nil
    }

    @MainActor func openVerifiedNotification(
        viewer: ReaderBinding,
        operation: Int64,
        receipt: ReaderReceipt,
        needsNotice: @MainActor () -> Void,
        selected: @escaping @MainActor () -> ReaderBinding?
    ) async -> Bool {
        guard operation > 0 else { return false }
        guard receipt.isLive(), selected() == viewer, let web = webView, uiDelegateGuard != nil,
              Bundle.main.bundleIdentifier == "com.core6529staging.app",
              let origin = bridge?.config.serverURL, isStagingReaderURL(origin),
              isStagingReaderURL(web.url), let original = web.url else {
            _ = core6529_reader_v2(operation, 0)
            return false
        }
        endReader()
        guard let authority = ReaderCoreAdapter(web: web, viewer: viewer, handle: operation,
                                                receipt: receipt, active: selected)
        else { return false }
        guard let owner = ReaderSceneOwner(web: web, authority: authority) else {
            authority.revoke()
            return false
        }
        activeReader = owner
        var loaded = false
        defer {
            if activeReader === owner {
                owner.finishNavigation(viewer, loaded: loaded)
                if owner.takeExpiryNotice() { needsNotice() }
            }
            owner.close()
            if activeReader === owner { activeReader = nil }
        }
        guard let proposal = await owner.prepare(notification: viewer.notification),
              activeReader === owner, selected() == viewer, web.url == original,
              let confirmed = await owner.consume(proposal),
              activeReader === owner, selected() == viewer, !Task.isCancelled,
              web === webView, web.url == original, owner.trusted(web),
              confirmed.waveID == viewer.wave,
              confirmed.activeProfileID == viewer.profile,
              confirmed.notification == viewer.notification,
              confirmed.hadHint == (viewer.serial != nil),
              confirmed.serialNo > 0, confirmed.serialNo <= 9_007_199_254_740_991
        else { return false }

        var url = URLComponents()
        url.scheme = "https"
        url.host = "staging.6529.io"
        url.path = "/waves/" + confirmed.waveID.uuidString.lowercased()
        if let requested = viewer.serial {
            guard requested == confirmed.serialNo else { return false }
            url.queryItems = [URLQueryItem(name: "serialNo", value: String(confirmed.serialNo))]
        }
        guard let target = url.url, isStagingReaderURL(target) else { return false }
        let request = URLRequest(url: target)
        // A synchronous owner check or request construction can consume the final millisecond.
        guard activeReader === owner, selected() == viewer, web.url == original,
              owner.trusted(web), receipt.isLive() else { return false }
        loaded = web.load(request) != nil
        return loaded
    }
}

private func isStagingReaderURL(_ url: URL?) -> Bool {
    guard let url else { return false }
    return url.scheme == "https" && url.host == "staging.6529.io" &&
        (url.port == nil || url.port == 443) && url.user == nil && url.password == nil
}
#endif

#if DEBUG && STAGING_DIRECT_READER
/// Local lifetime only. A key window cannot assert identity or supply an
/// account. The native account owner must also verify the same generation.
@MainActor
final class OwnerSelection: NSObject {
    private weak var shell: AppBridgeViewController?
    private weak var document: WKWebView?
    private weak var window: UIWindow?
    private let original: URL
    private(set) var active = true
    private var change: NSKeyValueObservation?
    private var navigation: NSKeyValueObservation?
    private var close: (() -> Void)?

    init?(shell: AppBridgeViewController, revoked: @escaping () -> Void) {
        guard let web = shell.webView, let url = web.url,
              let window = web.window, let scene = window.windowScene else { return nil }
        self.shell = shell
        self.window = window
        document = web
        original = url
        super.init()
        guard foreground else { return nil }
        close = revoked
        let center = NotificationCenter.default
        for name in [UIScene.willDeactivateNotification, UIScene.didEnterBackgroundNotification,
                     UIScene.didDisconnectNotification] {
            center.addObserver(self, selector: #selector(cancel), name: name, object: scene)
        }
        center.addObserver(self, selector: #selector(cancel),
                           name: UIWindow.didResignKeyNotification, object: window)
        center.addObserver(self, selector: #selector(cancel),
                           name: UIApplication.protectedDataWillBecomeUnavailableNotification, object: nil)
        // Even same-document history, hash or URL changes end the captured
        // route. A return to the original URL cannot restore a spent action.
        navigation = web.observe(\.url, options: [.new]) { [weak self] _, _ in
            MainActor.assumeIsolated { self?.cancel() }
        }
        change = web.observe(\.isLoading, options: [.new]) { [weak self] _, event in
            if event.newValue == true {
                MainActor.assumeIsolated { self?.cancel() }
            }
        }
    }

    var foreground: Bool {
        guard active, UIApplication.shared.isProtectedDataAvailable,
              UIApplication.shared.applicationState == .active,
              let window, window.isKeyWindow, !window.isHidden,
              window.windowScene?.activationState == .foregroundActive,
              let shell, shell.viewIfLoaded?.window === window,
              let document, shell.webView === document, document.window === window,
              document.url == original, !document.isLoading else { return false }
        return true
    }

    @objc func cancel() {
        guard active else { return }
        active = false
        NotificationCenter.default.removeObserver(self)
        change?.invalidate()
        change = nil
        navigation?.invalidate()
        navigation = nil
        let revoke = close
        close = nil
        revoke?()
    }
}

extension AppBridgeViewController {
    /// This is exclusively for trusted native callers. Never register it as
    /// a script message, nor use foreground status as an authentication proof.
    @MainActor func captureDirectAccount(revoked: @escaping () -> Void) -> OwnerSelection? {
        guard let base = bridge?.config.serverURL, isStagingReaderURL(base),
              isStagingReaderURL(webView?.url),
              Bundle.main.bundleIdentifier == "com.core6529staging.app" else { return nil }
        return OwnerSelection(shell: self, revoked: revoked)
    }
}
#endif

#if DEBUG && STAGING_DIRECT_READER
import UIKit
import WebKit

/// One in-process lease from the native account service. The service retains
/// its Core Delivery until close() and returns nil after any invalidation.
@MainActor protocol StageWaveLease: AnyObject {
    var operation: Int64 { get }
    var binding: ReaderBinding? { get }
    func close()
}

/// Never constructed from a notification payload or page message.
@MainActor final class StageWaveEvent {
    let generation: UUID
    fileprivate let receipt: ReaderReceipt
    private var acquire: (() -> StageWaveLease?)?

    init(generation: UUID, receipt: ReaderReceipt, acquire: @escaping () -> StageWaveLease?) {
        self.receipt = receipt
        self.generation = generation
        self.acquire = acquire
    }

    fileprivate func take() -> (() -> StageWaveLease?)? {
        defer { acquire = nil }
        return acquire
    }
}

/// The service calls interrupt before a switch, lock or sign-out, and keeps
/// the saved generation separate from the shorter-lived scene grant.
@MainActor final class StageWaveHost {
    private let saved: () -> UUID?
    private weak var shell: AppBridgeViewController?
    private var capture: OwnerSelection?
    private var held: StageWaveLease?
    private weak var notice: ReaderConsentPanel?
    private var revision = UUID()
    private var closing = false

    init(shell: AppBridgeViewController, saved: @escaping () -> UUID?) {
        self.shell = shell
        self.saved = saved
    }

    func interrupt() {
        guard !closing else { return }
        closing = true
        defer { closing = false }
        revision = UUID()
        let alert = notice
        let window = alert?.window
        notice = nil
        alert?.removeFromSuperview()
        let old = held
        held = nil
        let document = capture
        capture = nil
        shell?.endReader()
        document?.cancel()
        old?.close()
        // Both a user dismissal and a route or account change remove the
        // modal panel. Let UIKit select the next visible element, never
        // restore focus to the old viewer or the page behind a presentation.
        if let window, ReaderNotice.restoreFocus(
            keyWindow: window.isKeyWindow && !window.isHidden,
            foreground: UIApplication.shared.applicationState == .active &&
                window.windowScene?.activationState == .foregroundActive,
            unlocked: UIApplication.shared.isProtectedDataAvailable
        ) {
            UIAccessibility.post(notification: .screenChanged, argument: nil)
        }
    }

    func deliver(_ event: StageWaveEvent) async -> Bool {
        guard let acquire = event.take(), !closing, !Task.isCancelled, event.receipt.isLive() else { return false }
        interrupt()
        let id = revision
        defer { if revision == id && notice == nil { interrupt() } }
        guard let shell, !Task.isCancelled, saved() == event.generation, revision == id,
              let document = shell.captureDirectAccount(revoked: { [weak self] in
                  guard let self, self.revision == id else { return }
                  self.interrupt()
              }) else { return false }
        guard revision == id else { document.cancel(); return false }
        capture = document
        guard document.foreground, event.receipt.isLive(), let lease = acquire() else { return false }
        guard revision == id else { lease.close(); return false }
        held = lease
        let operation = lease.operation
        guard let viewer = lease.binding, viewer.generation == event.generation,
              saved() == event.generation, document.foreground, !Task.isCancelled,
              operation > 0, revision == id else { return false }
        var notify = false
        let loaded = await shell.openVerifiedNotification(viewer: viewer, operation: operation,
                                                          receipt: event.receipt, needsNotice: { notify = true }) {
            [weak self, weak lease, weak document] in
            guard let self, let lease, let document,
                  self.revision == id, self.held === lease, self.capture === document,
                  document.foreground, self.saved() == event.generation,
                  lease.operation == operation, lease.binding == viewer,
                  self.revision == id else { return nil }
            return viewer
        }
        // Reading a lease can synchronously invalidate its owner.
        if notify, !loaded, revision == id, held === lease, lease.binding == viewer, revision == id {
            // Release the operation before presenting any informational UI.
            held = nil
            lease.close()
            showExpiry(for: viewer.generation, revision: id)
        }
        return loaded
    }

    private func canNotify(_ generation: UUID, _ id: UUID) -> Bool {
        guard id == revision, !closing, let document = capture else { return false }
        return ReaderNotice.allowed(released: held == nil, sameViewer: saved() == generation,
                                    foreground: document.foreground, cancelled: Task.isCancelled)
            && revision == id
    }

    private func showExpiry(for generation: UUID, revision id: UUID) {
        guard canNotify(generation, id), let window = shell?.viewIfLoaded?.window else { return }
        let text = NSLocalizedString("wave_notification.consent.expired",
            value: "Request expired. Open Notifications to try again.",
            comment: "The previous notification request cannot be resumed")
        let close = UIButton(type: .system)
        close.setTitle(NSLocalizedString("wave_notification.consent.dismiss",
            value: "Close", comment: "Close the Wave expiry notice"), for: .normal)
        // Use the captured window, including when another controller is presented.
        // This separate panel has no consent button or operation.
        let panel = ReaderConsentPanel.make(in: window, message: text, actions: [close])
        let dismiss: () -> Void = { [weak self, weak panel] in
            guard let self, let panel, self.revision == id, self.notice === panel else { return }
            self.interrupt()
        }
        close.addAction(UIAction { _ in dismiss() }, for: .touchUpInside)
        panel.decline = dismiss
        guard canNotify(generation, id) else { return }
        notice = panel
        window.addSubview(panel)
        panel.layoutIfNeeded()
        guard notice === panel, canNotify(generation, id) else {
            if revision == id { interrupt() }
            return
        }
        UIAccessibility.post(notification: .screenChanged, argument: panel.title)
    }
}
#endif
