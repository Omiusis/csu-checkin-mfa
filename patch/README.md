# 补丁：让现有 Python 仓库重新能在 Actions 里打卡

## 改了什么

`patch/auth.py` 是 `projects/csu-checkin-main/auth.py` 的**直接替换件**，公开接口与返回四元组不变，`checkin.py` / `cli.py` 不用改。

新增能力：

1. **设备身份重放**：可传入 `cookies` 与 `user_agent`，登录请求带上同一枚 `MULTIFACTOR_BROWSER_FINGERPRINT` 与同一个 UA，让 CAS 认为"还是那台设备"，从而跳过短信二次认证。
2. **先静默换票**：有 `CASTGC` 时先 `GET` 登录页看服务端是否直接 302 给 ticket，能省掉一次密码提交（也避免失败计数）。
3. **`rememberMe=true`**：延长 CASTGC 生命周期。
4. **清晰的失败分类**：区分 `MFARequired`（需要人工过二次认证）、`CaptchaRequired`（被顶进图形验证码）、`LoginError`（密码错）——CI 日志里一眼看得出该干什么。

## 用法

### 1. 依次替换文件

```bash
cp patch/auth.py <你的仓库>/auth.py
```

### 2. 在本机浏览器做一次真实登录

用 Chrome / Edge 打开：

```
https://ca.csu.edu.cn/authserver/login?service=https%3A%2F%2Fzhxg.csu.edu.cn%2Ffdcwonsun%2Fcaslogin_h5.jsp
```

用学号密码登录，**完成短信验证码**，直到看到打卡系统的 H5 页面。这一步的作用是让服务端把这台浏览器登记成"可信设备"。

### 3. 导出设备状态

```bash
python tools/dump_device.py --browser edge          # 或 --browser chrome
```

它会用调试端口启动浏览器（或 `--attach 9222` 复用已开着的），导出：

```json
{"cookies":[{"name":"CASTGC",...},{"name":"MULTIFACTOR_BROWSER_FINGERPRINT","value":"..."}],
 "user_agent":"Mozilla/5.0 ..."}
```

### 4. 填进 GitHub Secrets

| Secret | 内容 |
| --- | --- |
| `CHECKIN_COOKIE_STATE` | 上面那整段 JSON（一行） |
| `CHECKIN_USERNAME` | 学号 |
| `CHECKIN_PASSWORD` | 密码 |
| `CHECKIN_LNG` / `CHECKIN_LAT` | 打卡点经纬度 |
| `CHECKIN_DKDZ` | 可选，上报地点文本 |

工作流里多一行即可：

```yaml
      - name: 打卡
        env:
          CHECKIN_COOKIE_STATE: ${{ secrets.CHECKIN_COOKIE_STATE }}
          CHECKIN_USERNAME: ${{ secrets.CHECKIN_USERNAME }}
          CHECKIN_PASSWORD: ${{ secrets.CHECKIN_PASSWORD }}
          CHECKIN_LNG: ${{ secrets.CHECKIN_LNG }}
          CHECKIN_LAT: ${{ secrets.CHECKIN_LAT }}
        run: python checkin.py
```

> `auth.py` 会读 `CHECKIN_COOKIE_STATE`（JSON 字符串）；也支持 `CHECKIN_COOKIE_STATE_FILE` 指向文件。

### 5. 看结果

- 打印 `登录成功：xxx` → 指纹重放生效（H1/H2 成立），可以继续用 Actions。
- 报 `需要人工完成二次认证` → 指纹没被认可：换回手机 App 方案（`docs/03`），或每次失效后重新导出。
- 报 `被要求图形验证码` → 上一次密码错了 3 次，去浏览器手动登录一次解锁。

## 注意

- 密码连续错 3 次会把账号顶进图形验证码状态（实测：报 `图形动态码错误`），之后再用正确密码也会被拦。改 Secret 时先在本机核对。
- 别把 `CHECKIN_COOKIE_STATE` 提交进仓库；把它放 Secret。
- 这套改造对"IP 被风控"无效：如果服务端按 IP 判断，只能走手机端。
