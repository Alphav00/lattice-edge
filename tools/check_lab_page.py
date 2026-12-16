#!/usr/bin/env python3
"""Headless check for the lab page: it draws, it moves, it logs no errors.

The physics block check (tools/tesseract_lab_check.py) runs the page's physics in
Node. This one opens the real page in headless Chrome and checks the things only
a browser can show:

  1. the canvas is actually painted (pixels with alpha);
  2. the pixels change between two samples, so the page animates;
  3. the page reports a speed above zero;
  4. the page logs no console error and throws no exception.

Usage:
  python tools/check_lab_page.py                 # check docs/lab/hexcore-tesseract-testbed.html
  python tools/check_lab_page.py path/to.html    # check another page
"""
import base64
import json
import os
import pathlib
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
DEFAULT_PAGE = ROOT / "docs/lab/hexcore-tesseract-testbed.html"
CHROME_CANDIDATES = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
    "/usr/bin/google-chrome",
    "/usr/bin/chromium",
    "/usr/bin/chromium-browser",
]

PROBE = """
(() => {
  const canvas = document.getElementById('hexCanvas');
  if (!canvas) return { error: 'no #hexCanvas on the page' };
  const ctx = canvas.getContext('2d');
  if (!ctx) return { error: 'no 2d context' };
  const data = ctx.getImageData(0, 0, canvas.width, canvas.height).data;
  let hash = 0, painted = 0;
  for (let i = 0; i < data.length; i += 4 * 97) {
    hash = (hash * 31 + data[i] + data[i + 1] * 3 + data[i + 2] * 7 + data[i + 3] * 11) >>> 0;
    if (data[i + 3] > 0) painted++;
  }
  const text = (id) => {
    const el = document.getElementById(id);
    return el ? (el.textContent || '').trim() : '';
  };
  return {
    hash, painted, width: canvas.width, height: canvas.height,
    speed: parseFloat(text('telSpeed') || '0') || 0,
    fps: text('fpsBadge'),
  };
})()
"""


def find_chrome():
    found = os.environ.get("CHROME_PATH")
    if found and pathlib.Path(found).is_file():
        return found
    for candidate in CHROME_CANDIDATES:
        if pathlib.Path(candidate).is_file():
            return candidate
    for name in ("google-chrome", "chromium", "chromium-browser"):
        path = shutil.which(name)
        if path:
            return path
    return None


class WebSocket:
    """A minimal RFC 6455 client: enough for the DevTools protocol."""

    def __init__(self, url, timeout=20.0):
        rest = url.split("://", 1)[1]
        hostport, _, path = rest.partition("/")
        host, _, port = hostport.partition(":")
        self.sock = socket.create_connection((host, int(port or 80)), timeout=timeout)
        self.sock.settimeout(timeout)
        key = base64.b64encode(os.urandom(16)).decode()
        request = (
            f"GET /{path} HTTP/1.1\r\nHost: {hostport}\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\n"
            f"Sec-WebSocket-Version: 13\r\n\r\n"
        )
        self.sock.sendall(request.encode())
        buffer = b""
        while b"\r\n\r\n" not in buffer:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise RuntimeError("the browser closed the connection during the handshake")
            buffer += chunk
        head, _, rest_bytes = buffer.partition(b"\r\n\r\n")
        if b" 101 " not in head.split(b"\r\n")[0]:
            raise RuntimeError("the browser refused the websocket: " + head.decode("utf-8", "replace")[:200])
        self.buffer = rest_bytes

    def _read(self, count):
        while len(self.buffer) < count:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise RuntimeError("the browser closed the connection")
            self.buffer += chunk
        out, self.buffer = self.buffer[:count], self.buffer[count:]
        return out

    def send(self, text):
        payload = text.encode("utf-8")
        header = bytearray([0x81])
        length = len(payload)
        if length < 126:
            header.append(0x80 | length)
        elif length < 65536:
            header.append(0x80 | 126)
            header += struct.pack(">H", length)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", length)
        mask = os.urandom(4)
        header += mask
        masked = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
        self.sock.sendall(bytes(header) + masked)

    def recv(self):
        """The next text message, skipping pings and joining fragments."""
        parts = []
        while True:
            first, second = self._read(2)
            opcode = first & 0x0F
            length = second & 0x7F
            if length == 126:
                length = struct.unpack(">H", self._read(2))[0]
            elif length == 127:
                length = struct.unpack(">Q", self._read(8))[0]
            masked = second & 0x80
            mask = self._read(4) if masked else None
            payload = self._read(length) if length else b""
            if mask:
                payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
            if opcode == 0x9:  # ping
                self.sock.sendall(b"\x8a\x80" + os.urandom(4))
                continue
            if opcode == 0x8:
                raise RuntimeError("the browser closed the websocket")
            if opcode in (0x1, 0x2, 0x0):
                parts.append(payload)
                if first & 0x80:
                    return b"".join(parts).decode("utf-8", "replace")

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


