#!/usr/bin/env python3
"""解析打卡 token（JWT）的有效期，判断"人工换一次能撑多久"。

用法:
    python tools/token_info.py                 # 从 .checkin-device.json / config 里找
    python tools/token_info.py <token>
    CHECKIN_TOKEN=... python tools/token_info.py
"""
import base64
import json
import os
import sys
from datetime import datetime, timezone


def b64url(seg: str) -> bytes:
    seg += "=" * (-len(seg) % 4)
    return base64.urlsafe_b64decode(seg)


def decode(token: str) -> dict:
    parts = token.strip().split(".")
    if len(parts) < 2:
        raise SystemExit("不是 JWT：段数 < 2")
    payload = json.loads(b64url(parts[1]))
    ui = payload.get("user_info")
    if isinstance(ui, str):
        try:
            ui = json.loads(ui)
        except json.JSONDecodeError:
            ui = None
    return {"payload": payload, "user_info": ui if isinstance(ui, dict) else {}}


def human(ts: float) -> str:
    if ts <= 0:
        return "无"
    return datetime.fromtimestamp(ts, tz=timezone.utc).astimezone().strftime("%Y-%m-%d %H:%M:%S %Z")


def main() -> int:
    token = sys.argv[1] if len(sys.argv) > 1 else os.environ.get("CHECKIN_TOKEN", "")
    if not token:
        for path in (".checkin-device.json", "checkin_config.json", os.path.expanduser("~/.checkin-config.json")):
            if not os.path.exists(path):
                continue
            try:
                data = json.load(open(path, encoding="utf-8"))
            except (OSError, json.JSONDecodeError):
                continue
            token = data.get("token") or ""
            if token:
                print(f"[i] 从 {path} 读到 token")
                break

    if not token:
        print("没有 token：传参数或用 CHECKIN_TOKEN 环境变量", file=sys.stderr)
        return 2

    info = decode(token)
    p = info["payload"]
    exp = float(p.get("exp") or 0)
    iat = float(p.get("iat") or 0)
    now = datetime.now(timezone.utc).timestamp()
    print(f"签发: {human(iat)}")
    print(f"到期: {human(exp)}")
    if exp > 0:
        left = exp - now
        print(f"剩余: {left/3600:.1f} 小时（{left/86400:.1f} 天）" if left > 0 else "状态: 已过期")
    else:
        print("状态: 无 exp 字段（服务端不设过期，需实测）")
    if info["user_info"].get("userToken"):
        print("user_token: 存在（这就是 API 请求体的 DES 密钥，不要外传）")
    for k in ("sub", "iss", "aud"):
        if k in p:
            print(f"{k}: {p[k]}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
