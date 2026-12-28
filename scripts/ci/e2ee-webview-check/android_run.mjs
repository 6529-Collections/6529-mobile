// Drive the E2EE web view check in an Android emulator.
//
// Usage: node android_run.mjs --apk app-debug.apk --probe probe.js
//          --wasm wasm.json --deep-link URL --site URL --out results.json
//          --artifacts DIR
//
// Installs the debug APK (Capacitor turns on WebView debugging for debuggable
// builds), then talks to the app's web view over the Chrome DevTools Protocol
// through `adb forward` to its webview_devtools_remote_<pid> socket. The
// probe is inserted as an ordinary inline <script> element, so its checks run
// as page code under the site's Content Security Policy; DevTools only reads
// the records back.
//
// 1. first launch: environment, eval control, WebAssembly, Web Locks,
//    BroadcastChannel, Ed25519, and a throwaway IndexedDB database;
// 2. am force-stop, relaunch: the database (and the keys in it) after the
//    restart, then delete it;
// 3. deep link while the app runs (am start -a VIEW -d ...);
// 4. am force-stop, then the deep link on a cold start.
//
// Writes a normalized results file for report.py. Needs Node 22 (WebSocket).

import { execFileSync } from "node:child_process";
import { randomBytes } from "node:crypto";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { parseArgs } from "node:util";

const { values: args } = parseArgs({
  options: {
    apk: { type: "string" },
    probe: { type: "string" },
    wasm: { type: "string" },
    "deep-link": { type: "string" },
    site: { type: "string" },
    out: { type: "string" },
    artifacts: { type: "string" },
    package: { type: "string", default: "com.core6529.app" },
    activity: { type: "string", default: ".MainActivity" },
    port: { type: "string", default: "9222" },
  },
});

const PACKAGE = args.package;
const PORT = Number(args.port);
const SITE = args.site.replace(/\/$/, "");
const DEEP_LINK = args["deep-link"];
// The site redirects the former encrypted inbox to the unified inbox.
const inputPath = new URL(DEEP_LINK).pathname;
const LINK_PATH = inputPath === "/messages/encrypted" ? "/messages" : inputPath;
const PROBE = readFileSync(args.probe, "utf8");
const WASM = JSON.parse(readFileSync(args.wasm, "utf8"));
const TOKEN = randomBytes(12).toString("hex");
mkdirSync(args.artifacts, { recursive: true });

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

function adb(...command) {
  return execFileSync("adb", command, {
    encoding: "utf8",
    timeout: 120_000,
    maxBuffer: 256 * 1024 * 1024,
  }).trim();
}

function adbQuiet(...command) {
  try {
    return adb(...command);
  } catch (error) {
    const output = `${error.stdout ?? ""} ${error.stderr ?? ""}`.trim();
    return `ERROR: ${error.message.split("\n")[0]} ${output}`.slice(0, 800);
  }
}

function screenshot(name) {
  try {
    const png = execFileSync("adb", ["exec-out", "screencap", "-p"], {
      timeout: 60_000,
      maxBuffer: 64 * 1024 * 1024,
    });
    writeFileSync(join(args.artifacts, name), png);
  } catch (error) {
    console.log(`screenshot ${name} failed: ${error.message}`);
  }
}

async function waitFor(what, timeoutMs, fn, intervalMs = 1000) {
  const deadline = Date.now() + timeoutMs;
  let last;
  while (Date.now() < deadline) {
    try {
      const value = await fn();
      if (value) {
        return value;
      }
    } catch (error) {
      last = error;
    }
    await sleep(intervalMs);
  }
  throw new Error(`${what}: timed out after ${timeoutMs} ms${last ? ` (${last.message})` : ""}`);
}

