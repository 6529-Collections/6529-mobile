import Capacitor
import StoreKit
import UIKit

@objc(AppStorefrontPlugin)
final class AppStorefrontPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "AppStorefrontPlugin"
    let jsName = "AppStorefront"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "getCurrent", returnType: CAPPluginReturnPromise)
    ]

    private var updatesTask: Task<Void, Never>?
    private var activationObserver: NSObjectProtocol?

    override func load() {
        updatesTask = Task { @MainActor [weak self] in
            for await _ in Storefront.updates {
                self?.notifyStorefrontChanged()
            }
        }
        activationObserver = NotificationCenter.default.addObserver(
            forName: UIScene.didActivateNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            guard let self,
                  let scene = notification.object as? UIScene,
                  scene === self.bridge?.viewController?.viewIfLoaded?.window?.windowScene else {
                return
            }
            self.notifyStorefrontChanged()
        }
    }

    deinit {
        updatesTask?.cancel()
        if let activationObserver {
            NotificationCenter.default.removeObserver(activationObserver)
        }
    }

    @objc func getCurrent(_ call: CAPPluginCall) {
        Task { @MainActor in
            let countryCode = await Storefront.current?.countryCode
            call.resolve(["countryCode": countryCode as JSValue? ?? NSNull()])
        }
    }

    private func notifyStorefrontChanged() {
        notifyListeners("storefrontChanged", data: [:])
    }
}
