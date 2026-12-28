import Capacitor
import UIKit

@objc(NotificationSettingsPlugin)
final class NotificationSettingsPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "NotificationSettingsPlugin"
    let jsName = "NotificationSettings"
    let pluginMethods: [CAPPluginMethod] = [CAPPluginMethod(name: "open", returnType: CAPPluginReturnPromise)]

    @objc func open(_ call: CAPPluginCall) {
        Task { @MainActor in
            guard let url = URL(string: UIApplication.openNotificationSettingsURLString),
                  await UIApplication.shared.open(url) else {
                call.reject("Could not open notification settings.", "OPEN_FAILED")
                return
            }
            call.resolve()
        }
    }
}