class Cdp {
  static async connect(url) {
    const cdp = new Cdp();
    cdp.ws = new WebSocket(url);
    cdp.nextId = 0;
    cdp.pending = new Map();
    await new Promise((resolve, reject) => {
      cdp.ws.onopen = resolve;
      cdp.ws.onerror = () => reject(new Error(`WebSocket error for ${url}`));
    });
    cdp.ws.onmessage = (event) => {
      const message = JSON.parse(event.data);
      const pending = cdp.pending.get(message.id);
      if (pending) {
        cdp.pending.delete(message.id);
        if (message.error) {
          pending.reject(new Error(`${message.error.message} (${message.error.code})`));
        } else {
          pending.resolve(message.result);
        }
      }
    };
    cdp.ws.onclose = () => {
      for (const pending of cdp.pending.values()) {
        pending.reject(new Error("DevTools connection closed"));
      }
      cdp.pending.clear();
      cdp.closed = true;
    };
    return cdp;
  }

  send(method, params = {}, timeoutMs = 60_000) {
    if (this.closed) {
      return Promise.reject(new Error("DevTools connection closed"));
    }
    const id = ++this.nextId;
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new Error(`${method} timed out`));
      }, timeoutMs);
      this.pending.set(id, {
        resolve: (value) => {
          clearTimeout(timer);
          resolve(value);
        },
        reject: (error) => {
          clearTimeout(timer);
          reject(error);
        },
      });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }

  async evaluate(expression) {
    const result = await this.send("Runtime.evaluate", {
      expression,
      returnByValue: true,
      awaitPromise: true,
    });
    if (result.exceptionDetails) {
      throw new Error(`evaluate failed: ${JSON.stringify(result.exceptionDetails).slice(0, 300)}`);
    }
    return result.result.value;
  }

  close() {
    try {
      this.ws.close();
    } catch {
      // Already closed.
    }
  }
}

function appPid() {
  const pid = adbQuiet("shell", "pidof", PACKAGE).split(/\s+/)[0];
  return /^\d+$/.test(pid) ? pid : null;
}

async function launchActivity() {
  // Right after boot, a fresh image can still refuse activity starts.
  for (let attempt = 1; attempt <= 5; attempt++) {
    const output = adbQuiet("shell", "am", "start", "-W", "-n", `${PACKAGE}/${args.activity}`);
    console.log(output);
    if (!output.startsWith("ERROR") && !/Error:/.test(output)) {
      return;
    }
    await sleep(10_000);
  }
}

function forceStop() {
  adbQuiet("shell", "am", "force-stop", PACKAGE);
}

/** Forwards the app's current web view DevTools socket; returns the pid. */
async function forwardDevTools() {
  const pid = await waitFor("app process", 60_000, () => appPid());
  const socket = `webview_devtools_remote_${pid}`;
  await waitFor(`${socket} socket`, 90_000, () =>
    adbQuiet("shell", "cat", "/proc/net/unix").includes(`@${socket}`)
  );
  adbQuiet("forward", "--remove", `tcp:${PORT}`);
  adb("forward", `tcp:${PORT}`, `localabstract:${socket}`);
  return pid;
}

async function targets() {
  const response = await fetch(`http://127.0.0.1:${PORT}/json/list`);
  return response.json();
}

/** Waits for the app's page on the site and connects to it. */
/**
 * Connects to the app's page once its own document is on the site. Each try
 * starts from a fresh target list: the target can report the site's URL
 * while its document is still the initial about:blank, and newer WebViews
 * may move the page to a new target (closing the connection) when it
 * navigates.
 */
async function connectToSite(timeoutMs = 180_000) {
  return waitFor("the site's document to load", timeoutMs, async () => {
    const list = await targets();
    const target = list.find((entry) => entry.type === "page" && String(entry.url).startsWith(SITE));
    if (!target) {
      return null;
    }
    const url = target.webSocketDebuggerUrl.replace(/ws:\/\/[^/]+/, `ws://127.0.0.1:${PORT}`);
    const cdp = await Cdp.connect(url);
    try {
      const state = await cdp.evaluate("[location.href, document.readyState].join(' ')");
      if (state.startsWith(SITE) && state.endsWith(" complete")) {
        return { cdp, target };
      }
    } catch {
      // Navigating or closed; try again.
    }
    cdp.close();
    return null;
  }, 2000);
}

