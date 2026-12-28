// Explicit environment entry points. Configuration is selected by native build
// variants; these commands never rewrite the tracked production configuration.
const { spawnSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

const root = path.resolve(__dirname, "..");
const [platform, environment, action, ...extra] = process.argv.slice(2);
const actions = ["prepare", "run", "build", "apk", "aab"];
if (!["ios", "android"].includes(platform) || !["production", "staging"].includes(environment) || !actions.includes(action) || extra.length) {
  console.error("Usage: node scripts/mobile.js <ios|android> <production|staging> <prepare|run|build|apk|aab>");
  process.exit(1);
}
if (platform === "ios" && ["apk", "aab"].includes(action) || platform === "android" && action === "build") {
  console.error("Use build for iOS, or apk/aab for Android.");
  process.exit(1);
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { cwd: root, stdio: "inherit", ...options });
  if (result.error) console.error(result.error.message);
  if (result.status !== 0) process.exit(result.status || 1);
}

// Capacitor otherwise skips pod install with only a warning when pod is absent.
if (platform === "ios") {
  const pods = spawnSync("pod", ["--version"], { cwd: root, stdio: "ignore" });
  if (pods.error || pods.status !== 0) {
    console.error("CocoaPods is required for iOS preparation. Ensure pod --version succeeds, then retry (see README.md).");
    process.exit(1);
  }
}

run(process.execPath, ["scripts/check-app-version.js"]);
// cap sync requires an index file even though the site is loaded remotely.
if (!fs.existsSync(path.join(root, "www/index.html"))) {
  fs.mkdirSync(path.join(root, "www"), { recursive: true });
  fs.writeFileSync(path.join(root, "www/index.html"), "<!doctype html><title>6529</title>\n");
}
run("npx", ["--no-install", "cap", "sync", platform]);
const variantName = platform === "ios"
  ? environment === "staging" ? "mobileStaging6529" : "mobile6529"
  : `${environment}Debug`;
if (action === "prepare") {
  if (platform === "ios") {
    console.log("Shared iOS project synced. In Xcode, select mobile6529 for production or mobileStaging6529 for staging.");
  } else {
    console.log(`Shared Android project synced. For a manual ${environment} build, select ${variantName} in Android Studio.`);
  }
  process.exit(0);
}
console.log(`Building ${platform} for ${environment}.`);
if (action === "run") {
  const variant = platform === "ios"
    ? ["--scheme", environment === "staging" ? "mobileStaging6529" : "mobile6529", "--configuration", environment === "staging" ? "Debug-Staging" : "Debug"]
    : ["--flavor", environment];
  run("npx", ["--no-install", "cap", "run", platform, ...variant]);
} else if (platform === "ios") {
  // Keep archives outside Xcode’s build directory, which cap sync cleans.
  run("xcodebuild", ["archive", "-workspace", "ios/App/App.xcworkspace",
    "-scheme", environment === "staging" ? "mobileStaging6529" : "mobile6529",
    "-configuration", environment === "staging" ? "Release-Staging" : "Release",
    "-destination", "generic/platform=iOS", "-archivePath", `ios/App/archives/${environment}.xcarchive`]);
} else if (action === "apk") {
  const variant = `${environment[0].toUpperCase()}${environment.slice(1)}Debug`;
  run("./gradlew", [`:app:assemble${variant}`], { cwd: path.join(root, "android") });
} else {
  run(process.execPath, ["scripts/build-android.js", "--type=AAB", `--flavor=${environment}`]);
}
