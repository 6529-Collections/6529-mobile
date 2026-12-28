/*
 * E2EE web view check: the page-side probe (CI only, never shipped).
 *
 * Injected into https://6529.io inside the app's web view as an ordinary
 * inline <script> element, so it runs as page code under the site's own
 * Content Security Policy. Every check runs later, in a setTimeout task, and
 * the eval control (eval must throw EvalError) proves that the CSP applies
 * to that task. Automation channels (WebDriver, DevTools Runtime.evaluate)
 * can skip the CSP eval check for code they run directly, which is why the
 * checks are not run from the channel itself.
 *
 * Usage, from the injecting side:
 *   <this file>; window.__e2eeProbe.start({ phase, label, token, wasmPath, wasmSha256 })
 *
 * Phases:
 *   first  - environment, eval control, WebAssembly, Web Locks,
 *            BroadcastChannel, WebCrypto Ed25519, and a throwaway IndexedDB
 *            database with a marker, a non-extractable AES-GCM key (like the
 *            E2EE state key) and a non-extractable Ed25519 key pair (like the
 *            signed-messages device key).
 *   second - after an app restart: reads the marker back, decrypts with the
 *            stored AES-GCM key, signs with the stored Ed25519 key, then
 *            deletes the database.
 *   watch  - location reports only (deep links).
 *
 * Records go to window.__e2eeProbe.records and, inside the iOS shell's CI
 * build, to the native "e2eeProbe" message handler.
 */
