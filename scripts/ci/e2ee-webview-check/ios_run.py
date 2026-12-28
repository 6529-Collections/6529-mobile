"""Drive the E2EE web view check in an iOS Simulator.

Usage: ios_run.py --udid UDID --bundle-id ID --probe probe.js --wasm wasm.json
                  --deep-link URL --site URL --out results.json --artifacts DIR
                  [--runtime NAME] [--device NAME]

The app must be installed on the booted simulator, built with the CI-only
probe hook (patch_ios.py). For each launch this script writes probe.js and
config.json into the app's Documents/e2ee-probe/ directory, which the hook
reads at startup, and reads back the records the probe posts to
Documents/e2ee-probe/results.jsonl:

1. first launch: environment, eval control, WebAssembly, Web Locks,
   BroadcastChannel, Ed25519, and a throwaway IndexedDB database;
2. terminate, relaunch: the database (and the keys in it) after the restart,
   then delete it;
3. deep link while the app runs (simctl openurl);
4. terminate, then the deep link on a cold start.

Writes a normalized results file for report.py.
"""

import argparse
import json
import os
import plistlib
import secrets
import subprocess
import time

parser = argparse.ArgumentParser()
parser.add_argument("--udid", required=True)
parser.add_argument("--bundle-id", required=True)
parser.add_argument("--probe", required=True)
parser.add_argument("--wasm", required=True)
parser.add_argument("--deep-link", required=True)
parser.add_argument("--site", required=True)
parser.add_argument("--out", required=True)
parser.add_argument("--artifacts", required=True)
parser.add_argument("--runtime", default="iOS")
parser.add_argument("--device", default="")
args = parser.parse_args()

os.makedirs(args.artifacts, exist_ok=True)
with open(args.probe, encoding="utf-8") as source:
    PROBE = source.read()
with open(args.wasm, encoding="utf-8") as source:
    WASM = json.load(source)
TOKEN = secrets.token_hex(12)
LINK_PATH = "/" + args.deep_link.split("://", 1)[1].split("/", 1)[1] if "://" in args.deep_link else ""
# The site redirects the former encrypted inbox to the unified inbox.
if LINK_PATH == "/messages/encrypted":
    LINK_PATH = "/messages"


def simctl(*command, check=True, timeout=120):
    result = subprocess.run(
        ["xcrun", "simctl", *command], capture_output=True, text=True, timeout=timeout
    )
    if check and result.returncode != 0:
        raise RuntimeError(f"simctl {' '.join(command)} failed: {result.stderr.strip()}")
    return result.stdout.strip()


def probe_dir():
    container = simctl("get_app_container", args.udid, args.bundle_id, "data")
    path = os.path.join(container, "Documents", "e2ee-probe")
    os.makedirs(path, exist_ok=True)
    return path


def configure(phase, label):
    path = probe_dir()
    with open(os.path.join(path, "probe.js"), "w", encoding="utf-8") as out:
        out.write(PROBE)
    config = {
        "phase": phase,
        "label": label,
        "token": TOKEN,
        "wasmPath": WASM.get("path"),
        "wasmSha256": WASM.get("sha256"),
        "deepLink": args.deep_link,
        "delayMs": 3000,
    }
    with open(os.path.join(path, "config.json"), "w", encoding="utf-8") as out:
        json.dump(config, out)


def records():
    path = os.path.join(probe_dir(), "results.jsonl")
    if not os.path.exists(path):
        return []
    out = []
    with open(path, encoding="utf-8") as log:
        for line in log:
            line = line.strip()
            if line:
                try:
                    out.append(json.loads(line))
                except json.JSONDecodeError:
                    out.append({"kind": "unparsed", "line": line[:200]})
    return out


