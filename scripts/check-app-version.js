// Checks that the app version appended to the web view's user agent
// (appendUserAgent in capacitor.config.json) matches the version of the
// native builds: Android versionName and every iOS MARKETING_VERSION.
// Run by `npm run check:version` and before every sync for a build.
const fs = require("fs");
const path = require("path");

const root = path.join(__dirname, "..");
const read = (file) => fs.readFileSync(path.join(root, file), "utf8");

const problems = [];

const config = JSON.parse(read("capacitor.config.json"));
const uaMatch = /^6529Mobile\/(\d+(?:\.\d+)*)$/.exec(config.appendUserAgent ?? "");
if (!uaMatch) {
  problems.push(
    `capacitor.config.json: appendUserAgent must look like "6529Mobile/1.3", found ${JSON.stringify(config.appendUserAgent)}`
  );
}
const uaVersion = uaMatch?.[1];

const androidVersion = /versionName\s+"([^"]+)"/.exec(read("android/app/build.gradle"))?.[1];
if (!androidVersion) {
  problems.push("android/app/build.gradle: versionName not found");
} else if (uaVersion && androidVersion !== uaVersion) {
  problems.push(`android/app/build.gradle: versionName is ${androidVersion}, user agent says ${uaVersion}`);
}

const iosVersions = new Set(
  [...read("ios/App/App.xcodeproj/project.pbxproj").matchAll(/MARKETING_VERSION = ([^;]+);/g)].map((m) =>
    m[1].trim().replace(/^"|"$/g, "")
  )
);
if (iosVersions.size === 0) {
  problems.push("ios/App/App.xcodeproj/project.pbxproj: MARKETING_VERSION not found");
}
for (const version of iosVersions) {
  if (uaVersion && version !== uaVersion) {
    problems.push(`ios/App/App.xcodeproj/project.pbxproj: MARKETING_VERSION ${version}, user agent says ${uaVersion}`);
  }
}

if (problems.length > 0) {
  console.error("App version mismatch:\n  " + problems.join("\n  "));
  console.error('Set the same version in all three places (see "Versions" in README.md).');
  process.exit(1);
}
console.log(`App version ${uaVersion} matches capacitor.config.json, Android and iOS.`);
