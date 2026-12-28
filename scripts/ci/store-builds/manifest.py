#!/usr/bin/env python3
"""Write the build manifest for a store build (.github/workflows/store-builds.yml).

  manifest.py ios --archive APP.xcarchive [--ipa APP.ipa] [--profiles profiles.json]
                  [--artifact FILE ...] --out build-manifest.json
  manifest.py android --aab APP.aab [--signed] --build-dir android/app/build
                  --gradle-records DIR [--merged-manifest-copy FILE]
                  [--artifact FILE ...] --out build-manifest.json

The manifest records what went into a build (commit, tool versions, resolved
dependency versions, lock-file hashes) and what came out (app versions,
entitlements or permissions, artifact SHA-256). It is printed to the log and
summarised in the job summary. It reads no secrets and records signing
certificates only by fingerprint.
"""

import argparse
import datetime
import hashlib
import json
import os
import plistlib
import re
import shutil
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"
MANIFEST_VERSION = 1

IOS_CAPABILITY_KEYS = [
    "UIBackgroundModes",
    "UIRequiredDeviceCapabilities",
    "UIDeviceFamily",
    "LSApplicationQueriesSchemes",
    "NSAppTransportSecurity",
    "ITSAppUsesNonExemptEncryption",
    "UIFileSharingEnabled",
    "LSSupportsOpeningDocumentsInPlace",
    "BGTaskSchedulerPermittedIdentifiers",
    "NSUserActivityTypes",
]


def fail(message):
    print(f"::error::{message}")
    sys.exit(1)


def run(cmd, cwd=None, env=None):
    """Run a command and return its combined output, or a short 'unavailable' note."""
    try:
        result = subprocess.run(
            cmd, cwd=cwd, env=env, capture_output=True, text=True, timeout=300, check=False
        )
    except (OSError, subprocess.TimeoutExpired) as exc:
        return f"unavailable ({exc.__class__.__name__})"
    if result.returncode != 0:
        return f"unavailable (exit {result.returncode})"
    return "\n".join(part for part in (result.stdout.strip(), result.stderr.strip()) if part)


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def file_entry(path):
    path = Path(path)
    return {"file": path.name, "bytes": path.stat().st_size, "sha256": sha256(path)}


def is_tracked(rel):
    result = subprocess.run(
        ["git", "ls-files", "--error-unmatch", rel], cwd=ROOT, capture_output=True, check=False
    )
    return result.returncode == 0


def repo_file(rel):
    path = ROOT / rel
    if not path.exists():
        return {"path": rel, "present": False, "committed": is_tracked(rel)}
    return {"path": rel, "present": True, "committed": is_tracked(rel), "sha256": sha256(path)}


def dir_size(path):
    return sum(f.stat().st_size for f in Path(path).rglob("*") if f.is_file() and not f.is_symlink())


