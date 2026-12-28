const { spawnSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

const root = path.resolve(__dirname, "..");

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { cwd: root, stdio: "inherit", ...options });
  if (result.error) throw new Error(`${path.basename(command)} could not start: ${result.error.message}`);
  if (result.status !== 0) throw new Error(`${path.basename(command)} failed (exit ${result.status ?? result.signal}).`);
}

function javaTool(name) {
  return process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", name) : name;
}

function signerEnvironment(signing) {
  return {
    ...process.env,
    ANDROID_KEYSTORE_PASS: signing.storePassword,
    ANDROID_KEYSTORE_ALIAS_PASS: signing.keyPassword,
  };
}

function verifyBundle(bundle, signing) {
  // Trust the configured upload key, and reject unsigned entries, disabled
  // algorithms, modified contents or a signer that does not match its alias.
  run(javaTool("jarsigner"), [
    "-verify", "-strict", "-keystore", signing.keystore,
    "-storepass:env", "ANDROID_KEYSTORE_PASS", bundle, signing.alias,
  ], { env: signerEnvironment(signing) });
}

function signBundle(unsignedBundle, signedBundle, signing) {
  const temporary = fs.mkdtempSync(path.join(path.dirname(signedBundle), ".signing-"));
  const candidate = path.join(temporary, path.basename(signedBundle));
  try {
    // Use SHA-256 digests and let Java 21 select a supported signature
    // algorithm for the key type (RSA or EC), instead of forcing SHA-1.
    run(javaTool("jarsigner"), [
      "-digestalg", "SHA-256", "-keystore", signing.keystore,
      "-storepass:env", "ANDROID_KEYSTORE_PASS",
      "-keypass:env", "ANDROID_KEYSTORE_ALIAS_PASS",
      "-signedjar", candidate, unsignedBundle, signing.alias,
    ], { env: signerEnvironment(signing) });
    verifyBundle(candidate, signing);
    // Only publish the output after verification succeeds.
    fs.renameSync(candidate, signedBundle);
  } finally {
    fs.rmSync(temporary, { recursive: true, force: true });
  }
}

function main() {
  require("dotenv").config({ path: path.join(root, ".env") });
  const args = process.argv.slice(2);
  const buildType = args.find((arg) => arg.startsWith("--type="))?.slice(7);
  const flavor = args.find((arg) => arg.startsWith("--flavor="))?.slice(9) || "production";
  if (!["AAB", "APK"].includes(buildType) || !["production", "staging"].includes(flavor) || args.some((arg) => !arg.startsWith("--type=") && !arg.startsWith("--flavor="))) {
    throw new Error("Usage: node scripts/build-android.js --type=<AAB|APK> [--flavor=<production|staging>]");
  }
  const { ANDROID_KEYSTORE_ALIAS, ANDROID_KEYSTORE_ALIAS_PASS, ANDROID_KEYSTORE_PASS, ANDROID_KEYSTORE_PATH } = process.env;
  if (!ANDROID_KEYSTORE_ALIAS || !ANDROID_KEYSTORE_ALIAS_PASS || !ANDROID_KEYSTORE_PASS || !ANDROID_KEYSTORE_PATH) {
    throw new Error("Missing Android signing variables in .env (see README.md).");
  }

  const directory = path.join(root, "android/app/build/outputs", buildType === "AAB" ? `bundle/${flavor}Release` : `apk/${flavor}/release`);
  if (buildType === "AAB") {
    const variant = `${flavor[0].toUpperCase()}${flavor.slice(1)}Release`;
    run("./gradlew", [`:app:bundle${variant}`], { cwd: path.join(root, "android") });
    signBundle(
      path.join(directory, `app-${flavor}-release.aab`),
      path.join(directory, `app-${flavor}-release-signed.aab`),
      { keystore: path.resolve(root, ANDROID_KEYSTORE_PATH), alias: ANDROID_KEYSTORE_ALIAS, storePassword: ANDROID_KEYSTORE_PASS, keyPassword: ANDROID_KEYSTORE_ALIAS_PASS },
    );
  } else {
    // Preserve the existing signed release-mode APK command.
    run("npx", [
      "--no-install", "cap", "build", "android", `--flavor=${flavor}`,
      "--androidreleasetype=APK",
      `--keystorealias=${ANDROID_KEYSTORE_ALIAS}`,
      `--keystorealiaspass=${ANDROID_KEYSTORE_ALIAS_PASS}`,
      `--keystorepass=${ANDROID_KEYSTORE_PASS}`,
      `--keystorepath=${path.resolve(root, ANDROID_KEYSTORE_PATH)}`,
    ]);
  }
  console.log(`Signed ${flavor} ${buildType}: ${directory}`);
}

if (require.main === module) {
  try {
    main();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}

module.exports = { signBundle, verifyBundle };
