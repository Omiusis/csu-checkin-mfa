"""中南大学 CAS 统一认证（二次认证 / 多因子感知版）。

这是对仓库原 ``auth.py`` 的**直接替换件**：公开接口 ``cas_login(username, password)``、
``LoginError``、``_token_expired``、``_jwt_user_token`` 等保持原样，``cli.py`` 与
``checkin.py`` 无需改动即可继续工作。新增能力：

1. **设备指纹注入**：把真实浏览器里已被信任的 ``MULTIFACTOR_BROWSER_FINGERPRINT``
   cookie 连同同一枚 User-Agent 一起带上，让服务端认为"还是那台设备"。
2. **会话（CASTGC）复用**：若本地状态文件里还有效的 CAS 会话票，直接静默换票，
   既不提交密码也不触发二次认证。
3. **二次认证可识别**：登录被多因子拦住时抛 ``MFARequired``（``LoginError`` 子类），
   消息里直接给出补救步骤，而不是原文那句含糊的"账号或密码错误"。

环境变量（全部可选，命令行参数优先）：

    CHECKIN_DEVICE_UA      完成二次认证那台设备的完整 User-Agent
    CHECKIN_DEVICE_FP      MULTIFACTOR_BROWSER_FINGERPRINT 的 cookie 值
    CHECKIN_DEVICE_FILE    设备状态文件路径（默认仓库根 .checkin-device.json）
    CHECKIN_COOKIE_STATE   cookie 状态 JSON（整段，用于 Actions Secret）
"""

import base64
import json
import os
import re
import string
import time
from urllib.parse import quote

import requests
import urllib3

from crypto_utils import _AES_CHARS, _random_string, encrypt_cas_password
from geocoding import MOBILE_UA

urllib3.disable_warnings(urllib3.exceptions.InsecureRequestWarning)

BASE_URL = "https://zhxg.csu.edu.cn/znzhxgpt"
CAS_LOGIN_URL = "https://ca.csu.edu.cn/authserver/login"
CAS_H5_SERVICE = "https://zhxg.csu.edu.cn/fdcwonsun/caslogin_h5.jsp"

#: 金智 IDS7 用来判断"是不是常用设备"的 cookie 名
MFA_COOKIE = "MULTIFACTOR_BROWSER_FINGERPRINT"
DEFAULT_DEVICE_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), ".checkin-device.json")


class LoginError(Exception):
    """登录过程中出现的错误。"""


class MFARequired(LoginError):
    """账号密码正确，但被学校二次认证（短信多因子）拦截。"""

    def __init__(self, message, login_url="", detail=""):
        super().__init__(message)
        self.login_url = login_url
        self.detail = detail


class CaptchaRequired(LoginError):
    """同一账号连续输错密码后，登录页改为要求图形验证码（"图形动态码"）。"""

    def __init__(self, message, detail=""):
        super().__init__(message)
        self.detail = detail


def _re_group(pattern, text, group=1):
    match = re.search(pattern, text, flags=re.S)
    return match.group(group) if match else None


# --------------------------------------------------------------------------
# 设备状态：UA + 指纹 + cookie 罐
# --------------------------------------------------------------------------

def _device_file(state_file=None):
    return os.environ.get("CHECKIN_DEVICE_FILE") or state_file or DEFAULT_DEVICE_FILE


def load_device_state(state_file=None):
    """读取本地设备状态；文件不存在或损坏时返回空字典。"""
    raw = os.environ.get("CHECKIN_COOKIE_STATE")
    if raw:
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            pass
    try:
        with open(_device_file(state_file), "r", encoding="utf-8") as file:
            state = json.load(file)
            return state if isinstance(state, dict) else {}
    except (OSError, json.JSONDecodeError):
        return {}


def save_device_state(state, state_file=None):
    """把设备状态写回本地文件；CI 里工作区只读/临时，失败不影响打卡。"""
    if str(os.environ.get("CI", "")).lower() == "true" and not os.environ.get("CHECKIN_DEVICE_FILE"):
        return False
    try:
        with open(_device_file(state_file), "w", encoding="utf-8") as file:
            json.dump(state, file, ensure_ascii=False, indent=2)
        return True
    except OSError:
        return False