def to_jsonable(value):
    if isinstance(value, dict):
        return {str(k): to_jsonable(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [to_jsonable(v) for v in value]
    if isinstance(value, (datetime.datetime, datetime.date)):
        return value.isoformat()
    if isinstance(value, bytes):
        return f"<{len(value)} bytes>"
    return value


def plist_load(path):
    with open(path, "rb") as handle:
        return plistlib.load(handle)


def read_text(path):
    path = Path(path)
    return path.read_text(encoding="utf-8", errors="replace") if path.exists() else ""


# ---------------------------------------------------------------- common


def git_info():
    event = {}
    event_path = os.environ.get("GITHUB_EVENT_PATH")
    if event_path and Path(event_path).exists():
        try:
            event = json.loads(Path(event_path).read_text(encoding="utf-8"))
        except ValueError:
            event = {}
    server = os.environ.get("GITHUB_SERVER_URL", "https://github.com")
    repo = os.environ.get("GITHUB_REPOSITORY", "")
    run_id = os.environ.get("GITHUB_RUN_ID", "")
    attempt = os.environ.get("GITHUB_RUN_ATTEMPT", "1")
    status = run(["git", "status", "--porcelain"], cwd=ROOT)
    info = {
        "commit": run(["git", "rev-parse", "HEAD"], cwd=ROOT),
        "ref": os.environ.get("GITHUB_REF", ""),
        "event": os.environ.get("GITHUB_EVENT_NAME", "local"),
        "run": f"{server}/{repo}/actions/runs/{run_id}/attempts/{attempt}" if run_id else None,
        "working_tree_changes": [line for line in status.splitlines() if line.strip()],
    }
    pull_request = event.get("pull_request")
    if pull_request:
        info["pull_request"] = {
            "number": pull_request.get("number"),
            "head_commit": pull_request.get("head", {}).get("sha"),
            "base_commit": pull_request.get("base", {}).get("sha"),
        }
    return info


def npm_info():
    lock = json.loads((ROOT / "package-lock.json").read_text(encoding="utf-8"))
    package = json.loads((ROOT / "package.json").read_text(encoding="utf-8"))
    entries = lock.get("packages", {})
    direct = []
    for section in ("dependencies", "devDependencies"):
        for name, wanted in sorted(package.get(section, {}).items()):
            entry = entries.get(f"node_modules/{name}", {})
            direct.append(
                {
                    "name": name,
                    "requested": wanted,
                    "version": entry.get("version"),
                    "integrity": entry.get("integrity"),
                    "dev": section == "devDependencies",
                }
            )
    return {
        "node": run(["node", "--version"]),
        "npm": run(["npm", "--version"]),
        "install_command": "npm ci --ignore-scripts",
        "package_lock": repo_file("package-lock.json"),
        "lockfile_version": lock.get("lockfileVersion"),
        "resolved_package_count": len([key for key in entries if key]),
        "direct_dependencies": direct,
    }, entries


def lock_version(entries, name):
    return entries.get(f"node_modules/{name}", {}).get("version")


def web_assets():
    www = ROOT / "www"
    committed = is_tracked("www/index.html")
    files = [
        {"file": p.relative_to(ROOT).as_posix(), "sha256": sha256(p)}
        for p in sorted(www.rglob("*"))
        if p.is_file()
    ] if www.is_dir() else []
    return {
        "www_committed": committed,
        "files": files,
        "note": None if committed else "www/ is not committed; CI bundled a one-line placeholder page",
    }


def base_manifest(platform, signed):
    npm, entries = npm_info()
    return {
        "manifest_version": MANIFEST_VERSION,
        "platform": platform,
        "signed": signed,
        "purpose": "store release candidate" if signed else "unsigned verification build (not for store upload)",
        "generated_at": datetime.datetime.now(datetime.timezone.utc).isoformat(timespec="seconds"),
        "source": git_info(),
        "npm": npm,
        "web_assets": web_assets(),
    }, entries


def write_outputs(manifest, out, summary_lines):
    out = Path(out)
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(manifest, indent=2))
    summary = "\n".join(summary_lines) + "\n"
    step_summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if step_summary:
        with open(step_summary, "a", encoding="utf-8") as handle:
            handle.write(summary)
    for warning in manifest.get("warnings", []):
        print(f"::warning::{manifest['platform']}: {warning}")


def table(rows):
    lines = ["| Item | Value |", "| --- | --- |"]
    lines += [f"| {key} | {value} |" for key, value in rows]
    return lines


def text(value):
    """Short readable form of a plist or JSON value for the job summary."""
    if isinstance(value, (list, tuple)):
        return ", ".join(text(v) for v in value)
    if isinstance(value, dict):
        return json.dumps(value, sort_keys=True)
    return str(value)


# ---------------------------------------------------------------- iOS


def podfile_lock_info():
    rel = "ios/App/Podfile.lock"
    info = repo_file(rel)
    path = ROOT / rel
    if not path.exists():
        return info
    text = path.read_text(encoding="utf-8")
    pods = {}
    section = None
    for line in text.splitlines():
        if line and not line.startswith(" "):
            section = line.rstrip(":")
            continue
        if section == "PODS":
            match = re.match(r'^  - "?([^"\s]+) \(([^)]+)\)"?:?$', line)
            if match:
                pods[match.group(1)] = match.group(2)
    checksum = re.search(r"^PODFILE CHECKSUM: (\S+)", text, re.M)
    cocoapods = re.search(r"^COCOAPODS: (\S+)", text, re.M)
    unchanged = subprocess.run(
        ["git", "diff", "--quiet", "-I", "^COCOAPODS: ", "--", rel], cwd=ROOT, check=False
    ).returncode == 0
    info.update(
        {
            "matches_commit": bool(info["committed"] and unchanged),
            "podfile_checksum": checksum.group(1) if checksum else None,
            "written_by_cocoapods": cocoapods.group(1) if cocoapods else None,
            "pods": pods,
        }
    )
    return info


def podfile_plugins(entries):
    text = read_text(ROOT / "ios/App/Podfile")
    plugins = []
    for pod, package in re.findall(
        r"pod '([^']+)', :path => '(?:\.\./)+node_modules/([^']+)'", text
    ):
        plugins.append({"pod": pod, "package": package, "version": lock_version(entries, package)})
    return plugins


def bundle_details(bundle):
    info = plist_load(bundle / "Info.plist")
    details = {
        "bundle": bundle.name,
        "bundle_id": info.get("CFBundleIdentifier"),
        "MARKETING_VERSION": info.get("CFBundleShortVersionString"),
        "CURRENT_PROJECT_VERSION": info.get("CFBundleVersion"),
        "minimum_os": info.get("MinimumOSVersion"),
        "built_with": {
            "sdk": info.get("DTSDKName"),
            "xcode": info.get("DTXcode"),
            "xcode_build": info.get("DTXcodeBuild"),
        },
        "capabilities": {k: to_jsonable(info[k]) for k in IOS_CAPABILITY_KEYS if k in info},
        "usage_descriptions": {
            k: info[k] for k in sorted(info) if k.startswith("NS") and k.endswith("UsageDescription")
        },
        "url_schemes": sorted(
            {s for t in info.get("CFBundleURLTypes", []) for s in t.get("CFBundleURLSchemes", [])}
        ),
    }
    extension_point = info.get("NSExtension", {}).get("NSExtensionPointIdentifier")
    if extension_point:
        details["extension_point"] = extension_point
    executable = bundle / str(info.get("CFBundleExecutable", ""))
    if executable.is_file():
        details["executable_sha256"] = sha256(executable)
    details["bytes"] = dir_size(bundle)
    return details


def signature_details(bundle, workdir):
    entitlements = subprocess.run(
        ["codesign", "-d", "--entitlements", "-", "--xml", str(bundle)],
        capture_output=True, check=False,
    )
    verify = subprocess.run(
        ["codesign", "--verify", "--deep", "--strict", str(bundle)],
        capture_output=True, text=True, check=False,
    )
    prefix = Path(workdir) / f"{bundle.stem}-cert"
    described = subprocess.run(
        ["codesign", "-dvv", f"--extract-certificates={prefix}", str(bundle)],
        capture_output=True, text=True, check=False,
    )
    team = re.search(r"^TeamIdentifier=(\S+)", described.stderr, re.M)
    # Only the identity type ("Apple Distribution"), not the holder's name.
    identity_type = re.search(r"^Authority=([^:\n]+)", described.stderr, re.M)
    leaf = Path(f"{prefix}0")
    parsed = None
    if entitlements.returncode == 0 and entitlements.stdout.strip():
        parsed = to_jsonable(plistlib.loads(entitlements.stdout))
    return {
        "verified": verify.returncode == 0,
        "team": team.group(1) if team else None,
        "identity_type": identity_type.group(1) if identity_type else None,
        "certificate_sha256": sha256(leaf) if leaf.exists() else None,
        "entitlements": parsed,
    }


def framework_list(app):
    frameworks = []
    for framework in sorted((app / "Frameworks").glob("*")):
        info_path = framework / "Info.plist"
        info = plist_load(info_path) if info_path.exists() else {}
        frameworks.append(
            {
                "name": framework.name,
                "version": info.get("CFBundleShortVersionString"),
                "bytes": dir_size(framework) if framework.is_dir() else framework.stat().st_size,
            }
        )
    return frameworks


def cmd_ios(args):
    signed = bool(args.ipa)
    manifest, entries = base_manifest("ios", signed)
    warnings = []
    pod_env = dict(os.environ, LANG="en_US.UTF-8", LC_ALL="en_US.UTF-8")
    pod_version = run(["pod", "--version"], env=pod_env).splitlines()
    manifest["tools"] = {
        "macos": run(["sw_vers", "-productVersion"]),
        "xcode": " / ".join(run(["xcodebuild", "-version"]).splitlines()),
        "iphoneos_sdk": run(["xcrun", "--sdk", "iphoneos", "--show-sdk-version"]),
        "cocoapods": pod_version[-1] if pod_version else None,
        "ruby": run(["ruby", "--version"]),
    }
    lock = podfile_lock_info()
    manifest["dependencies"] = {
        "podfile": repo_file("ios/App/Podfile"),
        "podfile_lock": lock,
        "capacitor_ios": lock_version(entries, "@capacitor/ios"),
        "capacitor_plugins": podfile_plugins(entries),
    }
    if not lock.get("committed"):
        warnings.append("Podfile.lock is not committed; CocoaPods versions are not pinned")
    elif not lock.get("matches_commit"):
        warnings.append("pod install changed Podfile.lock; CocoaPods versions differ from the commit")

    archive = Path(args.archive)
    with tempfile.TemporaryDirectory() as workdir:
        if signed:
            subprocess.run(["ditto", "-x", "-k", str(args.ipa), workdir], check=True)
            apps = sorted(Path(workdir, "Payload").glob("*.app"))
        else:
            apps = sorted((archive / "Products/Applications").glob("*.app"))
        if not apps:
            fail("No .app found in the build output")
        app = apps[0]
        app_details = bundle_details(app)
        extensions = [bundle_details(p) for p in sorted((app / "PlugIns").glob("*.appex"))]
        if signed:
            app_details["signature"] = signature_details(app, workdir)
            for extension, path in zip(extensions, sorted((app / "PlugIns").glob("*.appex"))):
                extension["signature"] = signature_details(path, workdir)
        frameworks = framework_list(app)
        privacy_manifests = sorted(
            p.relative_to(app).as_posix() for p in app.rglob("PrivacyInfo.xcprivacy")
        )

    manifest["app"] = app_details
    manifest["app_extensions"] = extensions
    manifest["embedded_frameworks"] = frameworks
    manifest["privacy_manifests"] = privacy_manifests
    manifest["source_entitlements"] = {
        p.relative_to(ROOT).as_posix(): to_jsonable(plist_load(p))
        for p in sorted((ROOT / "ios/App").glob("*/*.entitlements"))
    }
    if args.profiles:
        manifest["provisioning_profiles"] = json.loads(Path(args.profiles).read_text(encoding="utf-8"))
        soon = datetime.date.today() + datetime.timedelta(days=30)
        for profile in manifest["provisioning_profiles"]:
            if profile.get("expires") and datetime.date.fromisoformat(profile["expires"]) <= soon:
                warnings.append(f"the {profile['target']} provisioning profile expires on {profile['expires']}")
    if signed:
        for bundle in [app_details, *extensions]:
            signature = bundle.get("signature", {})
            if not signature.get("verified"):
                warnings.append(f"codesign could not verify {bundle['bundle']}")
            aps = (signature.get("entitlements") or {}).get("aps-environment")
            if aps not in (None, "production"):
                warnings.append(f"{bundle['bundle']} is signed with aps-environment={aps}, not production")
    manifest["artifacts"] = [file_entry(p) for p in args.artifact]
    manifest["warnings"] = warnings

    title = "signed IPA" if signed else "unsigned verification build"
    entitlement_text = "; ".join(
        f"{Path(path).name}: " + ", ".join(f"{k}={text(v)}" for k, v in values.items())
        for path, values in manifest["source_entitlements"].items()
    )
    rows = [
        ("Commit", f"`{manifest['source']['commit']}`"),
        ("Bundle ID", app_details["bundle_id"]),
        ("MARKETING_VERSION / CURRENT_PROJECT_VERSION",
         f"{app_details['MARKETING_VERSION']} / {app_details['CURRENT_PROJECT_VERSION']}"),
        ("Xcode / iOS SDK / macOS",
         f"{manifest['tools']['xcode']} / {manifest['tools']['iphoneos_sdk']} / {manifest['tools']['macos']}"),
        ("CocoaPods / Node / npm",
         f"{manifest['tools']['cocoapods']} / {manifest['npm']['node']} / {manifest['npm']['npm']}"),
        ("Podfile.lock",
         f"`{lock.get('sha256', 'missing')}` ({'committed' if lock.get('committed') else 'NOT committed'})"),
        ("package-lock.json", f"`{manifest['npm']['package_lock'].get('sha256')}`"),
        ("Capacitor plugins (pod: npm package)", ", ".join(
            f"{p['pod']}: {p['package']} {p['version']}" for p in manifest["dependencies"]["capacitor_plugins"])),
        ("Pods", ", ".join(f"{k} {v}" for k, v in lock.get("pods", {}).items()) or "none"),
        ("Source entitlements", entitlement_text or "none"),
        ("Info.plist capabilities", "; ".join(
            f"{k}: {text(v)}" for k, v in app_details["capabilities"].items()) or "none"),
        ("Usage descriptions", ", ".join(app_details["usage_descriptions"]) or "none"),
        ("App extensions", ", ".join(e["bundle_id"] or e["bundle"] for e in extensions) or "none"),
        ("Embedded frameworks", f"{len(frameworks)}: " + ", ".join(
            f"{f['name']} ({f['bytes'] // 1024} KiB)" for f in frameworks)),
        ("App size", f"{app_details['bytes'] // 1024} KiB"),
    ]
    if signed:
        signature = app_details["signature"]
        rows += [
            ("Signed entitlements", "; ".join(
                f"{k}={text(v)}" for k, v in (signature.get("entitlements") or {}).items())),
            ("Signing identity / team", f"{signature['identity_type']} / {signature['team']}"),
            ("Certificate SHA-256", f"`{signature['certificate_sha256']}`"),
        ]
    rows += [(f"Artifact {a['file']}", f"`{a['sha256']}` ({a['bytes']} bytes)") for a in manifest["artifacts"]]
    lines = [f"## iOS build manifest ({title})", ""] + table(rows)
    if warnings:
        lines += ["", "**Warnings**", ""] + [f"- {w}" for w in warnings]
    write_outputs(manifest, args.out, lines + [""])


# ---------------------------------------------------------------- Android


def find_merged_manifest(build_dir):
    for kind in ("bundle_manifest", "merged_manifests", "merged_manifest"):
        base = Path(build_dir) / "intermediates" / kind / "productionRelease"
        if base.is_dir():
            found = sorted(base.rglob("AndroidManifest.xml"))
            if found:
                return found[0]
    fail(f"No merged release AndroidManifest.xml under {build_dir}/intermediates")
    return None


def android_attr(element, name):
    return element.get(ANDROID_NS + name) if element is not None else None


def android_manifest_details(path):
    root = ET.parse(path).getroot()
    uses_sdk = root.find("uses-sdk")
    application = root.find("application")
    permissions = []
    for tag in ("uses-permission", "uses-permission-sdk-23"):
        for element in root.findall(tag):
            entry = {"name": android_attr(element, "name")}
            if android_attr(element, "maxSdkVersion"):
                entry["max_sdk"] = android_attr(element, "maxSdkVersion")
            if tag != "uses-permission":
                entry["tag"] = tag
            permissions.append(entry)
    permissions.sort(key=lambda entry: entry["name"] or "")
    features = [
        {
            "name": android_attr(e, "name") or f"glEsVersion {android_attr(e, 'glEsVersion')}",
            "required": android_attr(e, "required") != "false",
        }
        for e in root.findall("uses-feature")
    ]
    exported = []
    flags = {}
    if application is not None:
        for tag in ("activity", "activity-alias", "service", "receiver", "provider"):
            for element in application.findall(tag):
                if android_attr(element, "exported") != "true":
                    continue
                filters = element.findall("intent-filter")
                item = {"type": tag, "name": android_attr(element, "name")}
                if android_attr(element, "permission"):
                    item["permission"] = android_attr(element, "permission")
                actions = sorted({android_attr(a, "name") for f in filters for a in f.findall("action")})
                schemes = sorted(
                    {android_attr(d, "scheme") for f in filters for d in f.findall("data") if android_attr(d, "scheme")}
                )
                if actions:
                    item["actions"] = actions
                if schemes:
                    item["schemes"] = schemes
                exported.append(item)
        for key in (
            "allowBackup", "usesCleartextTraffic", "debuggable", "networkSecurityConfig",
            "extractNativeLibs", "dataExtractionRules", "fullBackupContent",
        ):
            if android_attr(application, key) is not None:
                flags[key] = android_attr(application, key)
    return {
        "package": root.get("package"),
        "versionCode": android_attr(root, "versionCode"),
        "versionName": android_attr(root, "versionName"),
        "minSdkVersion": android_attr(uses_sdk, "minSdkVersion"),
        "targetSdkVersion": android_attr(uses_sdk, "targetSdkVersion"),
        "application_flags": flags,
        "permissions": permissions,
        "declared_permissions": sorted(
            android_attr(e, "name") for e in root.findall("permission") if android_attr(e, "name")
        ),
        "features": features,
        "exported_components": exported,
    }


def aab_contents(path):
    with zipfile.ZipFile(path) as bundle:
        infos = bundle.infolist()
    native = [
        {"path": i.filename, "bytes": i.file_size} for i in infos if i.filename.endswith(".so")
    ]
    dex = [i for i in infos if i.filename.endswith(".dex")]
    return {
        "entries": len(infos),
        "uncompressed_bytes": sum(i.file_size for i in infos),
        "modules": sorted(
            {i.filename.split("/")[0] for i in infos if "/" in i.filename}
            - {"META-INF", "BUNDLE-METADATA"}
        ),
        "abis": sorted(
            {i.filename.split("/")[2] for i in infos if re.match(r"^[^/]+/lib/[^/]+/", i.filename)}
        ),
        "native_libraries": native,
        "dex_files": len(dex),
        "dex_bytes": sum(i.file_size for i in dex),
        "has_mapping_metadata": any(
            i.filename.startswith("BUNDLE-METADATA/com.android.tools.build.obfuscation/") for i in infos
        ),
    }


def gradle_details(records):
    records = Path(records)
    version_text = read_text(records / "gradle-version.txt")
    build_env = read_text(records / "gradle-build-environment.txt")
    deps_path = records / "gradle-dependencies.txt"
    deps_text = read_text(deps_path)

    def search(pattern, text):
        match = re.search(pattern, text, re.M)
        return match.group(1).strip() if match else None

    def plugin(coordinate):
        match = re.search(re.escape(coordinate) + r":(\S+)(?: -> (\S+))?", build_env)
        return (match.group(2) or match.group(1)) if match else None

    resolved = set()
    for line in deps_text.splitlines():
        if line.rstrip().endswith(("(c)", "(n)")):
            continue
        match = re.search(r"[+\\]--- ([^\s:]+):([^\s:]+)(?::([^\s]+))?(?: -> ([^\s]+))?", line)
        if match and (match.group(4) or match.group(3)):
            resolved.add(f"{match.group(1)}:{match.group(2)}:{match.group(4) or match.group(3)}")
    verification = records / "gradle-verification-metadata.xml"
    components = 0
    if verification.exists():
        components = sum(
            1 for e in ET.parse(verification).getroot().iter() if e.tag.endswith("}component")
        )
    sdk_root = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""

    def listing(sub):
        path = Path(sdk_root, sub)
        return sorted(os.listdir(path)) if sdk_root and path.is_dir() else []

    return {
        "tools": {
            "gradle": search(r"^Gradle (\S+)", version_text),
            "gradle_jvm": search(r"^(?:Launcher |Daemon )?JVM:\s+(.+)$", version_text),
            "kotlin_dsl": search(r"^Kotlin:\s+(.+)$", version_text),
            "java": " / ".join(run(["java", "-version"]).splitlines()),
            "android_gradle_plugin": plugin("com.android.tools.build:gradle"),
            "google_services_plugin": plugin("com.google.gms:google-services"),
            "android_sdk_build_tools_installed": listing("build-tools"),
            "android_sdk_platforms_installed": listing("platforms"),
        },
        "dependencies": {
            "wrapper": repo_file("android/gradle/wrapper/gradle-wrapper.properties"),
            "wrapper_distribution": (search(
                r"^distributionUrl=(.+)$", read_text(ROOT / "android/gradle/wrapper/gradle-wrapper.properties")
            ) or "").replace("\\:", ":"),
            "release_runtime_classpath_file": file_entry(deps_path) if deps_path.exists() else None,
            "release_runtime_classpath": sorted(resolved),
            "verification_metadata": dict(file_entry(verification), components=components)
            if verification.exists() else None,
        },
    }


def android_plugins(entries):
    plugins_file = ROOT / "android/app/src/main/assets/capacitor.plugins.json"
    plugins = json.loads(read_text(plugins_file) or "[]")
    listed = [{"package": p.get("pkg"), "version": lock_version(entries, p.get("pkg", ""))} for p in plugins]
    return listed


def cmd_android(args):
    manifest, entries = base_manifest("android", args.signed)
    warnings = []
    merged = find_merged_manifest(args.build_dir)
    if args.merged_manifest_copy:
        shutil.copyfile(merged, args.merged_manifest_copy)
    details = android_manifest_details(merged)
    gradle = gradle_details(args.gradle_records)
    manifest["tools"] = gradle["tools"]
    manifest["tools"]["runner_os"] = run(["lsb_release", "-ds"])
    manifest["dependencies"] = dict(
        gradle["dependencies"],
        capacitor_android=lock_version(entries, "@capacitor/android"),
        capacitor_plugins=android_plugins(entries),
    )
    variables = dict(re.findall(r"^\s*(\w+)\s*=\s*'?([\w.]+)'?\s*$", read_text(ROOT / "android/variables.gradle"), re.M))
    try:
        merged_name = Path(merged).resolve().relative_to(ROOT).as_posix()
    except ValueError:
        merged_name = Path(merged).name
    manifest["app"] = dict(
        details,
        merged_manifest=merged_name,
        compileSdkVersion=variables.get("compileSdkVersion"),
    )
    aab = Path(args.aab)
    manifest["bundle"] = aab_contents(aab)
    if args.signed:
        certificate = run(["keytool", "-printcert", "-jarfile", str(aab)])
        fingerprint = re.search(r"SHA256:\s*([0-9A-Fa-f:]+)", certificate)
        validity = re.search(r"Valid from: (.+?) until: (.+)$", certificate, re.M)
        verify = run(["jarsigner", "-verify", str(aab)])
        manifest["signature"] = {
            "upload_certificate_sha256": fingerprint.group(1) if fingerprint else None,
            "valid_from": validity.group(1) if validity else None,
            "valid_until": validity.group(2) if validity else None,
            "jarsigner_verified": "jar verified" in verify,
        }
        if not manifest["signature"]["jarsigner_verified"]:
            warnings.append("jarsigner could not verify the signed bundle")
    if details["application_flags"].get("debuggable") == "true":
        warnings.append("the release manifest is debuggable")
    manifest["artifacts"] = [file_entry(aab)] + [file_entry(p) for p in args.artifact]
    manifest["warnings"] = warnings

    title = "bundle signed with the upload key" if args.signed else "unsigned verification build"
    tools = manifest["tools"]
    rows = [
        ("Commit", f"`{manifest['source']['commit']}`"),
        ("Application ID", details["package"]),
        ("versionName / versionCode", f"{details['versionName']} / {details['versionCode']}"),
        ("minSdk / targetSdk / compileSdk",
         f"{details['minSdkVersion']} / {details['targetSdkVersion']} / {variables.get('compileSdkVersion')}"),
        ("JDK", tools["java"]),
        ("Gradle / Android Gradle Plugin", f"{tools['gradle']} / {tools['android_gradle_plugin']}"),
        ("Node / npm", f"{manifest['npm']['node']} / {manifest['npm']['npm']}"),
        ("package-lock.json", f"`{manifest['npm']['package_lock'].get('sha256')}`"),
        ("Capacitor plugins", ", ".join(
            f"{p['package']} {p['version']}" for p in manifest["dependencies"]["capacitor_plugins"])),
        ("Resolved release dependencies", str(len(gradle["dependencies"]["release_runtime_classpath"]))),
        ("Permissions", ", ".join(
            p["name"] + (f" (max SDK {p['max_sdk']})" if p.get("max_sdk") else "") for p in details["permissions"])),
        ("Features", ", ".join(f["name"] for f in details["features"]) or "none"),
        ("Exported components", ", ".join(
            f"{c['type']} {c['name']}" for c in details["exported_components"]) or "none"),
        ("Native ABIs", ", ".join(manifest["bundle"]["abis"]) or "none"),
        ("Native libraries", str(len(manifest["bundle"]["native_libraries"]))),
    ]
    if args.signed:
        rows.append(("Upload certificate SHA-256", f"`{manifest['signature']['upload_certificate_sha256']}`"))
    rows += [(f"Artifact {a['file']}", f"`{a['sha256']}` ({a['bytes']} bytes)") for a in manifest["artifacts"]]
    lines = [f"## Android build manifest ({title})", ""] + table(rows)
    if warnings:
        lines += ["", "**Warnings**", ""] + [f"- {w}" for w in warnings]
    write_outputs(manifest, args.out, lines + [""])


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)

    ios = commands.add_parser("ios")
    ios.add_argument("--archive", required=True)
    ios.add_argument("--ipa")
    ios.add_argument("--profiles")
    ios.add_argument("--artifact", action="append", default=[])
    ios.add_argument("--out", required=True)
    ios.set_defaults(func=cmd_ios)

    android = commands.add_parser("android")
    android.add_argument("--aab", required=True)
    android.add_argument("--signed", action="store_true")
    android.add_argument("--build-dir", required=True)
    android.add_argument("--gradle-records", required=True)
    android.add_argument("--merged-manifest-copy")
    android.add_argument("--artifact", action="append", default=[])
    android.add_argument("--out", required=True)
    android.set_defaults(func=cmd_android)

    args = parser.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