(function () {
  "use strict";
  if (window.__e2eeProbe) {
    return;
  }

  var DB_NAME = "e2ee-webview-check";
  var STORE = "kv";
  var CHECK_TIMEOUT_MS = 45000;
  // (module (func (export "f") (result i32) i32.const 42))
  var MINIMAL_WASM = new Uint8Array([
    0, 97, 115, 109, 1, 0, 0, 0, 1, 5, 1, 96, 0, 1, 127, 3, 2, 1, 0, 7, 5, 1,
    1, 102, 0, 0, 10, 6, 1, 4, 0, 65, 42, 11,
  ]);

  var records = [];
  var violations = [];
  var label = "";

  function nativeHandler() {
    var webkit = window.webkit;
    return webkit && webkit.messageHandlers && webkit.messageHandlers.e2eeProbe;
  }

  function emit(record) {
    record.label = label;
    record.t = Date.now();
    records.push(record);
    var handler = nativeHandler();
    if (handler) {
      try {
        handler.postMessage(JSON.stringify(record));
      } catch (error) {
        // The native side is optional; the records array is the source.
      }
    }
  }

  function describe(error) {
    if (error === null || error === undefined) {
      return String(error);
    }
    var name = error.name || "Error";
    var message = error.message !== undefined ? error.message : String(error);
    return name + ": " + message;
  }

  function withTimeout(promise, ms, what) {
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () {
        reject(new Error(what + " timed out after " + ms + " ms"));
      }, ms);
      promise.then(
        function (value) {
          clearTimeout(timer);
          resolve(value);
        },
        function (error) {
          clearTimeout(timer);
          reject(error);
        }
      );
    });
  }

  async function check(out, name, fn) {
    var started = Date.now();
    try {
      var detail = await withTimeout(Promise.resolve().then(fn), CHECK_TIMEOUT_MS, name);
      out[name] = { ok: true, detail: detail === undefined ? "" : String(detail), ms: Date.now() - started };
    } catch (error) {
      out[name] = { ok: false, detail: describe(error), ms: Date.now() - started };
    }
  }

  function skip(out, name, why) {
    out[name] = { ok: false, skipped: true, detail: why };
  }

  function hex(buffer) {
    return Array.prototype.map
      .call(new Uint8Array(buffer), function (b) {
        return (b < 16 ? "0" : "") + b.toString(16);
      })
      .join("");
  }

  function subtle() {
    var c = window.crypto;
    if (!c || !c.subtle) {
      throw new Error("crypto.subtle is unavailable");
    }
    return c.subtle;
  }

  // ---- IndexedDB helpers -------------------------------------------------

  function openDb(state) {
    return new Promise(function (resolve, reject) {
      var request = indexedDB.open(DB_NAME, 1);
      request.onupgradeneeded = function () {
        if (state) {
          state.created = true;
        }
        request.result.createObjectStore(STORE);
      };
      request.onsuccess = function () {
        resolve(request.result);
      };
      request.onerror = function () {
        reject(request.error || new Error("indexedDB.open failed"));
      };
      request.onblocked = function () {
        reject(new Error("indexedDB.open blocked"));
      };
    });
  }

  function put(db, key, value) {
    return new Promise(function (resolve, reject) {
      var tx;
      try {
        tx = db.transaction(STORE, "readwrite");
        tx.objectStore(STORE).put(value, key);
      } catch (error) {
        // DataCloneError is thrown synchronously by put().
        reject(error);
        return;
      }
      tx.oncomplete = function () {
        resolve();
      };
      tx.onerror = function () {
        reject(tx.error || new Error("transaction error"));
      };
      tx.onabort = function () {
        reject(tx.error || new Error("transaction aborted"));
      };
    });
  }

  function get(db, key) {
    return new Promise(function (resolve, reject) {
      var request;
      try {
        request = db.transaction(STORE, "readonly").objectStore(STORE).get(key);
      } catch (error) {
        reject(error);
        return;
      }
      request.onsuccess = function () {
        resolve(request.result);
      };
      request.onerror = function () {
        reject(request.error || new Error("get failed"));
      };
    });
  }

  function deleteDb() {
    return new Promise(function (resolve, reject) {
      var request = indexedDB.deleteDatabase(DB_NAME);
      var blocked = false;
      request.onsuccess = function () {
        resolve(blocked ? "deleted (was blocked first)" : "deleted");
      };
      request.onerror = function () {
        reject(request.error || new Error("deleteDatabase failed"));
      };
      request.onblocked = function () {
        blocked = true;
      };
    });
  }

  // ---- Checks --------------------------------------------------------------

  function evalControl() {
    var results = [];
    try {
      (0, eval)("1");
      results.push("eval ran");
    } catch (error) {
      results.push(error && error.name === "EvalError" ? "EvalError" : "eval threw " + describe(error));
    }
    try {
      new Function("return 1")();
      results.push("Function ran");
    } catch (error) {
      results.push(error && error.name === "EvalError" ? "EvalError" : "Function threw " + describe(error));
    }
    if (results[0] !== "EvalError" || results[1] !== "EvalError") {
      throw new Error("CSP eval block not observed in this task: " + results.join(", "));
    }
    return "eval and new Function both threw EvalError (script-src without 'unsafe-eval' is enforced)";
  }

  async function wasmMinimal() {
    var result = await WebAssembly.instantiate(MINIMAL_WASM);
    var value = result.instance.exports.f();
    if (value !== 42) {
      throw new Error("async instance returned " + value);
    }
    var syncValue = new WebAssembly.Instance(new WebAssembly.Module(MINIMAL_WASM)).exports.f();
    if (syncValue !== 42) {
      throw new Error("sync instance returned " + syncValue);
    }
    return "WebAssembly.instantiate and new WebAssembly.Module/Instance returned 42";
  }

  function stubImports(module) {
    var imports = {};
    var kinds = {};
    WebAssembly.Module.imports(module).forEach(function (entry) {
      imports[entry.module] = imports[entry.module] || {};
      kinds[entry.kind] = (kinds[entry.kind] || 0) + 1;
      if (entry.kind === "function") {
        imports[entry.module][entry.name] = function () {
          throw new Error("probe stub " + entry.name);
        };
      } else if (entry.kind === "memory") {
        imports[entry.module][entry.name] = new WebAssembly.Memory({ initial: 32 });
      } else if (entry.kind === "table") {
        imports[entry.module][entry.name] = new WebAssembly.Table({ initial: 0, element: "anyfunc" });
      } else if (entry.kind === "global") {
        imports[entry.module][entry.name] = new WebAssembly.Global({ value: "i32", mutable: false }, 0);
      }
    });
    return { imports: imports, kinds: kinds };
  }

  async function wasmMls(config) {
    if (!config.wasmPath) {
      throw new Error("no OpenMLS module path was given");
    }
    var response = await fetch(config.wasmPath, { credentials: "same-origin" });
    if (!response.ok) {
      throw new Error("fetch " + config.wasmPath + " returned " + response.status);
    }
    var bytes = new Uint8Array(await response.arrayBuffer());
    var digest = hex(await subtle().digest("SHA-256", bytes));
    if (config.wasmSha256 && digest.indexOf(config.wasmSha256) !== 0) {
      throw new Error("SHA-256 " + digest + " does not match " + config.wasmSha256);
    }
    // The site's loader passes the verified bytes to wasm-bindgen's init,
    // which calls WebAssembly.instantiate(bytes, imports).
    var module = await WebAssembly.compile(bytes);
    var stub = stubImports(module);
    var fromBytes = await WebAssembly.instantiate(bytes, stub.imports);
    var instance = await WebAssembly.instantiate(module, stub.imports);
    var exportNames = WebAssembly.Module.exports(module).map(function (entry) {
      return entry.name;
    });
    var ran = "";
    // Run a little of the module's own code that needs no imports.
    var stackPointer = instance.exports.__wbindgen_add_to_stack_pointer;
    if (typeof stackPointer === "function") {
      try {
        var lowered = stackPointer(-16);
        stackPointer(16);
        ran = ", ran __wbindgen_add_to_stack_pointer (sp " + lowered + ")";
      } catch (error) {
        ran = ", __wbindgen_add_to_stack_pointer threw " + describe(error);
      }
    }
    var memory = instance.exports.memory;
    var memoryPages = memory && memory.buffer ? memory.buffer.byteLength / 65536 : "n/a";
    if (!fromBytes || !fromBytes.instance) {
      throw new Error("instantiate(bytes) returned no instance");
    }
    var kinds = Object.keys(stub.kinds)
      .map(function (kind) {
        return stub.kinds[kind] + " " + kind;
      })
      .join(", ");
    return (
      config.wasmPath +
      ": " +
      bytes.length +
      " bytes, SHA-256 " +
      digest.slice(0, 16) +
      "..., imports " +
      (kinds || "none") +
      ", " +
      exportNames.length +
      " exports, memory " +
      memoryPages +
      " pages" +
      ran
    );
  }

  async function webLocks() {
    var locks = navigator.locks;
    if (!locks || typeof locks.request !== "function") {
      throw new Error("navigator.locks is " + typeof locks);
    }
    var granted = await locks.request("e2ee-webview-check", { mode: "exclusive" }, function (lock) {
      return lock ? lock.name : null;
    });
    if (granted !== "e2ee-webview-check") {
      throw new Error("exclusive request got " + granted);
    }
    var release;
    var held = new Promise(function (resolve) {
      release = resolve;
    });
    var holder = locks.request("e2ee-webview-check-held", function () {
      return held;
    });
    var contended = await locks.request("e2ee-webview-check-held", { ifAvailable: true }, function (lock) {
      return lock === null ? "busy" : "granted";
    });
    release();
    await holder;
    if (contended !== "busy") {
      throw new Error("ifAvailable request on a held lock was " + contended);
    }
    return "exclusive request granted; ifAvailable on a held lock returned null";
  }

  function broadcastChannel() {
    return new Promise(function (resolve, reject) {
      if (typeof BroadcastChannel !== "function") {
        reject(new Error("typeof BroadcastChannel is " + typeof BroadcastChannel));
        return;
      }
      var sender = new BroadcastChannel("e2ee-webview-check");
      var receiver = new BroadcastChannel("e2ee-webview-check");
      var timer = setTimeout(function () {
        sender.close();
        receiver.close();
        reject(new Error("no message within 5 s"));
      }, 5000);
      receiver.onmessage = function (event) {
        clearTimeout(timer);
        sender.close();
        receiver.close();
        resolve("typeof function; message delivered (" + JSON.stringify(event.data) + ")");
      };
      sender.postMessage({ ping: 1 });
    });
  }

  var ED25519 = { name: "Ed25519" };
  var edPair = null;

  async function ed25519() {
    var pair = await subtle().generateKey(ED25519, false, ["sign", "verify"]);
    var data = new TextEncoder().encode("e2ee-webview-check");
    var signature = await subtle().sign(ED25519, pair.privateKey, data);
    var verified = await subtle().verify(ED25519, pair.publicKey, signature, data);
    if (!verified) {
      throw new Error("verify returned false");
    }
    var raw = await subtle().exportKey("raw", pair.publicKey);
    edPair = pair;
    return (
      "non-extractable key pair; " +
      signature.byteLength +
      "-byte signature verified; raw public key " +
      raw.byteLength +
      " bytes"
    );
  }

  async function signWith(pair) {
    var data = new TextEncoder().encode("e2ee-webview-check after restart");
    var signature = await subtle().sign(ED25519, pair.privateKey, data);
    var verified = await subtle().verify(ED25519, pair.publicKey, signature, data);
    if (!verified) {
      throw new Error("verify returned false");
    }
    return signature.byteLength;
  }

  async function environment(config) {
    var env = {
      origin: location.origin,
      href: location.href,
      pathname: location.pathname,
      userAgent: navigator.userAgent,
      secureContext: window.isSecureContext,
      crossOriginIsolated: window.crossOriginIsolated,
      capacitor: !!(window.Capacitor && window.Capacitor.isNativePlatform && window.Capacitor.isNativePlatform()),
      capacitorPlatform: window.Capacitor && window.Capacitor.getPlatform ? window.Capacitor.getPlatform() : null,
      webAssembly: typeof WebAssembly,
      indexedDB: typeof indexedDB,
      locks: typeof navigator.locks,
      broadcastChannel: typeof BroadcastChannel,
      eulaDialog: eulaDialogShown(),
      eulaCookie: /(?:^|; )eula-consent=/.test(document.cookie),
    };
    if (config.deepLink) {
      // The site's link handler reads the scope from new URL(link).hostname.
      try {
        var parsed = new URL(config.deepLink);
        env.deepLinkParse = { hostname: parsed.hostname, pathname: parsed.pathname };
      } catch (error) {
        env.deepLinkParse = { error: describe(error) };
      }
    }
    try {
      if (navigator.storage && navigator.storage.persisted) {
        env.storagePersisted = await navigator.storage.persisted();
      }
      if (navigator.storage && navigator.storage.estimate) {
        var estimate = await navigator.storage.estimate();
        env.storageQuotaMB = Math.round((estimate.quota || 0) / 1048576);
      }
    } catch (error) {
      env.storageError = describe(error);
    }
    return env;
  }

  // ---- Phases ---------------------------------------------------------------

  async function first(config, checks) {
    await check(checks, "evalControl", evalControl);
    await check(checks, "wasmMinimal", wasmMinimal);
    await check(checks, "wasmMls", function () {
      return wasmMls(config);
    });
    await check(checks, "webLocks", webLocks);
    await check(checks, "broadcastChannel", broadcastChannel);
    await check(checks, "ed25519", ed25519);

    var db = null;
    await check(checks, "indexedDB", async function () {
      await deleteDb();
      db = await openDb(null);
      await put(db, "marker", { token: config.token, at: Date.now() });
      var back = await get(db, "marker");
      if (!back || back.token !== config.token) {
        throw new Error("read back " + JSON.stringify(back));
      }
      return "database created; marker written and read back";
    });
    if (!db) {
      skip(checks, "cryptoKeyIndexedDB", "IndexedDB did not open");
      skip(checks, "ed25519IndexedDB", "IndexedDB did not open");
      return;
    }
    await check(checks, "cryptoKeyIndexedDB", async function () {
      var key = await subtle().generateKey({ name: "AES-GCM", length: 256 }, false, ["encrypt", "decrypt"]);
      var iv = crypto.getRandomValues(new Uint8Array(12));
      var plain = new TextEncoder().encode(config.token);
      var sealed = new Uint8Array(await subtle().encrypt({ name: "AES-GCM", iv: iv }, key, plain));
      await put(db, "aes", { key: key, iv: iv, sealed: sealed });
      var back = await get(db, "aes");
      if (!back || !back.key || back.key.type !== "secret") {
        throw new Error("no CryptoKey read back");
      }
      var opened = await subtle().decrypt({ name: "AES-GCM", iv: back.iv }, back.key, back.sealed);
      if (new TextDecoder().decode(opened) !== config.token) {
        throw new Error("decrypted text does not match");
      }
      return "non-extractable AES-GCM key stored, read back and used to decrypt";
    });
    if (edPair) {
      await check(checks, "ed25519IndexedDB", async function () {
        await put(db, "ed25519", { keyPair: edPair });
        var back = await get(db, "ed25519");
        if (!back || !back.keyPair || !back.keyPair.privateKey) {
          throw new Error("no key pair read back");
        }
        var length = await signWith(back.keyPair);
        return "key pair stored, read back, signed (" + length + " bytes) and verified";
      });
    } else {
      skip(checks, "ed25519IndexedDB", "Ed25519 is unavailable");
    }
    // What the second phase should find after the restart.
    try {
      await put(db, "stored", {
        aes: checks.cryptoKeyIndexedDB.ok,
        ed25519: checks.ed25519IndexedDB.ok,
      });
    } catch (error) {
      checks.indexedDB = { ok: false, detail: "writing the summary record failed: " + describe(error) };
    }
    db.close();
  }

  async function second(config, checks) {
    var state = { created: false };
    var db = null;
    await check(checks, "idbPersisted", async function () {
      db = await openDb(state);
      if (state.created) {
        throw new Error("the database was gone after the restart");
      }
      var marker = await get(db, "marker");
      if (!marker || marker.token !== config.token) {
        throw new Error("marker after restart: " + JSON.stringify(marker));
      }
      return "marker read back after the restart";
    });
    var stored = null;
    if (db && !state.created) {
      try {
        stored = await get(db, "stored");
      } catch (error) {
        stored = null;
      }
    }
    if (db && !state.created) {
      if (stored && !stored.aes) {
        skip(checks, "cryptoKeyPersisted", "the key was not stored before the restart");
      } else await check(checks, "cryptoKeyPersisted", async function () {
        var record = await get(db, "aes");
        if (!record) {
          throw new Error("no AES-GCM record after the restart");
        }
        var opened = await subtle().decrypt({ name: "AES-GCM", iv: record.iv }, record.key, record.sealed);
        if (new TextDecoder().decode(opened) !== config.token) {
          throw new Error("decrypted text does not match");
        }
        return "stored AES-GCM key decrypted data sealed before the restart";
      });
      if (stored && !stored.ed25519) {
        skip(checks, "ed25519KeyPersisted", "no Ed25519 key pair was stored before the restart");
      } else await check(checks, "ed25519KeyPersisted", async function () {
        var record = await get(db, "ed25519");
        if (!record) {
          throw new Error("no Ed25519 record after the restart");
        }
        var length = await signWith(record.keyPair);
        return "stored key pair signed (" + length + " bytes) and verified after the restart";
      });
    } else {
      skip(checks, "cryptoKeyPersisted", "database missing after the restart");
      skip(checks, "ed25519KeyPersisted", "database missing after the restart");
    }
    if (db) {
      db.close();
    }
    await check(checks, "idbDeleted", async function () {
      var result = await deleteDb();
      if (typeof indexedDB.databases === "function") {
        var names = (await indexedDB.databases()).map(function (info) {
          return info.name;
        });
        if (names.indexOf(DB_NAME) !== -1) {
          throw new Error("still listed after delete");
        }
        return result + "; no longer listed";
      }
      return result;
    });
  }

  // The site's native iOS EULA gate renders only its dialog until the EULA
  // is accepted, so the site's app-link handler is not mounted meanwhile.
  function eulaDialogShown() {
    var dialogs = document.querySelectorAll('dialog[aria-modal="true"]');
    for (var i = 0; i < dialogs.length; i++) {
      if (/License Agreement/i.test(dialogs[i].textContent || "")) {
        return true;
      }
    }
    return false;
  }

  function reportLocation(force) {
    var pathname = location.pathname;
    if (force || pathname !== reportLocation.last || Date.now() - reportLocation.at > 10000) {
      reportLocation.last = pathname;
      reportLocation.at = Date.now();
      emit({
        kind: "location",
        pathname: pathname,
        href: location.href,
        readyState: document.readyState,
        eulaDialog: eulaDialogShown(),
      });
    }
  }

  // Records the app links the native App plugin delivers to this page
  // ("appUrlOpen"), whether or not the site's own handler is mounted.
  function listenForAppLinks() {
    var cap = window.Capacitor;
    if (!cap || !cap.isNativePlatform || !cap.isNativePlatform()) {
      return;
    }
    try {
      var app = (cap.Plugins && cap.Plugins.App) || (cap.registerPlugin && cap.registerPlugin("App"));
      if (!app || typeof app.addListener !== "function") {
        emit({ kind: "appUrlListener", ok: false, detail: "no App plugin proxy on the page" });
        return;
      }
      Promise.resolve(
        app.addListener("appUrlOpen", function (event) {
          emit({ kind: "appUrlOpen", url: event && event.url, pathname: location.pathname });
        })
      ).then(
        function () {
          emit({ kind: "appUrlListener", ok: true });
        },
        function (error) {
          emit({ kind: "appUrlListener", ok: false, detail: describe(error) });
        }
      );
    } catch (error) {
      emit({ kind: "appUrlListener", ok: false, detail: describe(error) });
    }
  }
  reportLocation.last = null;
  reportLocation.at = 0;

  async function run(config) {
    var resultKey = "e2ee-webview-check:result:" + config.phase + ":" + (config.token || "");
    var checks = {};
    var env = await environment(config);
    if (config.phase !== "first" && config.phase !== "second") {
      return;
    }
    // A phase that already finished in this tab (before a reload) is
    // reported again rather than run twice.
    try {
      var stored = sessionStorage.getItem(resultKey);
      if (stored) {
        var replay = JSON.parse(stored);
        replay.replayed = true;
        emit(replay);
        return;
      }
    } catch (error) {
      // No sessionStorage: run the phase.
    }
    var started = Date.now();
    if (config.phase === "first") {
      await first(config, checks);
    } else {
      await second(config, checks);
    }
    var record = {
      kind: "result",
      phase: config.phase,
      env: env,
      checks: checks,
      violations: violations.filter(function (entry) {
        return entry.t >= started;
      }),
      ms: Date.now() - started,
    };
    emit(record);
    try {
      sessionStorage.setItem(resultKey, JSON.stringify(record));
    } catch (error) {
      // Best effort.
    }
  }

  window.__e2eeProbe = {
    records: records,
    start: function (config) {
      label = config.label || config.phase;
      document.addEventListener("securitypolicyviolation", function (event) {
        violations.push({
          t: Date.now(),
          directive: event.effectiveDirective || event.violatedDirective,
          blocked: String(event.blockedURI || "").slice(0, 120),
          sample: String(event.sample || "").slice(0, 80),
        });
      });
      emit({ kind: "started", phase: config.phase, href: location.href, userAgent: navigator.userAgent });
      listenForAppLinks();
      reportLocation(true);
      setInterval(function () {
        reportLocation(false);
      }, 1000);
      // A later task, so the checks run as ordinary page code.
      setTimeout(function () {
        run(config).catch(function (error) {
          emit({ kind: "error", phase: config.phase, detail: describe(error) });
        });
      }, config.delayMs || 0);
    },
  };
})();
