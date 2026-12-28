"""Summarize one E2EE web view check run.

Usage: report.py <results.json> --profile current|legacy [--enforce]
                 [--title TEXT] [--markdown OUT.md]

Prints a results table (and appends it to $GITHUB_STEP_SUMMARY when set).

Profiles:
- current: the latest iOS runtime or a current Android emulator. Every row
  is required, except that the Ed25519 rows are optional on Android when the
  emulator's WebView predates Chrome 137 (Ed25519 in WebCrypto); the table
  says so.
- legacy: an older iOS runtime (16.4). Nothing is required; the table shows
  how the app compares with the browser results gathered on Device Farm.

With --enforce the exit status is non-zero when a required row fails.
"""

import argparse
import json
import os
import re
import sys

parser = argparse.ArgumentParser()
parser.add_argument("results")
parser.add_argument("--profile", choices=["current", "legacy"], required=True)
parser.add_argument("--enforce", action="store_true")
parser.add_argument("--title", default="")
parser.add_argument("--markdown")
args = parser.parse_args()

with open(args.results, encoding="utf-8") as source:
    data = json.load(source)

platform = data.get("platform", "?")
steps = data.get("steps", {})
first = steps.get("first") or {}
second = steps.get("second") or {}
first_checks = first.get("checks") or {}
second_checks = second.get("checks") or {}
env = first.get("env") or {}
launch = steps.get("launch") or {}
user_agent = env.get("userAgent") or launch.get("userAgent") or ""
site = data.get("site", "https://6529.io").rstrip("/")

chrome = re.search(r"Chrome/(\d+)", user_agent)
chrome_major = int(chrome.group(1)) if chrome else None
ED25519_CHROME = 137
ed25519_optional = None
if platform == "Android" and (chrome_major is None or chrome_major < ED25519_CHROME):
    ed25519_optional = (
        f"the emulator's WebView (Chrome {chrome_major or '?'}) predates Ed25519 in "
        f"WebCrypto (Chrome {ED25519_CHROME}); phones update their WebView from Google Play"
    )

# What the browser on the same engine did on Device Farm (real devices).
if platform == "Android":
    browser = {"default": "pass (Chrome 156)"}
elif args.profile == "legacy":
    browser = {"default": "pass (Safari 16.4)", "ed25519": "not supported (Safari 16.4)"}
else:
    browser = {"default": "pass (Safari 17.6+)"}


# The checks the Device Farm browser runs covered.
DEVICE_FARM_COVERED = {
    "evalControl",
    "wasmMinimal",
    "wasmMls",
    "indexedDB",
    "webLocks",
    "broadcastChannel",
    "ed25519",
}


def browser_result(key, app_only=False):
    if app_only:
        return "n/a (app only)"
    if key not in DEVICE_FARM_COVERED:
        return "not covered"
    if key.startswith("ed25519"):
        return browser.get("ed25519", browser["default"])
    return browser["default"]


rows = []


def add(key, label, ok, detail, app_only=False, skipped=False, required=True):
    rows.append(
        {
            "key": key,
            "label": label,
            "ok": ok,
            "skipped": skipped,
            "detail": detail,
            "browser": browser_result(key, app_only),
            "required": required,
        }
    )


def add_check(checks, key, label, missing_reason, app_only=False):
    item = checks.get(key)
    if item is None:
        add(key, label, False, missing_reason, app_only)
        return
    add(key, label, bool(item.get("ok")), item.get("detail", ""), app_only, bool(item.get("skipped")))


