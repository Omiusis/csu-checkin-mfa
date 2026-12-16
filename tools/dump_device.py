#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""从本机浏览器导出"已信任设备"状态，供 GitHub Actions / 命令行复用。

思路：用 ``--remote-debugging-port`` 起一个干净的浏览器实例，你在里面手动登录
``ca.csu.edu.cn`` 并完成一次短信二次认证，然后本脚本通过 Chrome DevTools Protocol
把该站点的 cookie（含 HttpOnly 的 CASTGC / MULTIFACTOR_BROWSER_FINGERPRINT）和
User-Agent 一起导出成 JSON。把这段 JSON 填进仓库 Secret ``CHECKIN_COOKIE_STATE``
即可让 Actions 复用这台"已信任设备"。

用法::

    python tools/dump_device.py                # 自动找 Edge / Chrome
    python tools/dump_device.py --browser chrome
    python tools/dump_device.py --out .checkin-device.json

脚本只用标准库，无需安装第三方包。
"""

import argparse
import base64
import json
import os
import secrets
import socket
import struct
import subprocess
import sys
import tempfile
import time
import urllib.request

CSU_DOMAINS = ("csu.edu.cn",)
LOGIN_URL = "https://ca.csu.edu.cn/authserver/login"

EDGE_PATHS = [
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
]
CHROME_PATHS = [
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
    os.path.expandvars(r"%LOCALAPPDATA%\Google\Chrome\Application\chrome.exe"),
]


# --------------------------------------------------------------------------
# 极简 WebSocket 客户端（CDP 只需要它）
# --------------------------------------------------------------------------

class WebSocket:
    def __init__(self, url, timeout=15):
        assert url.startswith("ws://"), url
        rest = url[len("ws://"):]
        host_port, _, path = rest.partition("/")
        host, _, port = host_port.partition(":")
        self.sock = socket.create_connection((host, int(port or 80)), timeout=timeout)
        key = base64.b64encode(secrets.token_bytes(16)).decode()
        handshake = (
            f"GET /{path} HTTP/1.1\r\nHost: {host_port}\r\nUpgrade: websocket\r\n"
            f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        )
        self.sock.sendall(handshake.encode())
        buf = b""
        while b"\r\n\r\n" not in buf:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise RuntimeError("WebSocket 握手失败")
            buf += chunk
        if b"101" not in buf.split(b"\r\n")[0]:
            raise RuntimeError("WebSocket 握手被拒绝：" + buf.split(b"\r\n")[0].decode("latin1"))

    def send(self, text):
        data = text.encode()
        header = bytearray([0x81])
        length = len(data)
        if length < 126:
            header.append(0x80 | length)
        elif length < (1 << 16):
            header.append(0x80 | 126)
            header += struct.pack(">H", length)
        else:
            header.append(0x80 | 127)
            header += struct.pack(">Q", length)
        mask = secrets.token_bytes(4)
        header += mask
        self.sock.sendall(bytes(header) + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def _recv_exact(self, n):
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("WebSocket 已关闭")
            buf += chunk
        return buf

    def recv(self):
        while True:
            first, second = self._recv_exact(2)
            opcode = first & 0x0F
            masked = second & 0x80
            length = second & 0x7F
            if length == 126:
                length = struct.unpack(">H", self._recv_exact(2))[0]
            elif length == 127:
                length = struct.unpack(">Q", self._recv_exact(8))[0]
            mask = self._recv_exact(4) if masked else None
            payload = self._recv_exact(length) if length else b""
            if mask:
                payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
            if opcode == 0x8:
                raise ConnectionError("WebSocket 被对端关闭")
            if opcode in (0x9, 0xA):
                continue
            return payload.decode("utf-8", "replace")

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


class CDP:
    def __init__(self, ws_url):
        self.ws = WebSocket(ws_url)
        self.next_id = 0

    def call(self, method, params=None, timeout=20):
        self.next_id += 1
        msg_id = self.next_id
        self.ws.send(json.dumps({"id": msg_id, "method": method, "params": params or {}}))
        deadline = time.time() + timeout
        while time.time() < deadline:
            raw = self.ws.recv()
            try:
                obj = json.loads(raw)
            except json.JSONDecodeError:
                continue
            if obj.get("id") == msg_id:
                if "error" in obj:
                    raise RuntimeError(f"{method} 失败：{obj['error']}")
                return obj.get("result", {})
        raise TimeoutError(f"{method} 超时")


# --------------------------------------------------------------------------
# 浏览器启动与探测
# --------------------------------------------------------------------------

def find_browser(name):
    if name == "edge":
        candidates = EDGE_PATHS
    elif name == "chrome":
        candidates = CHROME_PATHS
    else:
        candidates = CHROME_PATHS + EDGE_PATHS
    for path in candidates:
        if path and os.path.exists(path):
            return path
    return None


def wait_port(port, timeout=20):
    deadline = time.time() + timeout
    while time.time() < deadline:
        try:
            with urllib.request.urlopen(f"http://127.0.0.1:{port}/json/version", timeout=1) as resp:
                return json.loads(resp.read())
        except OSError:
            time.sleep(0.3)
    raise RuntimeError(f"浏览器调试端口 {port} 未就绪")


def dump(port, url, timeout=300):
    version = wait_port(port)
    print(f"[i] 已连接 {version.get('Browser')}")
    browser = CDP(version["webSocketDebuggerUrl"])
    target = browser.call("Target.createTarget", {"url": url})
    target_id = target["targetId"]
    pages = json.loads(urllib.request.urlopen(f"http://127.0.0.1:{port}/json/list", timeout=5).read())
    ws_url = next(p["webSocketDebuggerUrl"] for p in pages if p["id"] == target_id)
    page = CDP(ws_url)
    page.call("Runtime.enable")
    ua = page.call("Runtime.evaluate", {"expression": "navigator.userAgent", "returnByValue": True})
    user_agent = (ua.get("result") or {}).get("value") or ""

    print("[!] 请在刚打开的浏览器窗口里完成登录 + 短信二次认证（脚本会等你完成）")
    deadline = time.time() + timeout
    cookies = []
    while time.time() < deadline:
        cookies = browser.call("Network.getAllCookies").get("cookies", [])
        names = {c["name"].upper() for c in cookies if any(d in c.get("domain", "") for d in CSU_DOMAINS)}
        if any(n.startswith("CASTGC") for n in names):
            print("[i] 检测到 CASTGC，说明已经登录成功")
            break
        time.sleep(3)
    else:
        print("[!] 等待超时，仍未检测到 CAS 会话，导出当前 cookie 备用")

    keep = []
    for cookie in cookies:
        if not any(d in cookie.get("domain", "") for d in CSU_DOMAINS):
            continue
        keep.append({
            "name": cookie["name"],
            "value": cookie["value"],
            "domain": cookie["domain"],
            "path": cookie.get("path") or "/",
            "expires": cookie.get("expires"),
            "httpOnly": cookie.get("httpOnly", False),
        })
    page.call("Target.closeTarget", {"targetId": target_id})
    browser.close()
    return {
        "version": 1,
        "user_agent": user_agent,
        "fingerprint": next((c["value"] for c in keep if c["name"].upper() == "MULTIFACTOR_BROWSER_FINGERPRINT"), ""),
        "cookies": keep,
        "updated_at": int(time.time()),
    }


def main():
    parser = argparse.ArgumentParser(description="导出已信任设备状态（UA + cookie）")
    parser.add_argument("--browser", choices=["edge", "chrome", "auto"], default="auto")
    parser.add_argument("--port", type=int, default=9333)
    parser.add_argument("--url", default=LOGIN_URL)
    parser.add_argument("--out", default=os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), ".checkin-device.json"))
    parser.add_argument("--timeout", type=int, default=300, help="等待手动登录的秒数")
    parser.add_argument("--attach", action="store_true", help="连接已在运行的调试端口，而不新起浏览器")
    args = parser.parse_args()

    if not args.attach:
        exe = find_browser("" if args.browser == "auto" else args.browser)
        if not exe:
            print("❌ 没有找到 Edge 或 Chrome，请用 --browser 指定可执行文件路径")
            return 1
        profile = tempfile.mkdtemp(prefix="csu-checkin-profile-")
        print(f"[i] 启动 {exe}")
        subprocess.Popen([
            exe,
            f"--remote-debugging-port={args.port}",
            f"--user-data-dir={profile}",
            "--no-first-run",
            "--no-default-browser-check",
            "about:blank",
        ], close_fds=True)
        time.sleep(1.5)

    state = dump(args.port, args.url, args.timeout)
    with open(args.out, "w", encoding="utf-8") as file:
        json.dump(state, file, ensure_ascii=False, indent=2)
    compact = json.dumps(state, ensure_ascii=False, separators=(",", ":"))
    print(f"\n[i] 已写入 {args.out}")
    print(f"[i] 指纹 MULTIFACTOR_BROWSER_FINGERPRINT = {state['fingerprint'] or '(未取到)'}")
    print(f"[i] User-Agent = {state['user_agent']}")
    print(f"[i] cookie 数量 = {len(state['cookies'])}")
    print("\n把下面这一整行填进 GitHub Secret  CHECKIN_COOKIE_STATE （单引号内全部内容）：\n")
    print(compact)
    print("\n如果只想用指纹（更短）：")
    print(f"  CHECKIN_DEVICE_UA  = {state['user_agent']}")
    print(f"  CHECKIN_DEVICE_FP  = {state['fingerprint']}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