function injector(config) {
  const page = `${PROBE}\n;window.__e2eeProbe.start(${JSON.stringify(config)});\n`;
  return `(() => {
    const script = document.createElement("script");
    script.textContent = ${JSON.stringify(page)};
    (document.head || document.documentElement).appendChild(script);
    script.remove();
    return !!window.__e2eeProbe;
  })()`;
}

/** The same insertion for documents loaded later (the site may reload). */
function newDocumentInjector(config) {
  return `(() => {
    if (location.origin !== ${JSON.stringify(SITE)}) return;
    const insert = () => ${injector(config)};
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", insert, { once: true });
    } else {
      insert();
    }
  })()`;
}

async function runPhase(phase) {
  const config = {
    phase,
    label: phase,
    token: TOKEN,
    wasmPath: WASM.path,
    wasmSha256: WASM.sha256,
    deepLink: DEEP_LINK,
    delayMs: 3000,
  };
  const deadline = Date.now() + 300_000;
  let session = null;
  let launch = null;
  let record = null;
  let lastError = null;
  while (!record && Date.now() < deadline) {
    try {
      if (!session || session.cdp.closed) {
        session = await connectToSite();
        launch ??= await session.cdp.evaluate("({ userAgent: navigator.userAgent, href: location.href })");
        // For this DevTools session, documents loaded later (the site may
        // reload) get the probe too; the probe reports a result it already
        // stored in this tab instead of running the phase twice.
        await session.cdp.send("Page.enable");
        await session.cdp.send("Page.addScriptToEvaluateOnNewDocument", {
          source: newDocumentInjector(config),
        });
      }
      const present = await session.cdp.evaluate(
        `location.origin === ${JSON.stringify(SITE)} && !!window.__e2eeProbe`
      );
      if (!present) {
        await session.cdp.evaluate(
          `location.origin === ${JSON.stringify(SITE)} && document.readyState !== "loading" && ${injector(config)}`
        );
      }
      const list = await session.cdp.evaluate(
        `window.__e2eeProbe ? JSON.stringify(window.__e2eeProbe.records.filter((r) => (r.kind === 'result' || r.kind === 'error') && r.phase === ${JSON.stringify(phase)})) : '[]'`
      );
      record = JSON.parse(list)[0] ?? null;
    } catch (error) {
      lastError = error;
    }
    if (!record) {
      await sleep(2000);
    }
  }
  session?.cdp.close();
  if (!record) {
    return {
      launch,
      result: { error: `no ${phase} result within 300 s${lastError ? ` (${lastError.message})` : ""}` },
    };
  }
  if (record.kind === "error") {
    return { launch, result: { error: record.detail } };
  }
  return {
    launch,
    result: { env: record.env, checks: record.checks, violations: record.violations },
  };
}

async function currentPath() {
  const list = await targets();
  const page = list.find((entry) => entry.type === "page" && String(entry.url).startsWith(SITE));
  return page ? new URL(page.url).pathname : null;
}

