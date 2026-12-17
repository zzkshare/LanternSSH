"""Exercise the real WKWebView and a loopback site with strict HTTP checks."""

import http.server
import json
import re
import subprocess
import sys
import threading

HOST = "127.0.0.1:1688"
ORIGIN = "http://" + HOST
PAGE = b"""<!doctype html><meta name="referrer" content="no-referrer">
<title>LanternLocal</title>
<script>
window.check = (async () => {
  const options = Object.freeze({
    method: "POST", mode: "same-origin", credentials: "omit", redirect: "error",
    referrerPolicy: "no-referrer", headers: {"Content-Type": "application/json"},
    body: JSON.stringify({ua: navigator.userAgent})
  });
  const state = await fetch("/state", options);
  if (!state.ok) return "state failed: " + state.status;
  const other = await fetch("/other", {...options, redirect: "follow"});
  if (!other.ok) return "unrelated request changed";
  try {
    await fetch("http://127.0.0.1:1689/state", options);
    return "cross-origin request unexpectedly succeeded";
  } catch (error) {
    if (!(error instanceof TypeError)) throw error;
  }
  return document.title;
})();
</script>"""


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        ua = self.headers.get("User-Agent", "")
        if self.headers.get("Host") != HOST or self.path != "/private?test=hidden":
            self.send_error(403)
            return
        if self.server.chrome:
            if not re.search(r"\(iPhone; CPU iPhone OS .+ CriOS/\d+\.\d+\.\d+\.\d+ Mobile/15E148 Safari/604\.1$", ua):
                self.send_error(400, "Unexpected Chrome UA")
                return
        elif "AppleWebKit/" not in ua or "CriOS/" in ua:
            self.send_error(400, "Expected native WebKit UA")
            return
        self.server.user_agent = ua
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Referrer-Policy", "no-referrer")
        self.send_header("Content-Length", str(len(PAGE)))
        self.end_headers()
        self.wfile.write(PAGE)

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        if (self.headers.get("Host") != HOST or self.headers.get_content_type() != "application/json"
                or body != {"ua": self.server.user_agent} or self.headers.get("User-Agent") != self.server.user_agent):
            self.send_error(400, "Inconsistent Host, body or browser identity")
            return
        referrer = self.headers.get("Referer")
        if self.path == "/state" and self.server.chrome:
            if self.headers.get("Origin") != ORIGIN or referrer not in (None, ORIGIN + "/"):
                self.send_error(403, "Expected same origin without page path or query")
                return
        elif referrer is not None:
            self.send_error(400, "Expected no referrer")
            return
        self.send_response(204)
        self.end_headers()


if __name__ == "__main__":
    with http.server.ThreadingHTTPServer(("127.0.0.1", 1688), Handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            for enabled in (False, True):
                server.chrome = enabled
                args = [sys.argv[1]] + (["--chrome"] if enabled else [])
                subprocess.run(args, check=True, timeout=40)
        finally:
            server.shutdown()
            thread.join()
