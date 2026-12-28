"""Add the E2EE probe hook to the iOS shell, in CI only.

Usage: patch_ios.py <repo-root>

Appends ios/E2EEProbeHook.swift (next to this script) to
ios/App/App/AppBridgeViewController.swift, so no Xcode project change is
needed, and calls E2EEProbeHook.install(in:) right after
super.capacitorDidLoad(). AppBridgeViewController and its origin guards
stay as they are. The workflow never commits the result.
"""

import os
import sys

root = sys.argv[1]
target = os.path.join(root, "ios", "App", "App", "AppBridgeViewController.swift")
hook = os.path.join(os.path.dirname(os.path.abspath(__file__)), "ios", "E2EEProbeHook.swift")

with open(target, encoding="utf-8") as source:
    text = source.read()

anchor = "        super.capacitorDidLoad()\n"
if text.count(anchor) != 1:
    sys.exit(f"expected exactly one '{anchor.strip()}' in {target}, found {text.count(anchor)}")
if "E2EEProbeHook" in text:
    sys.exit(f"{target} already has the probe hook")

text = text.replace(anchor, anchor + "        E2EEProbeHook.install(in: self)\n")
with open(hook, encoding="utf-8") as extra:
    text += extra.read()

with open(target, "w", encoding="utf-8") as out:
    out.write(text)
print(f"patched {target}")
