import UIKit
import Capacitor

class SceneDelegate: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?
    // The web view holds its navigation delegate weakly.
    private var webViewErrorFilter: WebViewErrorFilter?

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options connectionOptions: UIScene.ConnectionOptions) {
        guard let windowScene = scene as? UIWindowScene else { return }

        window = UIWindow(windowScene: windowScene)
        window?.rootViewController = AppBridgeViewController()
        window?.makeKeyAndVisible()

        webViewErrorFilter = WebViewErrorFilter.install(in: window?.rootViewController)

        SceneDelegateProxy.shared.scene(scene, willConnectTo: session, options: connectionOptions)

        // Opened from an app link: start at the linked page instead of the
        // home page. The website's handler still receives the link above.
        if let launchLink = connectionOptions.urlContexts.first?.url {
            AppLinkDestination.openLaunchLink(launchLink, in: window?.rootViewController)
        }
    }

    func scene(_ scene: UIScene, openURLContexts URLContexts: Set<UIOpenURLContext>) {
        #if DEBUG && STAGING_DIRECT_READER
        (window?.rootViewController as? AppBridgeViewController)?.endReader()
        #endif
        SceneDelegateProxy.shared.scene(scene, openURLContexts: URLContexts)
    }

    func scene(_ scene: UIScene, continue userActivity: NSUserActivity) {
        #if DEBUG && STAGING_DIRECT_READER
        (window?.rootViewController as? AppBridgeViewController)?.endReader()
        #endif
        SceneDelegateProxy.shared.scene(scene, continue: userActivity)
    }
}