def _dump_cookies(session):
    """导出与学校域名相关的 cookie，供下次运行复用。"""
    items = []
    for cookie in session.cookies:
        domain = cookie.domain or ""
        if not domain.endswith("csu.edu.cn"):
            continue
        items.append({
            "name": cookie.name,
            "value": cookie.value,
            "domain": cookie.domain,
            "path": cookie.path or "/",
            "expires": cookie.expires,
        })
    return items


def _load_cookies(session, cookies):
    for item in cookies or []:
        try:
            session.cookies.set(
                item["name"], item["value"],
                domain=item.get("domain"), path=item.get("path") or "/",
            )
        except (KeyError, TypeError):
            continue


def _fingerprint_of(session):
    for cookie in session.cookies:
        if cookie.name.upper() == MFA_COOKIE and "csu.edu.cn" in (cookie.domain or ""):
            return cookie.value
    return ""


def _has_castgc(cookies):
    return any(str(item.get("name", "")).upper().startswith("CASTGC") for item in cookies or [])


# --------------------------------------------------------------------------
# 响应判定
# --------------------------------------------------------------------------

_LOGIN_PAGE_MARK = "pwdEncryptSalt"
_MFA_MARKS = (
    "二次认证", "动态码", "dynamicCode", 'id="mfa', "短信验证码",
    "sendDynamicCode", "二次验证", "安全验证",
)


def _form_error(html):
    """从登录页里挖出学校的错误提示文本。"""
    for pattern in (
        r'id="formErrorTip"[^>]*>(.*?)</',
        r'class="auth_error[^"]*"[^>]*>(.*?)</',
        r'id="msg"[^>]*>(.*?)</',
    ):
        text = _re_group(pattern, html)
        if text:
            return re.sub(r"<[^>]+>", "", text).strip()
    return ""


_MFA_PATH_MARKS = ("mfa", "second", "dynamiccode", "twofactor", "sureauth", "checkcode")


def _classify(status, location, html):
    """把一次登录 POST 的结果归类为 ok / mfa / denied / unknown。

    实测（2026-11，ca.csu.edu.cn）：
      * 302/303 + ``Location`` 带 ``ticket=``  → 登录成功；
      * 401 + 重新渲染的登录页                 → 用户名或密码有误；
      * 200 + 不是登录页                       → 二次认证页（多因子挑战）；
      * 302 跳到 mfa/second/... 路径           → 同样是二次认证。
    """
    location = location or ""
    if status in (301, 302, 303, 307, 308):
        match = re.search(r"[?&]ticket=([^&]+)", location)
        if match:
            return "ok", match.group(1), ""
        if any(mark in location.lower() for mark in _MFA_PATH_MARKS):
            return "mfa", None, f"重定向到多因子页：{location}"
        return "denied", None, f"CAS 重定向到 {location or '(空)'} 但没有 ticket"
    if _LOGIN_PAGE_MARK in html:
        reason = _form_error(html)
        if "图形" in reason or "验证码错误" in reason:
            return "captcha", None, reason
        return "denied", None, reason or "登录页重新渲染，账号或密码不被接受"
    if status == 200:
        # 不是登录页、也没有 ticket：IDS7 的二次认证页走的就是这条分支
        marks = [mark for mark in _MFA_MARKS if mark in html]
        return "mfa", None, ("页面命中标记：" + "、".join(marks)) if marks else "非登录页响应"
    if status == 401:
        reason = _form_error(html)
        return "denied", None, reason or "HTTP 401，用户名或密码有误"
    return "unknown", None, f"HTTP {status}"


# --------------------------------------------------------------------------
# 主流程
# --------------------------------------------------------------------------

def _new_session(user_agent, cookies, fingerprint):
    session = requests.Session()
    session.verify = False
    session.headers.update({
        "User-Agent": user_agent,
        "Accept": "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
    })
    if fingerprint:
        session.cookies.set(MFA_COOKIE, fingerprint, domain="ca.csu.edu.cn", path="/")
    _load_cookies(session, cookies)
    return session


