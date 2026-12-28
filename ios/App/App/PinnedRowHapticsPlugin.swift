import Capacitor
import UIKit

@objc(PinnedRowHapticsPlugin)
final class PinnedRowHapticsPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "PinnedRowHapticsPlugin"
    let jsName = "PinnedRowHaptics"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "impact", returnType: CAPPluginReturnPromise)
    ]

    @objc func impact(_ call: CAPPluginCall) {
        DispatchQueue.main.async {
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
            call.resolve()
        }
    }
}
