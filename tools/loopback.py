"""Local-only SSH fixture for two initial mappings and a third linked service."""

import hmac
import json
import secrets
import socket
import threading
from contextlib import ExitStack
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import paramiko


HOST = "127.0.0.1"
USER = "demo"


def start(target, *args):
    threading.Thread(target=target, args=args, daemon=True).start()


class Page(BaseHTTPRequestHandler):
    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path in ("/favicon.ico", "/logo.svg"):
            self.send_response(204)
            self.end_headers()
            return
        if path not in ("/", "/detail"):
            self.send_error(404)
            return
        link, label = ("detail", "打开详情") if path == "/" else ("./", "返回首页")
        title = self.server.title
        extra = ""
        if title == "Service A" and path == "/":
            target = f"http://{HOST}:{self.server.extra_port}/?from=service-a#intro"
            extra = f'<a id="add-port" href="{target}">打开 Service C</a>'
        if title == "Service B" and path == "/detail":
            extra = f'<img alt="标志" src="http://{HOST}:{self.server.extra_port}/logo.svg">'
        if title == "Service C" and path == "/detail":
            title = "Service C Detail"
        body = f"""<!doctype html>
<html lang="zh-CN"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{title}</title>
<style>body{{background:#f4f6fb;color:#172a45;margin:12% 8%;font:18px sans-serif}}
a{{color:#17615b;display:block;padding:14px 0}}small{{letter-spacing:.12em}}</style>
<small>本机测试 · {self.server.server_port}</small>
<h1>{title}</h1>
<p>{"首页" if path == "/" else "详情页"}已加载。</p>
<a id="detail-link" href="{link}">{label}</a>{extra}</html>""".encode()
        self.send_response(200)
        self.send_header("Content-Type", "text/html; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class DemoAuth(paramiko.ServerInterface):
    """Paramiko denies session, shell, exec and remote forwards by default."""

    def __init__(self, password, allowed):
        self.password = password
        self.allowed = allowed
        self.pending = {}

    def get_allowed_auths(self, username):
        return "password"

    def check_auth_password(self, username, password):
        if username == USER and hmac.compare_digest(password.encode(), self.password.encode()):
            return paramiko.AUTH_SUCCESSFUL
        return paramiko.AUTH_FAILED

    def check_channel_direct_tcpip_request(self, chanid, origin, destination):
        if destination not in self.allowed:
            return paramiko.OPEN_FAILED_ADMINISTRATIVELY_PROHIBITED
        self.pending[chanid] = destination
        return paramiko.OPEN_SUCCEEDED


def copy_bytes(source, sink):
    try:
        while data := source.recv(16384):
            sink.sendall(data)
    except (OSError, EOFError, paramiko.SSHException):
        pass  # A closed browser tab can end either stream.


def serve_page(channel, address):
    with channel, socket.create_connection(address, timeout=15) as page:
        start(copy_bytes, channel, page)
        copy_bytes(page, channel)  # HTTP/1.0 closes after each response.


def serve_client(client, key, password, allowed):
    auth = DemoAuth(password, allowed)
    try:
        with client, paramiko.Transport(client) as ssh:
            ssh.add_server_key(key)
            ssh.start_server(server=auth)
            while ssh.is_active():
                channel = ssh.accept(timeout=1)
                if channel is not None:
                    start(serve_page, channel, auth.pending.pop(channel.get_id()))
    except (OSError, EOFError, paramiko.SSHException):
        pass  # The app may disconnect immediately after reading the fingerprint.


def main():
    key = paramiko.ECDSAKey.generate()
    password = secrets.token_hex(6)
    with ExitStack() as resources:
        pages = []
        for title in ("Service A", "Service B", "Service C"):
            page = resources.enter_context(ThreadingHTTPServer((HOST, 0), Page))
            page.title = title
            pages.append(page)
        pages[0].extra_port = pages[2].server_port
        pages[1].extra_port = pages[2].server_port
        allowed = frozenset(page.server_address for page in pages)
        for page in pages:
            start(page.serve_forever)
            resources.callback(page.shutdown)

        listener = resources.enter_context(socket.create_server((HOST, 0)))
        print(json.dumps({
            "host": HOST, "port": listener.getsockname()[1], "username": USER,
            "password": password, "fingerprint": key.fingerprint,
            "http1": pages[0].server_port, "http2": pages[1].server_port,
            "http3": pages[2].server_port,
        }), flush=True)
        listener.settimeout(0.5)  # Keep Ctrl+C responsive on Windows.
        while True:
            try:
                client, _ = listener.accept()
            except socket.timeout:
                continue
            start(serve_client, client, key, password, allowed)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
