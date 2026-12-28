"""Check the public sample inputs and the unsigned workflow contract."""

import json
import plistlib
import re
from pathlib import Path


def require(condition, message):
    if not condition:
        raise SystemExit(message)


for stage in ("production", "staging"):
    staging = stage == "staging"
    bundle = json.loads(Path("config/staging.json" if staging else "capacitor.config.json").read_text())["appId"]
    ios = Path("config/firebase/staging" if staging else "ios/App/App")
    android = Path("android/app/src/staging" if staging else "android/app")
    plist = plistlib.loads((ios / "GoogleService-Info.plist").read_bytes())
    config = json.loads((android / "google-services.json").read_text())
    client, = config["client"]
    sample = "local-placeholder-" + stage
    project = "demo-6529-" + stage
    require(plist["PROJECT_ID"] == config["project_info"]["project_id"] == project, stage + " needs its sample project")
    require(plist["API_KEY"] == sample and client["api_key"] == [{"current_key": sample}], stage + " needs sample Firebase values")
    require(plist["BUNDLE_ID"] == client["client_info"]["android_client_info"]["package_name"] == bundle, stage + " app identifiers disagree")

for path in Path(".github/workflows").glob("*.y*ml"):
    text = path.read_text()
    require("pull_request_target" not in text and "secrets." not in text, f"Review privileged access in {path}")
    for action in re.findall(r"^\s*(?:-\s*)?uses:\s*(\S+)", text, re.MULTILINE):
        require(re.search(r"@[a-f0-9]{40}$", action), f"Pin {action} to its commit in {path}")

print("Sample Firebase projects, app identifiers and workflow references match.")