launch_ok = (
    env.get("origin") == site
    and "6529Mobile/" in user_agent
)
add(
    "launch",
    f"App launches; web view on {site} with the 6529Mobile user agent",
    launch_ok,
    f"{env.get('href') or launch.get('href')}; UA: {user_agent or 'none'}",
    app_only=True,
)
add(
    "bridge",
    "Capacitor native bridge on the page",
    bool(env.get("capacitor")),
    f"Capacitor.getPlatform() = {env.get('capacitorPlatform')}",
    app_only=True,
)
first_missing = first.get("error") or "the first launch reported no result"
second_missing = second.get("error") or "the relaunch reported no result"
add_check(first_checks, "evalControl", "CSP control: eval and new Function throw EvalError in the probe task", first_missing)
add_check(first_checks, "wasmMinimal", "WebAssembly: minimal module (async and sync instantiate)", first_missing)
add_check(first_checks, "wasmMls", "WebAssembly: the site's OpenMLS module (fetch, SHA-256, compile, instantiate)", first_missing)
add_check(first_checks, "indexedDB", "IndexedDB: throwaway database written and read", first_missing)
add_check(first_checks, "cryptoKeyIndexedDB", "IndexedDB: non-extractable AES-GCM CryptoKey stored and used (E2EE state key)", first_missing)
add_check(second_checks, "idbPersisted", "IndexedDB: record survives an app restart", second_missing, app_only=True)
add_check(second_checks, "cryptoKeyPersisted", "IndexedDB: stored AES-GCM key decrypts after the restart", second_missing, app_only=True)
add_check(first_checks, "webLocks", "Web Locks: navigator.locks.request (exclusive, ifAvailable)", first_missing)
add_check(first_checks, "broadcastChannel", "BroadcastChannel: constructor and message delivery", first_missing)
add_check(first_checks, "ed25519", "WebCrypto Ed25519: generateKey, sign, verify (signed messages)", first_missing)
add_check(first_checks, "ed25519IndexedDB", "Ed25519 key pair stored in IndexedDB and used", first_missing)
add_check(second_checks, "ed25519KeyPersisted", "Ed25519: stored key signs after the restart", second_missing, app_only=True)
add_check(second_checks, "idbDeleted", "Throwaway database deleted", second_missing, app_only=True)

deep_link = data.get("deepLink", "x://navigate/")
link_path = "/" + deep_link.split("://", 1)[1].split("/", 1)[1]


if link_path == "/messages/encrypted":
    link_path = "/messages"


def link_detail(step):
    paths = " -> ".join(str(p) for p in step.get("paths") or []) or "none reported"
    detail = f"location.pathname: {step.get('pathname')}; seen: {paths}"
    if step.get("appUrlOpen") is not None:
        detail += f"; appUrlOpen on the page: {step.get('appUrlOpen') or 'none'}"
    if "launchUrl" in step:
        detail += f"; native launch URL: {step.get('launchUrl')}"
    if step.get("eulaDialog"):
        detail += "; the site's EULA dialog is showing"
    return detail


warm = steps.get("warmLink") or {}
delivered = warm.get("appUrlOpen")
# Without the probe's records (the page lost the probe), only a completed
# navigation shows that the link reached the page.
add(
    "warmLinkDelivered",
    "Deep link while the app runs reaches the page (App plugin appUrlOpen)",
    deep_link in delivered
    if delivered is not None
    else bool(warm.get("ok")),
    link_detail(warm) + ("" if delivered is not None else "; the probe's appUrlOpen records were not available"),
    app_only=True,
)
add(
    "warmLink",
    f"Deep link while the app runs: the site navigates to {link_path}",
    bool(warm.get("ok")) and warm.get("pathname") == link_path,
    link_detail(warm),
    app_only=True,
)
# On native iOS the site shows only its EULA dialog until the EULA is
# accepted (EULAConsentProvider), so its link handler (useDeepLinkNavigation
# in AppLayout) is not mounted on a fresh install. The probe never accepts
# the EULA, so that navigation cannot happen here; the delivery row above
# still checks the app's part.
link_parse = env.get("deepLinkParse") or {}
if not warm.get("ok") and warm.get("eulaDialog") and delivered:
    rows[-1]["blocked"] = (
        "not testable: the site's iOS EULA gate is pending on this fresh install, "
        "so the site's link handler is not mounted"
    )
elif not warm.get("ok") and delivered and link_parse and link_parse.get("hostname") != "navigate":
    # Older Chromium parsed non-special URLs such as mobile6529://... as
    # opaque (empty host), and the site's handler reads the scope from the
    # host. Up-to-date WebViews parse them as the URL standard says.
    rows[-1]["blocked"] = (
        f"not testable on this WebView: new URL() gives host '{link_parse.get('hostname')}' "
        f"and path '{link_parse.get('pathname')}' for the link, so the site's handler ignores it "
        "(current Chromium parses such URLs with a host, as the URL standard says)"
    )
cold = steps.get("coldLink") or {}
# Android onCreate retains the launch intent for getLaunchUrl; appUrlOpen
# belongs to onNewIntent. Require that native evidence, not a warm event.
add(
    "coldLink",
    f"Deep link on a cold start: the app opens {link_path}",
    bool(cold.get("ok")) and cold.get("pathname") == link_path and (platform != "Android" or cold.get("launchUrl") == deep_link),
    link_detail(cold),
    app_only=True,
)

