const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const vm = require("node:vm");
const { spawnSync } = require("node:child_process");
const { signBundle, verifyBundle } = require("./build-android");

const root = path.resolve(__dirname, "..");
const javaTool = (name) => process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin", name) : name;
function run(command, args, options = {}) {
  const result = spawnSync(command, args, { encoding: "utf8", ...options });
  assert.equal(result.status, 0, result.stderr || result.error?.message || result.stdout);
  return result.stdout;
}

for (const algorithm of ["RSA", "EC"]) {
  test(`AAB signing verifies ${algorithm} keys and rejects unsigned/tampered bundles`, () => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "mobile-signing-test-"));
    try {
      const keystore = path.join(directory, "upload.p12");
      const password = "test-only-password";
      const env = { ...process.env, BUILD_TEST_PASSWORD: password };
      run(javaTool("keytool"), [
        "-genkeypair", "-storetype", "PKCS12", "-keystore", keystore,
        "-alias", "upload", "-keyalg", algorithm,
        ...(algorithm === "RSA" ? ["-keysize", "2048"] : ["-groupname", "secp256r1"]),
        "-dname", "CN=Mobile Build Test", "-validity", "3650", "-noprompt",
        "-storepass:env", "BUILD_TEST_PASSWORD", "-keypass:env", "BUILD_TEST_PASSWORD",
      ], { env });
      fs.writeFileSync(path.join(directory, "payload.txt"), "original fixture");
      const unsigned = path.join(directory, "unsigned.aab");
      const signed = path.join(directory, "signed.aab");
      run(javaTool("jar"), ["--create", "--file", unsigned, "-C", directory, "payload.txt"]);
      const signing = { keystore, alias: "upload", storePassword: password, keyPassword: password };
      assert.throws(() => verifyBundle(unsigned, signing), /jarsigner failed/);
      signBundle(unsigned, signed, signing);
      assert(fs.existsSync(signed));
      run(javaTool("jar"), ["--extract", "--file", signed, "META-INF/MANIFEST.MF"], { cwd: directory });
      const manifest = fs.readFileSync(path.join(directory, "META-INF/MANIFEST.MF"), "utf8");
      assert.match(manifest, /SHA-256-Digest:/);
      assert.doesNotMatch(manifest, /SHA1-Digest:/);
      assert.throws(() => verifyBundle(signed, { ...signing, alias: "wrong-alias" }), /jarsigner failed/);
      fs.writeFileSync(path.join(directory, "payload.txt"), "tampered fixture");
      run(javaTool("jar"), ["--update", "--file", signed, "-C", directory, "payload.txt"]);
      assert.throws(() => verifyBundle(signed, signing), /jarsigner failed/);
    } finally {
      fs.rmSync(directory, { recursive: true, force: true });
    }
  });
}

test("npm script references resolve to defined build commands", () => {
  const { scripts } = JSON.parse(fs.readFileSync(path.join(root, "package.json"), "utf8"));
  for (const [name, command] of Object.entries(scripts)) {
    for (const [, target] of command.matchAll(/\bnpm run ([\w:-]+)/g)) {
      assert(Object.hasOwn(scripts, target), `${name} references missing script ${target}`);
    }
  }
});

test("iOS preparation stops before syncing or writing assets if CocoaPods is missing", () => {
  const calls = [], errors = [];
  const sandbox = {
    __dirname,
    process: {
      argv: ["node", "mobile.js", "ios", "staging", "prepare"],
      execPath: process.execPath,
      exit(code) { throw { exit: code }; },
    },
    console: { log() {}, error(message) { errors.push(message); } },
    require(name) {
      if (name === "node:child_process") return { spawnSync(command, args) {
        calls.push({ command, args });
        return { status: null, error: new Error("ENOENT") };
      } };
      if (name === "node:fs") return new Proxy({}, { get() { throw new Error("Unexpected filesystem access"); } });
      return require(name);
    },
  };
  assert.throws(() => vm.runInNewContext(fs.readFileSync(path.join(__dirname, "mobile.js"), "utf8"), sandbox), (error) => error.exit === 1);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].command, "pod");
  assert.match(errors.join("\n"), /CocoaPods is required/);
});

test("legacy APK signing resolves a relative keystore path from the repository root", () => {
  const calls = [];
  const entryModule = { exports: {} };
  function entryRequire(name) {
    if (name === "dotenv") return { config() {} };
    if (name === "node:child_process") return { spawnSync(command, args, options) {
      calls.push({ command, args, options });
      return { status: 0 };
    } };
    return require(name);
  }
  entryRequire.main = entryModule;
  vm.runInNewContext(fs.readFileSync(path.join(__dirname, "build-android.js"), "utf8"), {
    __dirname,
    module: entryModule,
    require: entryRequire,
    process: {
      argv: ["node", "build-android.js", "--type=APK"],
      env: {
        ANDROID_KEYSTORE_PATH: "test keys/upload.keystore",
        ANDROID_KEYSTORE_ALIAS: "test-only-alias",
        ANDROID_KEYSTORE_PASS: "test-only-password",
        ANDROID_KEYSTORE_ALIAS_PASS: "test-only-password",
      },
    },
    console: { log() {}, error(message) { throw new Error(message); } },
  });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].command, "npx");
  assert.equal(calls[0].options.cwd, root);
  assert(calls[0].args.includes("--androidreleasetype=APK"));
  assert(calls[0].args.includes(`--keystorepath=${path.join(root, "test keys/upload.keystore")}`));
});

for (const environment of ["production", "staging"]) {
  test(`the ${environment} iOS offline page retries that app's own website`, () => {
    const directory = fs.mkdtempSync(path.join(os.tmpdir(), "offline-page-"));
    try {
      const result = spawnSync("python3", ["scripts/configure-ios-build.py", environment, "capacitor.config.json", directory], {
        cwd: path.resolve(__dirname, ".."),
        encoding: "utf8",
      });
      assert.equal(result.status, 0, result.stderr);
      const config = JSON.parse(fs.readFileSync(path.join(directory, "capacitor.config.json"), "utf8"));
      const page = fs.readFileSync(path.join(directory, "public/offline.html"), "utf8");
      assert.ok(page.includes(`var home = "${config.server.url}/";`));
    } finally {
      fs.rmSync(directory, { recursive: true, force: true });
    }
  });
}
