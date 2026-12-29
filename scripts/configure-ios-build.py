#!/usr/bin/env python3
"""Bundle environment-specific resources without modifying the checkout."""

import argparse
import json
import plistlib
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def capacitor_config(environment, config):
    if environment not in ("production", "staging"):
        raise ValueError(f"Unknown mobile environment: {environment}")
    # Preserve the synchronized plugin list and every shared setting, including
    # the version and offline page. Only environment-specific fields change.
    config = json.loads(json.dumps(config))
    if environment == "staging":
        overrides = json.loads((ROOT / "config/staging.json").read_text())
        for key, value in overrides.items():
            if isinstance(value, dict):
                config[key] = {**config.get(key, {}), **value}
            else:
                config[key] = value
    return config


def offline_page(config):
    # The page is bundled with the app, so its retry button needs the address
    # of the website that this build opens.
    page = (ROOT / "www/offline.html").read_text(encoding="utf-8")
    home = 'var home = "https://6529.io/";'
    if page.count(home) != 1:
        raise ValueError("www/offline.html must set its home address once")
    return page.replace(home, f'var home = "{config["server"]["url"]}/";')


def configure(environment, synchronized_config, destination):
    config = capacitor_config(environment, json.loads(synchronized_config.read_text()))
    firebase = ROOT / (
        "config/firebase/staging/GoogleService-Info.plist"
        if environment == "staging"
        else "ios/App/App/GoogleService-Info.plist"
    )
    with firebase.open("rb") as handle:
        firebase_config = plistlib.load(handle)
    if firebase_config.get("BUNDLE_ID") != config["appId"]:
        raise ValueError(f"Firebase bundle identifier does not match {config['appId']}")
    destination.mkdir(parents=True, exist_ok=True)
    (destination / "capacitor.config.json").write_text(json.dumps(config, indent=2) + "\n")
    (destination / "public").mkdir(exist_ok=True)
    (destination / "public/offline.html").write_text(offline_page(config), encoding="utf-8")
    shutil.copyfile(firebase, destination / "GoogleService-Info.plist")
    print(f"Bundled {environment}: {config['appId']} → {config['server']['url']}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("environment", choices=("production", "staging"))
    parser.add_argument("synchronized_config", type=Path)
    parser.add_argument("destination", type=Path)
    args = parser.parse_args()
    configure(args.environment, args.synchronized_config, args.destination)
