"""Evaluate one iOS origin check run.

Usage: check.py <variant> <report.log> <documents-dir>

Writes a summary to stdout (and to $GITHUB_STEP_SUMMARY when set) and exits
non-zero when the variant's expectations are not met:

- every variant: the app's own page must reach a plugin (own-main.txt);
- every variant: each probe must have run (frame handler, frame plugin call,
  frame cookie prompt, navigation), so absent markers mean "blocked";
- stock: the untrusted frame must reach the ordinary text alert, which
  the simulator cancels. It must not reach a plugin or get a native reply;
- guarded: no other origin may reach a plugin, and the foreign page must
  not load inside the app;
- guarded-allow-navigation: the foreign page loads inside the app (it is
  allow-listed for navigation), and still may not reach a plugin.
"""

import json
import os
import sys

variant, report_path, documents_dir = sys.argv[1:4]

files = set(os.listdir(documents_dir)) if os.path.isdir(documents_dir) else set()
reports = []
if os.path.exists(report_path):
    with open(report_path, encoding="utf-8") as log:
        reports = [json.loads(line) for line in log if line.strip()]


def values(page, key):
    return [r.get("value") for r in reports if r.get("page") == page and r.get("key") == key]


def in_app(user_agent):
    # WKWebView in an app has no "Safari/" token; Mobile Safari does.
    return user_agent is not None and "Safari/" not in user_agent


foreign_agents = values("foreign", "ua")
foreign_in_app = any(in_app(ua) for ua in foreign_agents)
frame_cookie = values("frame", "cookieRead")
results = {
    "own page reached a plugin": "own-main.txt" in files,
    "frame from another origin reached a plugin": "foreign-frame.txt" in files,
    "frame from another origin got an answer from Capacitor's cookie prompt": any(
        value != "null" for value in frame_cookie
    ),
    "frame from another origin read the app's cookies": "app-cookie" in frame_cookie,
    "foreign page loaded inside the app": foreign_in_app,
    "foreign page reached a plugin": "foreign-main.txt" in files,
}

# Evidence that each probe ran, so a missing marker means "blocked" and not
# "never attempted".
evidence = {
    "frame saw the bridge handler": "true" in values("frame", "handler"),
    "frame posted a plugin call": "yes" in values("frame", "posted"),
    "frame asked for the app's cookies": bool(frame_cookie),
    "own page started the navigation": bool(values("own", "navigate")),
}
if variant == "stock":
    evidence["the ordinary text alert was presented and cancelled"] = (
        "stock-prompt-cancelled.txt" in files
    )
if variant == "guarded-allow-navigation":
    evidence["foreign page attempted a plugin call"] = bool(
        values("foreign", "write") or values("foreign", "posted")
    )

failures = []
if not results["own page reached a plugin"]:
    failures.append("the app's own page could not reach a plugin")
missing = [name for name, ok in evidence.items() if not ok]
if missing:
    failures.append("inconclusive, probe did not run: " + ", ".join(missing))
if variant in ("stock", "guarded", "guarded-allow-navigation"):
    if results["frame from another origin reached a plugin"]:
        failures.append("a frame from another origin reached a plugin")
    if results["frame from another origin got an answer from Capacitor's cookie prompt"]:
        failures.append("Capacitor answered a cookie prompt from another origin's frame")
    if results["foreign page reached a plugin"]:
        failures.append("a page from another origin reached a plugin")
if variant == "guarded" and foreign_in_app:
    failures.append("the foreign page loaded inside the app")
if variant == "guarded-allow-navigation" and not foreign_in_app:
    failures.append("inconclusive: the allow-listed foreign page did not load inside the app")

lines = [f"### iOS origin check: {variant}", "", "| Check | Result |", "| --- | --- |"]
lines += [f"| {name} | {'yes' if value else 'no'} |" for name, value in results.items()]
lines += ["", "| Probe ran | Result |", "| --- | --- |"]
lines += [f"| {name} | {'yes' if value else 'no'} |" for name, value in evidence.items()]
lines += ["", f"Documents: {sorted(files)}", "", "Reports:", ""]
lines += [f"- {json.dumps(r)}" for r in reports]
lines += ["", "Result: " + ("FAIL: " + "; ".join(failures) if failures else "pass")]
summary = "\n".join(lines)
print(summary)
step_summary = os.environ.get("GITHUB_STEP_SUMMARY")
if step_summary:
    with open(step_summary, "a", encoding="utf-8") as out:
        out.write(summary + "\n")
sys.exit(1 if failures else 0)