async function followLink(timeoutMs, coldStart = false) {
  const paths = [];
  const seen = await waitFor("deep link path", timeoutMs, async () => {
    const path = await currentPath();
    if (path && paths[paths.length - 1] !== path) {
      paths.push(path);
    }
    return path === LINK_PATH ? path : null;
  }).catch(() => null);
  let pathname = seen;
  let delivered = null;
  let launchUrl = null;
  let cdp;
  // Confirm from inside the page, not only from the target list, and read
  // the app links the probe (if this document has it) saw delivered.
  try {
    ({ cdp } = await connectToSite(30_000));
    pathname = await cdp.evaluate("location.pathname");
    const links = await cdp.evaluate(
      "window.__e2eeProbe ? JSON.stringify(window.__e2eeProbe.records.filter((r) => r.kind === 'appUrlOpen').map((r) => r.url)) : null"
    );
    delivered = links ? JSON.parse(links) : null;
    if (coldStart) {
      // Cold launches are retained by the native bridge. appUrlOpen is
      // emitted by onNewIntent for warm links, not by onCreate.
      launchUrl = await cdp.evaluate(`(async () => {
        const cap = window.Capacitor;
        const app = cap && ((cap.Plugins && cap.Plugins.App) ||
          (cap.registerPlugin && cap.registerPlugin("App")));
        if (!app || typeof app.getLaunchUrl !== "function") return null;
        const launch = await app.getLaunchUrl();
        return launch && launch.url || null;
      })()`);
    }
  } catch (error) {
    paths.push(`(page check failed: ${error.message})`);
  } finally {
    cdp?.close();
  }
  return {
    ok: Boolean(pathname === LINK_PATH && (!coldStart || launchUrl === DEEP_LINK)),
    pathname: pathname ?? paths[paths.length - 1] ?? null,
    paths,
    appUrlOpen: delivered,
    ...(coldStart ? { launchUrl } : {}),
  };
}

const steps = {};
const notes = [];
const device = {
  model: adbQuiet("shell", "getprop", "ro.product.model"),
  release: adbQuiet("shell", "getprop", "ro.build.version.release"),
  sdk: adbQuiet("shell", "getprop", "ro.build.version.sdk"),
};
const webviewLine =
  adbQuiet("shell", "dumpsys", "webviewupdate")
    .split("\n")
    .find((line) => line.includes("Current WebView package")) ?? "";
const webview = webviewLine.replace(/.*Current WebView package \(name, version\):\s*/, "").trim();

try {
  // The package service can still be restarting on a freshly booted image.
  for (let attempt = 1; ; attempt++) {
    const output = adbQuiet("install", "-r", "-g", args.apk);
    console.log(output);
    if (!output.startsWith("ERROR")) {
      break;
    }
    if (attempt === 5) {
      throw new Error(`install failed: ${output}`);
    }
    await sleep(15_000);
  }

  // 1. First launch.
  forceStop();
  await launchActivity();
  await forwardDevTools();
  const first = await runPhase("first");
  steps.launch = {
    ok: Boolean(first.launch && String(first.launch.href).startsWith(SITE)),
    userAgent: first.launch?.userAgent ?? null,
    href: first.launch?.href ?? null,
  };
  steps.first = first.result;
  screenshot("android-1-first-launch.png");

  // 2. Restart.
  forceStop();
  await sleep(2000);
  await launchActivity();
  await forwardDevTools();
  const second = await runPhase("second");
  steps.second = second.result;
  screenshot("android-2-after-restart.png");

  // 3. Deep link while the app runs (the website's appUrlOpen handler).
  console.log(adbQuiet("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", DEEP_LINK));
  steps.warmLink = await followLink(60_000);
  screenshot("android-3-link-while-running.png");

  // 4. Deep link on a cold start (the shell opens the linked page).
  forceStop();
  await sleep(2000);
  console.log(adbQuiet("shell", "am", "start", "-W", "-a", "android.intent.action.VIEW", "-d", DEEP_LINK));
  await forwardDevTools();
  steps.coldLink = await followLink(120_000, true);
  await sleep(3000);
  screenshot("android-4-link-cold-start.png");
} catch (error) {
  notes.push(`run stopped: ${error.message}`);
  console.error(error);
}

writeFileSync(
  join(args.artifacts, "logcat.txt"),
  adbQuiet("logcat", "-d", "-v", "time")
    .split("\n")
    .filter((line) => /Capacitor|chromium|AndroidRuntime|ActivityTaskManager/.test(line))
    .join("\n")
);

const result = {
  platform: "Android",
  runtime: `Android ${device.release} (API ${device.sdk})`,
  device: device.model,
  webview,
  site: SITE,
  deepLink: DEEP_LINK,
  wasm: WASM,
  steps,
  notes,
};
writeFileSync(args.out, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
