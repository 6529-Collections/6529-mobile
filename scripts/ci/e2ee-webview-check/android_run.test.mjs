import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import test from "node:test";
import vm from "node:vm";

// Load the real link check without starting adb or the runner's CLI.
const source = readFileSync(new URL("./android_run.mjs", import.meta.url), "utf8");
const linkCheck = source.slice(source.indexOf("async function followLink("), source.indexOf("\nconst steps = {};"));
const deepLink = "mobile6529://navigate/messages/encrypted";

async function checkColdLink({ launchUrl, pathname = "/messages", reject = false }) {
  let closed = false;
  const page = vm.createContext({
    location: { pathname },
    window: {
      __e2eeProbe: { records: [] },
      Capacitor: {
        Plugins: {
          App: {
            getLaunchUrl: async () => {
              if (reject) throw new Error("native bridge unavailable");
              return launchUrl ? { url: launchUrl } : undefined;
            },
          },
        },
      },
    },
  });
  const context = vm.createContext({
    URL,
    DEEP_LINK: deepLink,
    currentPath: async () => pathname,
    waitFor: async (_name, _timeout, check) => check(),
    connectToSite: async () => ({
      cdp: {
        evaluate: async (expression) => vm.runInContext(expression, page),
        close: () => { closed = true; },
      },
    }),
  });
  const redirect = source.slice(source.indexOf("const inputPath ="), source.indexOf("const PROBE ="));
  vm.runInContext(redirect + linkCheck, context);
  const result = await context.followLink(100, true);
  assert.equal(closed, true, "release the DevTools connection on success or failure");
  return result;
}

test("a cold link needs native launch evidence as well as the destination page", async () => {
  for (const launchUrl of [undefined, "mobile6529://navigate/another-page"]) {
    assert.equal((await checkColdLink({ launchUrl })).ok, false);
  }
  assert.equal((await checkColdLink({ launchUrl: deepLink, pathname: "/" })).ok, false);
});

test("the legacy inbox link must reach the unified inbox exactly", async () => {
  for (const pathname of ["/messages/encrypted", "/messages/new", "/messages-other"]) {
    assert.equal((await checkColdLink({ launchUrl: deepLink, pathname })).ok, false);
  }
});

test("a genuine cold launch passes without a warm-link appUrlOpen event", async () => {
  const result = await checkColdLink({ launchUrl: deepLink });
  assert.equal(result.ok, true);
  assert.equal(result.launchUrl, deepLink);
  assert.equal(result.appUrlOpen.length, 0);
});

test("a native bridge failure cannot fall back to pathname-only success", async () => {
  assert.equal((await checkColdLink({ launchUrl: deepLink, reject: true })).ok, false);
});