class Browser:
    """Headless Chrome driven over the DevTools protocol."""

    def __init__(self, chrome, page_url):
        self.profile = tempfile.mkdtemp(prefix="lab-page-check-")
        self.process = subprocess.Popen(
            [
                chrome,
                "--headless=new",
                "--disable-gpu",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-extensions",
                "--mute-audio",
                "--allow-file-access-from-files",
                "--window-size=1200,900",
                "--remote-debugging-port=0",
                f"--user-data-dir={self.profile}",
                "about:blank",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        self.port = self._port()
        self.ws = WebSocket(self._target())
        self.next_id = 0
        self.events = []
        for method in ("Runtime.enable", "Log.enable", "Page.enable"):
            self.call(method)

    def _port(self):
        marker = pathlib.Path(self.profile) / "DevToolsActivePort"
        deadline = time.time() + 30
        while time.time() < deadline:
            if marker.is_file():
                text = marker.read_text(encoding="utf-8").splitlines()
                if text and text[0].strip().isdigit():
                    return int(text[0].strip())
            time.sleep(0.2)
        raise RuntimeError("headless Chrome did not report a debugging port")

    def _target(self):
        deadline = time.time() + 30
        while time.time() < deadline:
            try:
                with urllib.request.urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=5) as response:
                    targets = json.load(response)
                for target in targets:
                    if target.get("type") == "page" and target.get("webSocketDebuggerUrl"):
                        return target["webSocketDebuggerUrl"]
            except Exception:
                pass
            time.sleep(0.25)
        raise RuntimeError("headless Chrome exposed no page target")

    def call(self, method, params=None, timeout=30):
        self.next_id += 1
        message_id = self.next_id
        self.ws.send(json.dumps({"id": message_id, "method": method, "params": params or {}}))
        deadline = time.time() + timeout
        while time.time() < deadline:
            message = json.loads(self.ws.recv())
            if message.get("id") == message_id:
                if "error" in message:
                    raise RuntimeError(f"{method} failed: {message['error']}")
                return message.get("result", {})
            self.events.append(message)
        raise RuntimeError(f"{method} timed out")

    def drain(self, seconds):
        """Collect events for a while, without blocking on any single one."""
        deadline = time.time() + seconds
        self.ws.sock.settimeout(0.3)
        while time.time() < deadline:
            try:
                self.events.append(json.loads(self.ws.recv()))
            except socket.timeout:
                continue
            except OSError:
                break
        self.ws.sock.settimeout(30)

    def evaluate(self, expression):
        result = self.call("Runtime.evaluate", {"expression": expression, "returnByValue": True})
        if result.get("exceptionDetails"):
            raise RuntimeError("the page threw: " + json.dumps(result["exceptionDetails"])[:400])
        return result.get("result", {}).get("value")

    def errors(self):
        """Console errors, uncaught exceptions and failed requests seen so far."""
        found = []
        for event in self.events:
            method = event.get("method")
            if method == "Runtime.consoleAPICalled" and event.get("params", {}).get("type") in ("error", "assert"):
                args = event["params"].get("args", [])
                text = " ".join(str(a.get("value", a.get("description", ""))) for a in args)
                found.append("console.error: " + text[:300])
            elif method == "Runtime.exceptionThrown":
                details = event["params"].get("exceptionDetails", {})
                found.append("uncaught: " + str(details.get("text", ""))[:300])
            elif method == "Log.entryAdded":
                entry = event["params"].get("entry", {})
                if entry.get("level") == "error":
                    found.append(f"log error: {entry.get('text', '')[:200]} ({entry.get('url', '')})")
        return found

    def close(self):
        try:
            self.ws.close()
        finally:
            self.process.terminate()
            try:
                self.process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                self.process.kill()
            shutil.rmtree(self.profile, ignore_errors=True)


def main():
    page = pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_PAGE
    if not page.is_file():
        print(f"FAIL  page: {page} is missing")
        return 1
    chrome = find_chrome()
    if not chrome:
        print("SKIP  page: no Chrome or Chromium found; set CHROME_PATH to check a page in a browser")
        return 0

    browser = None
    try:
        browser = Browser(chrome, page.resolve().as_uri())
        browser.call("Page.navigate", {"url": page.resolve().as_uri()})
        time.sleep(2.0)
        browser.drain(0.5)
        first = browser.evaluate(PROBE)
        time.sleep(0.8)
        second = browser.evaluate(PROBE)
        browser.drain(0.5)
    except Exception as error:  # noqa: BLE001 - the report is the message
        print(f"FAIL  page: {error}")
        if browser is not None:
            browser.close()
        return 1

    problems = []
    if first.get("error") or second.get("error"):
        problems.append(str(first.get("error") or second.get("error")))
    else:
        if first["painted"] == 0 and second["painted"] == 0:
            problems.append("the canvas never painted a pixel")
        if first["hash"] == second["hash"]:
            problems.append("the canvas pixels did not change between two samples")
        if second["speed"] <= 0:
            problems.append(f"the page reports no speed ({second['speed']})")
    problems.extend(browser.errors())

    print(
        f"page : {page.name} canvas {first.get('width')}x{first.get('height')} "
        f"painted {second.get('painted')} px, fps {second.get('fps') or '-'}"
    )
    if problems:
        print(f"FAIL  page: {len(problems)} problems")
        for problem in problems:
            print("  -", problem)
        browser.close()
        return 1
    print(
        f"PASS  page: it draws ({second['painted']} px), the pixels move, "
        f"speed {second['speed']:.2f}, and nothing was logged"
    )
    browser.close()
    return 0


if __name__ == "__main__":
    sys.exit(main())
