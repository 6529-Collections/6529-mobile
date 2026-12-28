"""Cancel the stock simulator's ordinary text alert once UIKit presents it.

Capacitor 8.7.1 leaves untrusted prompts to the standard text UI. Keep the
vendor's bridge decisions and both guarded builds untouched. Change only the
presentation completion in this CI job's temporary stock SDK checkout.
"""

import os
from pathlib import Path


def automate_cancel(source: str) -> str:
    prompt = "let alertController = UIAlertController(title: nil, message: prompt, preferredStyle: .alert)"
    present = "viewController.present(alertController, animated: true, completion: nil)"
    if source.count(prompt) != 1:
        raise ValueError("Expected one ordinary text prompt in the stock SDK")
    before, marker, after = source.partition(prompt)
    body, end, rest = after.partition("\n    }")
    if not end or body.count(present) != 1:
        raise ValueError("Stock text alert has changed, review the simulator fixture")
    cancel = """viewController.present(alertController, animated: true) {
            alertController.dismiss(animated: false) {
                let files = FileManager.default
                if let docs = files.urls(for: .documentDirectory, in: .userDomainMask).first {
                    let marker = docs.appendingPathComponent("stock-prompt-cancelled.txt")
                    _ = files.createFile(atPath: marker.path, contents: nil)
                }
                completionHandler(nil)
            }
        }"""
    return before + marker + body.replace(present, cancel) + end + rest


if __name__ == "__main__":
    if os.getenv("GITHUB_ACTIONS") != "true" or os.getenv("VARIANT") != "stock":
        raise SystemExit("Only the stock simulator job can automate prompt cancellation")
    sdk = Path("node_modules/@capacitor/ios/Capacitor/Capacitor/WebViewDelegationHandler.swift")
    sdk.write_text(automate_cancel(sdk.read_text(encoding="utf-8")), encoding="utf-8")