# Which rows are required.
csp_proven = any(r["key"] == "evalControl" and r["ok"] for r in rows)
for row in rows:
    if row.get("blocked"):
        row["required"] = False
        row["detail"] = row["blocked"] + "; " + row["detail"]
    if args.profile == "legacy":
        row["required"] = False
    elif row["key"].startswith("ed25519") and ed25519_optional:
        row["required"] = False
    if row["key"].startswith("wasm") and row["ok"] and not csp_proven:
        row["detail"] += " (not proven under CSP: the eval control failed)"


def cell(row):
    if row["ok"]:
        return "pass"
    if row["skipped"]:
        return "skipped"
    if row.get("blocked"):
        return "not testable"
    if row["key"].startswith("ed25519") and not row["required"]:
        return "not supported"
    return "FAIL" if row["required"] else "fail"


def escape(text):
    return str(text).replace("|", "\\|").replace("\n", " ")[:400]


failures = [row for row in rows if row["required"] and not row["ok"]]
# Rows where the browser passed and the app did not. An emulator WebView that
# predates Ed25519 is a property of the emulator image, not of the app.
differs = [
    row
    for row in rows
    if row["browser"].startswith("pass")
    and not row["ok"]
    and not row["skipped"]
    and not (row["key"].startswith("ed25519") and ed25519_optional)
]

runtime_name = str(data.get("runtime", ""))
title = args.title or (runtime_name if runtime_name.startswith(platform) else f"{platform} {runtime_name}".strip())
lines = [f"### E2EE web view check: {title}", ""]
lines.append(f"- Runtime: {data.get('runtime', '?')}; device: {data.get('device') or '?'}")
if data.get("webview"):
    lines.append(f"- WebView package: {data['webview']}")
lines.append(f"- User agent: `{user_agent or 'none'}`")
if env.get("deepLinkParse"):
    lines.append(f"- `new URL(\"{deep_link}\")` in this engine: {json.dumps(env['deepLinkParse'])}")
wasm = data.get("wasm") or {}
lines.append(
    f"- OpenMLS module: `{wasm.get('path')}` (SHA-256 `{(wasm.get('sha256') or '')[:16]}...`, "
    f"{wasm.get('bytes')} bytes, from {wasm.get('source')})"
)
lines.append(f"- Profile: {args.profile}" + ("" if args.profile == "current" else " (informational, nothing required)"))
if ed25519_optional and args.profile == "current":
    lines.append(f"- Ed25519 rows are informational here: {ed25519_optional}.")
lines += ["", "| Check | In the app | Browser, same engine (Device Farm) | Required | Detail |", "| --- | --- | --- | --- | --- |"]
for row in rows:
    lines.append(
        f"| {escape(row['label'])} | {cell(row)} | {row['browser']} | "
        f"{'yes' if row['required'] else 'no'} | {escape(row['detail'])} |"
    )
violations = [v for v in (first.get("violations") or []) if v.get("blocked") != "eval"]
if violations:
    lines += ["", "CSP violations during the first launch's checks (other than the eval control):", ""]
    lines += [f"- {escape(json.dumps(v))}" for v in violations[:10]]
if data.get("injectFailures"):
    lines += ["", f"Probe injection failures: {escape(json.dumps(data['injectFailures'][:3]))}"]
for note in data.get("notes") or []:
    lines.append(f"- Note: {escape(note)}")
lines.append("")
if differs:
    lines.append(
        "In the app but not in the browser: " + "; ".join(escape(row["label"]) for row in differs)
    )
if failures:
    lines.append("Result: FAIL: " + "; ".join(escape(row["label"]) for row in failures))
else:
    lines.append("Result: pass" + (" (informational profile)" if args.profile == "legacy" else ""))
summary = "\n".join(lines)
print(summary)

step_summary = os.environ.get("GITHUB_STEP_SUMMARY")
if step_summary:
    with open(step_summary, "a", encoding="utf-8") as out:
        out.write(summary + "\n\n")
if args.markdown:
    with open(args.markdown, "w", encoding="utf-8") as out:
        out.write(summary + "\n")
sys.exit(1 if args.enforce and failures else 0)
