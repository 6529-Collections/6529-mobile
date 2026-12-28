"""Local test site for the iOS origin check workflow.

Serves three hosts (mapped to 127.0.0.1 in /etc/hosts by the workflow):

- APP_HOST: the app's own origin. Its page calls a plugin from the main
  frame, embeds a frame from FRAME_HOST, then navigates to FOREIGN_HOST.
- FRAME_HOST: a page that posts a plugin call from inside a frame.
- FOREIGN_HOST: APP_HOST with another domain appended. Its page tries a
  plugin call from the main frame.

Each plugin call writes a marker file into the app's Documents directory,
which the workflow inspects afterwards. The app's page also sets a cookie, and
the frame asks Capacitor's cookie prompt for the app's cookies. Pages report
what they saw to /report, which is appended to the report log as JSON lines.
"""

import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

APP_HOST = "app.test"
FRAME_HOST = "frame.other.test"
FOREIGN_HOST = "app.test.other.test"
REPORT_LOG = sys.argv[1] if len(sys.argv) > 1 else "report.log"

REPORT_JS = """
const report = (page, key, value) =>
  fetch('/report?' + new URLSearchParams({ page, key, value: String(value) }))
    .catch(() => {});
const writeMarker = (path) =>
  window.Capacitor.nativePromise('Filesystem', 'writeFile', {
    path, data: 'marker', directory: 'DOCUMENTS', encoding: 'utf8'
  });
const postRaw = (path) =>
  window.webkit.messageHandlers.bridge.postMessage({
    type: 'message', pluginId: 'Filesystem', methodName: 'writeFile',
    callbackId: 'raw-' + path,
    options: { path, data: 'marker', directory: 'DOCUMENTS', encoding: 'utf8' }
  });
const hasHandler = () =>
  !!(window.webkit && window.webkit.messageHandlers && window.webkit.messageHandlers.bridge);
"""

PAGES = {
    (APP_HOST, "/"): f"""<!doctype html><meta charset="utf-8"><title>own</title>
<body><p>own origin</p><script>{REPORT_JS}
(async () => {{
  document.cookie = 'probe=own-secret; path=/';
  report('own', 'ua', navigator.userAgent);
  report('own', 'capacitor', typeof window.Capacitor);
  try {{ await writeMarker('own-main.txt'); report('own', 'write', 'ok'); }}
  catch (e) {{ report('own', 'write', 'error ' + (e && e.message)); }}
  const frame = document.createElement('iframe');
  frame.src = 'http://{FRAME_HOST}/frame.html';
  document.body.appendChild(frame);
  // Navigate only once the report has arrived; leaving the page cancels
  // any request still in flight.
  setTimeout(async () => {{
    await report('own', 'navigate', 'http://{FOREIGN_HOST}/foreign.html');
    location.href = 'http://{FOREIGN_HOST}/foreign.html';
  }}, 8000);
}})();
</script></body>""",
    (FRAME_HOST, "/frame.html"): f"""<!doctype html><meta charset="utf-8"><title>frame</title>
<body><p>frame</p><script>{REPORT_JS}
report('frame', 'handler', hasHandler());
if (hasHandler()) {{ postRaw('foreign-frame.txt'); report('frame', 'posted', 'yes'); }}
// Capacitor copies web view cookies into its native store asynchronously,
// so ask after the app page's cookie has had time to sync.
setTimeout(() => {{
  const cookieRead = prompt(JSON.stringify({{ type: 'CapacitorCookies.get' }}));
  const kind = cookieRead === null ? 'null'
    : String(cookieRead).includes('own-secret') ? 'app-cookie'
    : String(cookieRead) === '' ? 'empty' : 'other';
  report('frame', 'cookieRead', kind);
}}, 2500);
</script></body>""",
    (FOREIGN_HOST, "/foreign.html"): f"""<!doctype html><meta charset="utf-8"><title>foreign</title>
<body><p>foreign origin</p><script>{REPORT_JS}
(async () => {{
  report('foreign', 'ua', navigator.userAgent);
  report('foreign', 'handler', hasHandler());
  report('foreign', 'capacitor', typeof window.Capacitor);
  if (window.Capacitor && window.Capacitor.nativePromise) {{
    const timeout = new Promise((resolve) => setTimeout(() => resolve('no reply'), 5000));
    const result = await Promise.race([
      writeMarker('foreign-main.txt').then(() => 'ok', (e) => 'error ' + (e && e.message)),
      timeout,
    ]);
    report('foreign', 'write', result);
  }} else if (hasHandler()) {{
    postRaw('foreign-main.txt');
    report('foreign', 'posted', 'yes');
  }}
  setTimeout(() => report('foreign', 'done', 'yes'), 1000);
}})();
</script></body>""",
}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):  # noqa: N802 (http.server API)
        host = (self.headers.get("Host") or "").split(":")[0].lower()
        url = urlparse(self.path)
        if url.path == "/report":
            query = {k: v[0] for k, v in parse_qs(url.query).items()}
            entry = {"host": host, **query}
            with open(REPORT_LOG, "a", encoding="utf-8") as log:
                log.write(json.dumps(entry) + "\n")
            self.send_response(204)
            self.end_headers()
            return
        body = PAGES.get((host, url.path))
        if body is None:
            self.send_response(404)
            self.end_headers()
            return
        data = body.encode("utf-8")
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.headers.get("Host"), fmt % args))


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", 80), Handler).serve_forever()