def wait_for(predicate, timeout, start_index=0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        for record in records()[start_index:]:
            if predicate(record):
                return record
        time.sleep(2)
    return None


def screenshot(name):
    simctl("io", args.udid, "screenshot", os.path.join(args.artifacts, name), check=False, timeout=60)


def launch(log_name):
    log = os.path.join(args.artifacts, log_name)
    return simctl(
        "launch", "--terminate-running-process", f"--stdout={log}", f"--stderr={log}",
        args.udid, args.bundle_id,
    )


def terminate():
    simctl("terminate", args.udid, args.bundle_id, check=False)
    time.sleep(3)


def result_for(label, timeout):
    record = wait_for(lambda r: r.get("label") == label and r.get("kind") in ("result", "error"), timeout)
    if record is None:
        seen = [r for r in records() if r.get("label") == label]
        kinds = sorted({r.get("kind") for r in seen})
        return {"error": f"no result within {timeout} s (records for this launch: {kinds or 'none'})"}
    if record.get("kind") == "error":
        return {"error": record.get("detail")}
    return {"env": record.get("env"), "checks": record.get("checks"), "violations": record.get("violations")}


def follow_link(label, start_index, timeout):
    """Waits for the page to report the deep link's path; returns the paths seen."""
    target = wait_for(
        lambda r: r.get("kind") == "location"
        and r.get("label") == label
        and r.get("pathname") == LINK_PATH,
        timeout,
        start_index,
    )
    paths = []
    delivered = []
    eula_dialog = False
    for record in records()[start_index:]:
        if record.get("label") != label:
            continue
        if record.get("kind") == "location":
            eula_dialog = bool(record.get("eulaDialog"))
            if not paths or paths[-1] != record.get("pathname"):
                paths.append(record.get("pathname"))
        elif record.get("kind") == "appUrlOpen":
            delivered.append(record.get("url"))
    return {
        "ok": target is not None,
        "pathname": target.get("pathname") if target else (paths[-1] if paths else None),
        "paths": paths,
        "href": target.get("href") if target else None,
        "appUrlOpen": delivered,
        "eulaDialog": eula_dialog,
    }


def approve_link_scheme():
    """Pre-approves the app's URL scheme for simctl openurl.

    Without it the simulator asks "Open in ...?" before handing a link from
    simctl to the app (a prompt real links from other apps do not get), and
    the link waits on that prompt. Same file and key as Expo's CLI.
    """
    scheme = args.deep_link.split("://", 1)[0]
    path = os.path.expanduser(
        f"~/Library/Developer/CoreSimulator/Devices/{args.udid}/data/Library/Preferences/"
        "com.apple.launchservices.schemeapproval.plist"
    )
    data = {}
    if os.path.exists(path):
        with open(path, "rb") as source:
            data = plistlib.load(source)
    data[f"com.apple.CoreSimulator.CoreSimulatorBridge-->{scheme}"] = args.bundle_id
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as out:
        plistlib.dump(data, out, fmt=plistlib.FMT_BINARY)
    return f"approved {scheme}:// for {args.bundle_id} in {os.path.basename(path)}"


steps = {}
notes = [approve_link_scheme()]


def run_steps():
    # Phase labels are reused, so previous invocations must not satisfy a wait.
    # Stop the old process first so it cannot append during the reset.
    terminate()
    with open(os.path.join(probe_dir(), "results.jsonl"), "w", encoding="utf-8"):
        pass

    # 1. First launch.
    configure("first", "first")
    pid = launch("app-first.log")
    notes.append(f"first launch: {pid}")
    started = wait_for(lambda r: r.get("label") == "first" and r.get("kind") == "started", 180)
    steps["launch"] = {
        "ok": started is not None,
        "userAgent": started.get("userAgent") if started else None,
        "href": started.get("href") if started else None,
    }
    steps["first"] = result_for("first", 240)
    screenshot("ios-1-first-launch.png")

    # 2. Restart.
    terminate()
    configure("second", "second")
    launch("app-second.log")
    steps["second"] = result_for("second", 240)
    screenshot("ios-2-after-restart.png")

    # 3. Deep link while the app runs (the website's appUrlOpen handler).
    index = len(records())
    simctl("openurl", args.udid, args.deep_link, check=False)
    steps["warmLink"] = follow_link("second", index, 60)
    screenshot("ios-3-link-while-running.png")

    # 4. Deep link on a cold start (the shell opens the linked page).
    terminate()
    configure("watch", "cold-link")
    index = len(records())
    simctl("openurl", args.udid, args.deep_link, check=False)
    steps["coldLink"] = follow_link("cold-link", index, 120)
    time.sleep(3)
    screenshot("ios-4-link-cold-start.png")
    terminate()


try:
    run_steps()
except Exception as error:  # noqa: BLE001 (report what ran)
    notes.append(f"run stopped: {error}")
    print(f"run stopped: {error}")

try:
    all_records = records()
except Exception as error:  # noqa: BLE001
    notes.append(f"could not read the records: {error}")
    all_records = []
inject_failures = [r for r in all_records if r.get("kind") == "inject-failed"]
with open(os.path.join(args.artifacts, "ios-results.jsonl"), "w", encoding="utf-8") as out:
    for record in all_records:
        out.write(json.dumps(record) + "\n")

result = {
    "platform": "iOS",
    "runtime": args.runtime,
    "device": args.device,
    "site": args.site,
    "deepLink": args.deep_link,
    "wasm": WASM,
    "steps": steps,
    "injectFailures": inject_failures,
    "notes": notes,
}
with open(args.out, "w", encoding="utf-8") as out:
    json.dump(result, out, indent=2)
print(json.dumps(result, indent=2))
