
// MARK: - E2EE web view check (CI only)
//
// Appended to AppBridgeViewController.swift by
// scripts/ci/e2ee-webview-check/patch_ios.py in the E2EE web view check
// workflow only. It is never committed to the app sources or shipped.
//
// On launch it reads probe.js and config.json from
// Documents/e2ee-probe/ (written by the workflow into the simulator's app
// container) and adds a user script that inserts the probe into each main
// frame page as an ordinary inline <script> element, so the probe runs as
// page code under the site's Content Security Policy. Records the probe
// posts to the "e2eeProbe" message handler are appended to
// Documents/e2ee-probe/results.jsonl.
final class E2EEProbeHook: NSObject, WKScriptMessageHandler {
    static let handlerName = "e2eeProbe"
    private static var installed: E2EEProbeHook?

    private let resultsURL: URL

    private init(resultsURL: URL) {
        self.resultsURL = resultsURL
        super.init()
    }

    static func install(in viewController: CAPBridgeViewController) {
        guard installed == nil,
              let webView = viewController.webView,
              let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first else {
            return
        }
        let directory = documents.appendingPathComponent("e2ee-probe", isDirectory: true)
        guard let probe = try? String(contentsOf: directory.appendingPathComponent("probe.js"), encoding: .utf8),
              let config = try? String(contentsOf: directory.appendingPathComponent("config.json"), encoding: .utf8) else {
            NSLog("[e2ee-probe] no probe files in %@", directory.path)
            return
        }
        let hook = E2EEProbeHook(resultsURL: directory.appendingPathComponent("results.jsonl"))
        installed = hook

        let page = probe + "\n;window.__e2eeProbe.start(" + config + ");\n"
        guard let literalData = try? JSONSerialization.data(withJSONObject: [page], options: []),
              let literal = String(data: literalData, encoding: .utf8) else {
            NSLog("[e2ee-probe] could not encode the probe")
            return
        }
        let source = """
        (function () {
          var report = function (record) {
            try { window.webkit.messageHandlers.\(handlerName).postMessage(JSON.stringify(record)); } catch (e) {}
          };
          try {
            var script = document.createElement('script');
            script.textContent = \(literal)[0];
            (document.head || document.documentElement).appendChild(script);
            script.remove();
            if (!window.__e2eeProbe) {
              report({ kind: 'inject-failed', href: location.href, detail: 'inline script did not run' });
            }
          } catch (error) {
            report({ kind: 'inject-failed', href: location.href, detail: String(error) });
          }
        })();
        """
        let controller = webView.configuration.userContentController
        controller.add(hook, name: handlerName)
        controller.addUserScript(WKUserScript(source: source, injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        NSLog("[e2ee-probe] installed (%d bytes of probe)", probe.utf8.count)
    }

    func userContentController(_ userContentController: WKUserContentController,
                               didReceive message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, let body = message.body as? String else {
            return
        }
        let line = body.replacingOccurrences(of: "\n", with: " ") + "\n"
        guard let data = line.data(using: .utf8) else {
            return
        }
        if let handle = try? FileHandle(forWritingTo: resultsURL) {
            handle.seekToEndOfFile()
            handle.write(data)
            handle.closeFile()
        } else {
            try? data.write(to: resultsURL)
        }
    }
}
