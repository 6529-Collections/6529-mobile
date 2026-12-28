"""Find the OpenMLS WebAssembly module that the live site loads.

Usage: find_wasm.py <site> <out.json>

The site's E2EE loader fetches a content-hashed /e2ee/mls-wasm-<hash>.wasm
and checks its SHA-256 against a manifest compiled into a lazily loaded
JavaScript chunk. This script walks the chunks reachable from
<site>/messages/encrypted until it finds that path (and the full SHA-256
when it is inlined next to it), then checks that the module is served.
Writes {"path", "sha256", "bytes", "chunk", "source"} to <out.json>. When
the walk finds nothing it falls back to $E2EE_WASM_PATH (if set), and the
probe then checks only the file name's hash prefix.
"""

import collections
import concurrent.futures
import hashlib
import json
import os
import re
import sys
import urllib.request

site, out_path = sys.argv[1].rstrip("/"), sys.argv[2]
CHUNK = re.compile(r"(?:/_next/)?static/chunks/[A-Za-z0-9_\-./~]+?\.js")
WASM = re.compile(r"/e2ee/mls-wasm-([0-9a-f]{8,64})\.wasm")
MAX_CHUNKS = 800
HEADERS = {"User-Agent": "6529-mobile-ci-e2ee-webview-check"}


def fetch(url, limit=None):
    request = urllib.request.Request(url, headers=HEADERS)
    with urllib.request.urlopen(request, timeout=30) as response:
        return response.read(limit) if limit else response.read()


def chunk_urls(text):
    for match in CHUNK.findall(text):
        yield match if match.startswith("/_next/") else "/_next/" + match


def walk():
    html = fetch(site + "/messages/encrypted").decode("utf-8", "replace")
    found = WASM.search(html)
    if found:
        return found, html, "page"
    seen = set()
    queue = collections.deque()
    for url in chunk_urls(html):
        if url not in seen:
            seen.add(url)
            queue.append(url)
    fetched = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=16) as pool:
        while queue and fetched < MAX_CHUNKS:
            batch = [queue.popleft() for _ in range(min(32, len(queue)))]
            fetched += len(batch)
            futures = {pool.submit(fetch, site + url): url for url in batch}
            for future in concurrent.futures.as_completed(futures):
                try:
                    text = future.result().decode("utf-8", "replace")
                except Exception as error:  # noqa: BLE001 (best effort walk)
                    print(f"skip {futures[future]}: {error}", file=sys.stderr)
                    continue
                found = WASM.search(text)
                if found:
                    return found, text, futures[future]
                for url in chunk_urls(text):
                    if url not in seen:
                        seen.add(url)
                        queue.append(url)
    print(f"walked {fetched} chunks without finding the module", file=sys.stderr)
    return None, None, None


result = {"path": None, "sha256": None, "bytes": None, "chunk": None, "source": None}
try:
    match, text, chunk = walk()
except Exception as error:  # noqa: BLE001
    print(f"walk failed: {error}", file=sys.stderr)
    match, text, chunk = None, None, None

if match:
    prefix = match.group(1)
    result.update(path=match.group(0), sha256=prefix, chunk=chunk, source="site bundle")
    full = re.search(r"\b(" + re.escape(prefix) + r"[0-9a-f]{%d})\b" % (64 - len(prefix)), text)
    if full:
        result["sha256"] = full.group(1)
elif os.environ.get("E2EE_WASM_PATH"):
    path = os.environ["E2EE_WASM_PATH"]
    name = WASM.search(path)
    result.update(path=path, sha256=name.group(1) if name else None, source="fallback input")

if result["path"]:
    try:
        body = fetch(site + result["path"])
        result["bytes"] = len(body)
        digest = hashlib.sha256(body).hexdigest()
        result["servedSha256"] = digest
        if result["sha256"] and not digest.startswith(result["sha256"]):
            print(f"warning: served module SHA-256 {digest} != {result['sha256']}", file=sys.stderr)
    except Exception as error:  # noqa: BLE001
        result["fetchError"] = str(error)

print(json.dumps(result, indent=2))
with open(out_path, "w", encoding="utf-8") as out:
    json.dump(result, out, indent=2)
sys.exit(0 if result["path"] else 1)
