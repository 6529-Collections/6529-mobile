#!/usr/bin/env python3
"""Check a built app's identity, website, links, version and Firebase project.

Usage: npm run check:environments -- ios staging path/to/mobileStaging6529.app
       npm run check:environments -- android production path/to/app.apk
"""

import argparse
import json
import os
import plistlib
import re
import subprocess
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check(platform, environment, artifact):
    base = json.loads((ROOT / "capacitor.config.json").read_text())
    expected = json.loads((ROOT / "config/staging.json").read_text()) if environment == "staging" else base
    project_id = f"demo-6529-{environment}"
    scheme = expected[platform]["scheme"]
    if platform == "ios":
        config = json.loads((artifact / "capacitor.config.json").read_text())
        offline_page = (artifact / "public/offline.html").read_text(encoding="utf-8")
    else:
        with zipfile.ZipFile(artifact) as package:
            config = json.loads(package.read("assets/capacitor.config.json"))
            offline_page = package.read("assets/public/offline.html").decode("utf-8")
    require(config["appId"] == expected["appId"], "Wrong Capacitor app identity")
    require(config["appName"] == expected["appName"], "Wrong Capacitor app name")
    for section in ("server", "ios", "android"):
        merged = {**base.get(section, {}), **expected.get(section, {})}
        require(config.get(section) == merged, f"Wrong {section} configuration: shared settings must be preserved")
    require(config[platform]["scheme"] == scheme, "Wrong Capacitor scheme")
    require(config.get("appendUserAgent") == base.get("appendUserAgent"), "User-agent version changed")
    require(config["server"].get("errorPath") == base["server"].get("errorPath"), "Offline page setting changed")
    home = f'var home = "{config["server"]["url"]}/";'
    require(home in offline_page, "Offline page retries the wrong website")
    require(config.get("plugins") == base.get("plugins"), "Shared plugin configuration changed")

    if platform == "ios":
        with (artifact / "Info.plist").open("rb") as handle:
            info = plistlib.load(handle)
        require(info["CFBundleIdentifier"] == expected["appId"], "Wrong installed bundle identifier")
        require(info["CFBundleDisplayName"] == expected["appName"], "Wrong installed app name")
        require(info.get("AppURLScheme") == scheme, "Wrong explicit runtime link scheme")
        registered_schemes = [value for url_type in info["CFBundleURLTypes"] for value in url_type.get("CFBundleURLSchemes", [])]
        require(scheme in registered_schemes, "Wrong registered link scheme")
        require(base["appendUserAgent"] == f"6529Mobile/{info['CFBundleShortVersionString']}", "Wrong iOS version")
        launch = "LaunchScreenStaging" if environment == "staging" else "LaunchScreen"
        icon = "AppIconStaging" if environment == "staging" else "AppIcon"
        require(info["UILaunchStoryboardName"] == launch, "Wrong launch storyboard")
        require(any(artifact.rglob(f"{launch}.storyboardc")), "Launch storyboard missing from app")
        require(info["CFBundleIcons"]["CFBundlePrimaryIcon"]["CFBundleIconName"] == icon, "Wrong app icon")
        with (artifact / "GoogleService-Info.plist").open("rb") as handle:
            firebase = plistlib.load(handle)
        require(firebase["PROJECT_ID"] == project_id, "Wrong Firebase project")
        require(firebase["BUNDLE_ID"] == info["CFBundleIdentifier"], "Firebase bundle identifier mismatch")
        with (artifact / "PlugIns/NotificationServiceExtension.appex/Info.plist").open("rb") as handle:
            extension = plistlib.load(handle)
        require(extension["CFBundleIdentifier"] == expected["appId"] + ".NotificationServiceExtension", "Wrong notification extension identity")
        require(extension["CFBundleShortVersionString"] == info["CFBundleShortVersionString"], "Extension version mismatch")
    else:
        sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or Path.home() / "Library/Android/sdk")
        tools = sorted((sdk / "build-tools").glob("*/aapt2"), reverse=True)
        require(bool(tools), "aapt2 not found; set ANDROID_HOME to the Android SDK")
        def dump(*args):
            return subprocess.check_output([str(tools[0]), "dump", *args, str(artifact)], text=True)
        badging = dump("badging")
        require(f"package: name='{expected['appId']}'" in badging, "Wrong installed package identifier")
        require(f"application-label:'{expected['appName']}'" in badging, "Wrong installed app name")
        require("launchable-activity: name='com.core6529.app.MainActivity'" in badging, "Wrong launch activity; the shared Java namespace must stay unchanged")
        version = re.search(r"versionName='([^']+)'", badging)
        require(version and base["appendUserAgent"] == f"6529Mobile/{version[1]}", "Wrong Android version")
        manifest = dump("xmltree", "--file", "AndroidManifest.xml")
        registered_schemes = re.findall(r'android:scheme\([^)]*\)="([^"]+)"', manifest)
        require(scheme.lower() in registered_schemes, "Canonical lowercase link scheme is not registered")
        require(scheme in registered_schemes, "Legacy link scheme is not registered")
        resources = dump("resources")
        project = re.search(r'string/project_id[^\n]*\n\s+\(\) "([^"]+)"', resources)
        require(project and project[1] == project_id, "Wrong Firebase project in Android resources")
    print(f"Verified {platform} {environment}: identity, website, links, version and Firebase.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("platform", choices=("ios", "android"))
    parser.add_argument("environment", choices=("production", "staging"))
    parser.add_argument("artifact", type=Path)
    args = parser.parse_args()
    check(args.platform, args.environment, args.artifact)
