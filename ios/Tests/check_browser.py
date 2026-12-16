"""Run the native WebKit check against a disposable, Host-sensitive site."""

import http.server
import subprocess
import sys
import threading


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.headers.get("Host") != "127.0.0.1:1688":
            self.send_error(403)
            return
        body = b"<!doctype html><title>LanternLocal</title><p>local</p>"
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


if __name__ == "__main__":
    with http.server.ThreadingHTTPServer(("127.0.0.1", 1688), Handler) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            subprocess.run([sys.argv[1]], check=True, timeout=40)
        finally:
            server.shutdown()
            thread.join()
