# APK：构建、安装与首次认证

## 设计

```
app/                       # 原生 Kotlin，唯一第三方依赖 androidx.work
├── MainActivity           # 账号/坐标/时间窗/权限面板、日志、状态
├── LoginActivity          # WebView：人工登录 + 二次认证；截获 ticket
├── CheckinWorker          # 一次执行（闹钟/兜底/手动都入队它）+ 前台服务
├── Scheduler              # 精确闹钟为主、WorkManager 兜底（见 docs/05）
├── AlarmReceiver          # 闹钟触发 → 入队；21:30 复查
├── UserPresentReceiver    # 解锁补跑（ColorOS 上最有效）
├── CsuWidget(Provider)    # 桌面卡片五态
├── CheckinActionReceiver  # 通知"立即重试"与快捷方式广播
├── CheckinFlow            # 静默换票 → 登录取 token → 查班次 → 判定中心 → 范围校验 → 上报
├── Cas / Api / Crypto     # 与仓库 auth.py、api.py、crypto_utils.py 逐位对齐的实现
├── CookieJar / Http       # 手动 cookie + 重定向，便于精确抓 ticket
└── Store / Geo / Notify / BootReceiver
```

关键点：**App 不解析你的密码输入**。第一次登录在 WebView 里由你自己输，短信验证码也在网页里完成；App 只做两件事——截获 CAS 回跳的 `ticket`，以及把 WebView 的 cookie（含 `MULTIFACTOR_BROWSER_FINGERPRINT`）和 UA 存下来。之后每天用同一 UA + 同一指纹走原生 HTTP，等于"同一台设备再来一次"，CAS 不再要求短信。

## 构建

### 方式 A：GitHub Actions 构建（推荐，无需本地环境）

1. 把 `android/` 放进仓库根目录；
2. 把 `android/ci-build-apk.yml` 复制为 `.github/workflows/android-build.yml`；
3. Actions → Build Android APK → Run workflow；
4. 跑完在 Artifacts 下载 `csu-checkin-debug.zip`，里面是 `app-debug.apk`。

### 方式 B：本地构建

需要 JDK 17+、Android SDK（`platforms;android-34` + `build-tools;34.0.0`）、Gradle 8.7。

```bash
export ANDROID_HOME=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
cd android
echo "sdk.dir=$ANDROID_HOME" > local.properties
gradle assembleDebug
# 产物 app/build/outputs/apk/debug/app-debug.apk
```

本机（Windows，沙箱内）实测过的完整命令见 `../tmp/build_apk.sh`。沙箱环境下下面几项缺一不可（普通机器上只有前两项偶尔需要）：

| 变量 / 参数 | 为什么 |
| --- | --- |
| `GRADLE_USER_HOME` | 默认在 `%USERPROFILE%\.gradle`，沙箱下不可写 |
| `ANDROID_USER_HOME` | sdkmanager 要写 `~/.android/cache`，同样不可写 |
| `TMP` / `TEMP` | 默认临时目录不可写时，构建会**卡住不报错**（挂在 daemon 启动后无任何输出），必须指向可写目录 |
| `--no-watch-fs` | 沙箱禁止 file watcher 线程（`Couldn't open current thread, error = 5`） |
| `--no-daemon` | 沙箱里 daemon 复用容易留下死进程，构建脚本一律关掉 |

## 安装（OPPO Find X8s+ / ColorOS）

1. 把 `dist/csu-checkin-v1.4.0-release.apk`传到手机，文件管理器里点开安装；弹"未知来源"时允许本次安装。
   - 也可以 `adb install -r csu-checkin-v1.4.0-release.apk`（手机开 USB 调试）。
2. **必须做的后台设置**，否则定时任务会被系统杀掉（App 首页"手机设置"一段会显示这几项的状态并可直接跳转）：
   - 设置 → 应用 → 应用管理 → CSU 打卡 → 耗电管理 → 允许**后台活动**；
   - 设置 → 应用 → **自启动管理** → 允许；
   - 最近任务里给本应用加锁（下拉卡片 → 锁定）。
   - 详细说明与验收清单见 `05-OPPO-ColorOS-适配与桌面卡片.md` 第 3、6 节。
3. 首次打开 App 时：
   - 授予通知权限（要用通知汇报打卡结果）；
   - 勾选"每日自动打卡"时会请求"忽略电池优化"，允许。

## 首次认证（一次性，约 1 分钟）

1. 填：学号、密码、打卡点经度/纬度、坐标系统（不知道就选 `gcj02`）、打卡类别 `PA`；
2. 点 **2. 一键登录 / 换设备认证**；
3. WebView 里出现统一身份认证页面：输学号密码 → 出现短信验证码页 → 输入手机收到的验证码；
4. 页面跳到智慧学工 H5 后，App 自动截获 ticket 并关闭，日志里出现 `登录成功：xxx`；
5. 回到主页，状态里应显示 `会话：有效至 …`、`设备指纹：xxxxxxxx…（已信任后可跳过短信）`；
6. 点 **演练** 验证整条链路（只查班次和范围，不提交打卡）。

之后每天在设定的时间窗内（默认 19:30–21:00）随机时刻自动跑一次，结果以通知形式给出：
`打卡成功` / `今日已打卡` / `不在打卡时段` / `需要人工完成二次认证`。
调度与 ColorOS 适配的完整说明见 `05-OPPO-ColorOS-适配与桌面卡片.md`。

## 什么时候还需要人工

| 情形 | 表现 | 处理 |
| --- | --- | --- |
| 服务端清了设备信任 | 通知/卡片"需要认证" | 点"去认证"/一键登录，过一次短信并勾"信任此设备" |
| token 过期且密码改了 | 通知"登录失败：账号或密码错误" | 更新密码后一键登录 |
| 密码连错 3 次 | "被要求图形验证码" | 浏览器里手动登录一次解锁 |
| 进了登录页但不自动登录（v1.1.1 前） | 老版本刻意不碰密码框 | 升级到 v1.1.1：会自动填一次并提交，出错后不再重试 |
| 日志 `票据换取 uid/lzc 失败（HTTP 302）`（v1.1.1 前） | ① `caslogin_h5.jsp` 那步需要跟随重定向；② 票据一次性，WebView 已用掉 | 升级到 v1.1.1：`Http.requestFollowing()` + `Cas.resumeOrLogin()` 三级兜底（静默续票 → 截获票据 → 账密） |
| ColorOS 杀了后台 | 那天没有通知 | 检查 `docs/05` 第 3 节的权限与自启动；最近任务里加锁 |
| 打卡时段变了 | "不在打卡时段" | 首页"自动打卡"里改时间窗，或临时点"立即打卡" |

## 安全说明

- 密码存 SharedPreferences 明文（`MODE_PRIVATE`，仅本机可读）。若不想存密码：留空密码也能用，但 token 过期后必须手动一键登录。
- 所有请求只发往 `ca.csu.edu.cn` 与 `zhxg.csu.edu.cn`；App 不申请存储、通讯录、短信权限，不上传任何数据到第三方。
- `usesCleartextTraffic=false`；证书异常时仅对 `*.csu.edu.cn` 放宽一次（校内站点偶发缺中间证书）。