def cas_login(username, password, *, user_agent=None, fingerprint=None,
              cookies=None, state_file=None, allow_silent=True, remember_me=True,
              verbose=True):
    """完成 CAS 认证、换票和 login-other，返回 token、casual、姓名、学号。

    与服务器交互的四步与原实现一致，只是额外携带了"已信任设备"的身份信息，
    并且在遇到二次认证时给出明确的异常而不再谎报"账号或密码错误"。
    """
    log = print if verbose else (lambda *args, **kwargs: None)
    state = load_device_state(state_file)
    ua = (user_agent or os.environ.get("CHECKIN_DEVICE_UA") or state.get("user_agent") or MOBILE_UA).strip()
    fp = (fingerprint or os.environ.get("CHECKIN_DEVICE_FP") or state.get("fingerprint") or "").strip()
    jar = cookies if cookies is not None else state.get("cookies") or []

    session = _new_session(ua, jar, fp)
    login_url = CAS_LOGIN_URL + "?service=" + quote(CAS_H5_SERVICE, safe="")
    ticket = None

    # 0) 会话复用：CASTGC 仍有效时直接静默换票，连密码都不用提交
    if allow_silent and _has_castgc(jar):
        log("[登录 0/4] 检测到本地 CAS 会话，尝试静默换票 ...")
        try:
            response = session.get(login_url, allow_redirects=False, timeout=20)
        except requests.RequestException as exc:
            response = None
            log(f"  静默换票请求失败：{exc}")
        if response is not None:
            kind, silent_ticket, note = _classify(response.status_code, response.headers.get("Location", ""), response.text)
            if kind == "ok":
                ticket = silent_ticket
                log("  本地会话仍然有效，跳过账号密码登录。")
            else:
                log(f"  本地会话已失效（{note}），改走账号密码登录。")

    if ticket is None:
        log("[登录 1/4] 访问 CAS 登录页 ...")
        try:
            html = session.get(login_url, timeout=20).text
        except requests.RequestException as exc:
            raise LoginError(f"无法访问 CAS 登录页：{exc}")
        salt = _re_group(r'id="pwdEncryptSalt" value="([^"]*)"', html)
        execution = _re_group(r'name="execution" value="([^"]*)"', html)
        if not salt:
            raise LoginError("未在登录页解析到 pwdEncryptSalt（页面结构可能已变更）")
        if not execution:
            raise LoginError("未在登录页解析到 execution（页面结构可能已变更）")
        if fp:
            # 登录页的 common-header.js 会做同样的事：把指纹写给服务端
            session.cookies.set(MFA_COOKIE, fp, domain="ca.csu.edu.cn", path="/")

        log("[登录 2/4] 提交账号密码 ...")
        data = {
            "username": username,
            "password": encrypt_cas_password(password, salt),
            "captcha": "",
            "_eventId": "submit",
            "lt": "",
            "cllt": "userNameLogin",
            "dllt": "generalLogin",
            "execution": execution,
        }
        if remember_me:
            data["rememberMe"] = "true"
        try:
            response = session.post(login_url, data=data, allow_redirects=False, timeout=20)
        except requests.RequestException as exc:
            raise LoginError(f"提交 CAS 登录失败：{exc}")

        kind, ticket, note = _classify(
            response.status_code, response.headers.get("Location", ""), response.text
        )
        if kind == "mfa":
            raise MFARequired(
                "CAS 登录被二次认证（短信多因子）拦截：账号密码已通过，但该设备/会话未被信任。\n"
                "  处理办法（任选其一）：\n"
                "   1. 在本机浏览器手动登录一次 ca.csu.edu.cn 并完成短信验证，然后用\n"
                "      `python tools/dump_cookies.py` 导出设备状态，作为 CHECKIN_COOKIE_STATE 配置；\n"
                "   2. 只填 CHECKIN_DEVICE_FP + CHECKIN_DEVICE_UA（完成验证那台设备的指纹与 UA）；\n"
                "   3. 改用手机 App 完成一次认证，由手机本地保持会话。",
                login_url=login_url, detail=note,
            )
        if kind == "captcha":
            raise CaptchaRequired(
                "CAS 登录失败：该账号连续输错密码，登录页已改为要求图形验证码（图形动态码），"
                "密码正确也可能被拒。\n"
                "  处理办法：先在浏览器手动登录成功一次以清除计数，并核对 CHECKIN_PASSWORD；"
                "或在手机 App 内用 WebView 登录（可人工输入图形码）。",
                detail=note,
            )
        if kind != "ok":
            raise LoginError(f"CAS 登录失败：{note}")

    log("[登录 3/4] 换取 uid / lzc ...")
    try:
        response = session.get(CAS_H5_SERVICE + "?ticket=" + quote(ticket, safe=""), allow_redirects=True, timeout=20)
    except requests.RequestException as exc:
        raise LoginError(f"访问 caslogin_h5.jsp 失败：{exc}")
    uid = _re_group(r"var uid = '([^']+)'", response.text)
    lzc = _re_group(r"var lzc = '([^']+)'", response.text)
    if not uid or not lzc:
        raise LoginError("caslogin_h5.jsp 未返回 uid/lzc")

    log("[登录 4/4] 调用 login-other 获取 token ...")
    casual = _random_string(16, string.ascii_letters + string.digits)
    body = {
        "tyrzpt": "1", "channeld": "1",
        "yhzh": quote(quote(uid, safe=""), safe=""),
        "lzc": quote(quote(lzc, safe=""), safe=""),
        "caasual": casual,
    }
    headers = {
        "Content-Type": "application/json; charset=UTF-8", "AppCode": "znzhxgpt",
        "Origin": "https://zhxg.csu.edu.cn", "Referer": "https://zhxg.csu.edu.cn/znzhxgpt_h5/",
        "Accept": "*/*", "deviceType": "4",
    }
    try:
        response = session.post(BASE_URL + "/basesys/rbac-yh/login-other",
                                data=json.dumps(body, ensure_ascii=False), headers=headers, timeout=20)
    except requests.RequestException as exc:
        raise LoginError(f"login-other 请求失败：{exc}")
    result = response.json()
    if str(result.get("code")) != "200":
        raise LoginError(f"login-other 返回错误：{result.get('message')}")
    details = result.get("data") or {}
    token = details.get("token")
    if not token:
        raise LoginError("login-other 未返回 token")

    # 登录成功后把"这台设备"的身份存下来，下次直接复用
    learned = _fingerprint_of(session) or fp
    save_device_state({
        "version": 1,
        "user_agent": ua,
        "fingerprint": learned,
        "cookies": _dump_cookies(session),
        "updated_at": int(time.time()),
        "username": details.get("yhzh") or username,
    }, state_file)
    return token, _jwt_user_token(token) or casual, details.get("yhxm") or "", details.get("yhzh") or ""


def _jwt_user_token(token):
    """从 JWT payload 解析 user_info.userToken。"""
    try:
        payload = token.split(".")[1]
        payload += "=" * (-len(payload) % 4)
        obj = json.loads(base64.urlsafe_b64decode(payload).decode("utf-8"))
        user_info = obj.get("user_info")
        if isinstance(user_info, str):
            user_info = json.loads(user_info)
        return (user_info or {}).get("userToken")
    except Exception:
        return None


def _token_expired(token):
    """判断 JWT token 是否已过期。"""
    try:
        payload = token.split(".")[1]
        payload += "=" * (-len(payload) % 4)
        exp = json.loads(base64.urlsafe_b64decode(payload).decode("utf-8")).get("exp")
        return bool(exp) and exp < time.time()
    except Exception:
        return False


def token_expiry(token):
    """返回 token 的过期时间戳（秒），解析失败返回 None。"""
    try:
        payload = token.split(".")[1]
        payload += "=" * (-len(payload) % 4)
        return json.loads(base64.urlsafe_b64decode(payload).decode("utf-8")).get("exp")
    except Exception:
        return None
