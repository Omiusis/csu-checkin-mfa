# csu-checkin-mfa

> 解决 `Omiusis/csu-checkin` 在 GitHub Actions 上被**中南大学统一身份认证二次认证（短信验证码）**拦截的问题。当前主推 **Android 客户端（`cn.edu.csu.checkin`）**：首次在 WebView 完成一次认证并勾选「信任此设备」，后续自动续期、定时打卡并适配 OPPO / ColorOS 后台保活与桌面小组件。

- **最新版本**：`v1.15.7`（`versionCode 42`，通用 APK，不区分 CPU 架构，Android 8.0+ / `targetSdk 34`）
- **下载安装**：前往 GitHub Releases 下载 `csu-checkin-v1.15.7-release.apk`（SHA-256：`c42e4147465160ffb455a6ec181fab7a61a23f1dbcfda9a02e4ed416bd96c08d`）；与 `v1.15.6` 同签名，支持直接覆盖升级。
- **发布说明**：[`GITHUB_RELEASE_v1.15.7.md`](GITHUB_RELEASE_v1.15.7.md)｜**构建与发版**：[`docs/07-GitHub发布说明.md`](docs/07-GitHub发布说明.md)

## v1.15.7：状态一致性、跨日通知与电源/开机诊断

- **成功记录与最近结果分离**：`Store.kt` 独立按日保存首次成功时间（保留 7 天，兼容旧记录），同日后续请求异常（如 `E-API-01`）不再抹掉成功状态；`SessionKeeper.kt` 不再覆写打卡结果说明。
- **统一状态与冲突提示**：首页、桌面小组件与通知栏口径统一；成功后遇到异常时提示「今日已有成功记录，请核对」，再次确认已打卡则恢复成功态。
- **通知合并与跨日提醒**：结果通知合并到固定 `OUTCOME_ID = 93`；收窄 `setOnlyAlertOnce` 静音条件，确保成功后首次冲突、跨日（北京时间）首条异常及清除通知后的再次故障可重新提醒。
- **开机核对与电源诊断**：新增 `Review.kt` / `ReviewWorker.kt`（15 分钟本地周期核对重启广播与待核对状态）和 `PowerTrace.kt`（记录省电、空闲、精确闹钟状态及执行来源）。
- **验证与产物**：**63 / 63** 项离线单测通过（新增 `OutcomeTest` 6 项含三时区、`ReviewTest` 4 项），Release APK v2 验签通过，无新增权限；`dist/csu-checkin-v1.15.7-release.apk`（`2,096,122` bytes，SHA-256 `c42e4147465160ffb455a6ec181fab7a61a23f1dbcfda9a02e4ed416bd96c08d`）。真机 ColorOS 覆盖安装、重启恢复与超级省电模式表现待实测。

## v1.15.6：非打卡时间不再触发 E-BLOCK-02 和错误重试

- **问题**：自动兜底任务（WorkManager 周期任务 / 闹钟回退 / 解锁补跑）不判断本地时间窗，11:39 直接调用学校接口，触发 `E-BLOCK-02`，随后被 `enqueueNotWindowRetry` 排到 501 分钟后。
- **修复**：`Scheduler.isInWindow()` 统一按「用户时间窗 ∩ 已学到的学校时段」判断；`CheckinWorker`、`RunService` 的自动路径在时段外直接跳过，不请求接口、不写失败结果；手动点击（`force=true`）保留原行为。非时段重试改按有效时间窗起点排队，不再每 15 分钟空跑。
- **测试**：新增 `SchedulerWindowTest` 与 `SchedulerPlanTest` 时间窗用例；53 项单测全部通过，release 构建成功。
- **产物**：`dist/csu-checkin-v1.15.6-release.apk`（versionCode 41）。

## v1.15.5：定位漂移半径修改后自动保存

- **问题**：设置页的「定位漂移半径」只在点击「立即打卡 / 立即续期 / 演练 / 一键登录」等按钮时才随 `saveForm()` 一起保存；如果只改了数值就退出，重启后会回到默认 100 米。v1.15.3 的 Keystore 崩溃也导致该字段在崩溃前没有写入。
- **修复**：给 `etDriftRadius` 增加 `TextWatcher` 和焦点变化监听，输入合法值（0～1000）立即写入 `Store.driftRadiusM`；`onPause()` 再做一次兜底保存，不依赖其他表单按钮。
- **测试**：新增 Robolectric `DriftRadiusPersistenceTest`，验证只改输入框、不点其他按钮即可持久化。
- **产物**：`dist/csu-checkin-v1.15.5-release.apk`（versionCode 40）。

## v1.15.4：修复 AndroidKeyStore 加密凭据导致按钮闪退

- **根因**：AndroidKeyStore 密钥默认 `setRandomizedEncryptionRequired(true)`，加密时不能由调用方传入 IV；v1.15.2 起 `SecretCodec.encrypt` 传了 `GCMParameterSpec`，抛出 `Caller-provided IV not permitted`。`saveForm()` 每次点击都会写加密字段，因此「立即打卡 / 立即续期 / 演练 / 一键登录」等按钮闪退；后台续期也因此失败。
- **修复**：加密改为先让 Keystore 生成 IV（`cipher.init(ENCRYPT_MODE, key)` + `cipher.iv`），仅在软件 provider 不支持无参数初始化时回退到显式 IV；密文格式不变，旧凭据仍可解密。
- **诊断**：崩溃日志现在记录异常类和前几行栈帧（不含异常消息），方便后续定位。
- **测试**：单测、lint、release 签名校验；产物 `dist/csu-checkin-v1.15.4-release.apk`（versionCode 39）。

## v1.15.3：修复定位退出、加入可调定位漂移半径

- **定位崩溃修复**：`用当前定位填入` 改用 `LocationManagerCompat.getCurrentLocation` 兼容路径，增加权限/提供方/超时/异常兜底；只授予粗略定位时不会请求 GPS provider，定位失败只提示不退出。
- **定位漂移**：位置设置新增「定位漂移半径（米）」，0～1000 米可调，默认 100 米；每次打卡在基准点周围均匀随机取点，模拟卫星定位漂移，0 表示固定坐标。
- **测试**：49 项单测通过；lint 0 error；Release 签名校验通过。
- **产物**：`dist/csu-checkin-v1.15.3-release.apk`（versionCode 38，2,089,986 bytes）。

## v1.15.2：设置按钮玻璃化、展开过渡与隐私/网络安全加固

- **设置按钮**：`账号与位置设置` 从突兀的灰底 Material 按钮改为与卡片同材质的玻璃胶囊（`GlassExpandButton`，复用水滴玻璃 + 水波点击态），箭头随展开状态旋转。
- **展开/收起**：不再硬切，使用 `ChangeBounds + Fade + ChangeClipBounds`（240ms）过渡；展开时开启 `FLAG_SECURE`，收起时恢复。
- **密码**：设置页不再回填明文密码；输入框为空表示保留原密码，只有输入新密码才覆盖。
- **凭据存储**：敏感字段（账号、密码、token、casual、姓名、设备指纹、坐标/中心点）改用 AndroidKeyStore AES-256-GCM（`SecretStore`）加密存储，首次升级自动迁移旧数据；解密失败丢弃，不回退明文。
- **网络安全**：新增 `NetworkPolicy`，仅允许校园域名上的 HTTPS（443）请求，拒绝 userinfo/IP/畸形 URL；`Http` 删除不安全 TLS 回退，逐跳校验重定向并在跨域时丢弃 Cookie/Authorization/Referer；WebView 禁止明文/文件/第三方 cookie，捕获 cookie 后清理会话。
- **备份与日志**：新增 `network_security_config.xml` 与备份排除规则；日志脱敏覆盖 fingerprint、dynamic_code、auth_code、uuid、state 等字段。
- **测试**：48 项单测通过（新增 `NetworkPolicyTest`、`SecretStoreTest`，更新 UI/日志测试）；lint 0 error；release 签名校验通过。
- **产物**：`dist/csu-checkin-v1.15.2-release.apk`（versionCode 37，2,086,994 bytes）。
- **说明**：未实现人工半径内随机漂移坐标——那会规避学校考勤位置校验；本版只做 UI、动效与安全加固。

## v1.15.1：修滑到顶/底时顶栏底栏被拉出屏幕

- 原因：顶栏、底栏实时取样背后内容时调用了 `NestedScrollView.draw()`，它会画 Android 12+ 的越界拉伸效果，而这个拉伸作用在"正在录制的 RenderNode"上，也就是玻璃自己的节点，于是滑到顶或底继续拉时整条栏被拉走。
- 修复：`GlassRenderer` 录制滚动容器时只录它的子 View，不再调用滚动容器的 `draw()`；内容本身的拉伸回弹照常。
- 产物：`dist/csu-checkin-v1.15.1-release.apk`（versionCode 36，13 项权限）；37 项单测通过，lint 0 error。

## v1.15.0：水滴质感（真折射 + 色散 + 焦散 + 随滑动变化）

- **光学模型**：玻璃按"有厚度的水滴"算——边缘半圆形鼓起、中间平，按水的折射率（1.33～1.42）逐色折射：红绿蓝各算一次，边缘出现 2～4px 彩边；焦散亮弧出现在背光一侧边内；菲涅尔亮边越斜越亮；外侧有偏移投影和聚光亮斑（卡片、底栏）。
- **轻模糊**：预模糊从 18/32dp 降到 7～10dp，中心加雾保证文字清楚、边缘清透，背后形状能被看清地弯曲。
- **随滑动变化**：光源固定在屏幕右上方，卡片滚到不同高度，高光、亮边、焦散沿边滑动；快速滑动时水滴沿滑动方向变形（弹簧回弹 2.2Hz，最大 0.45），停下来晃一下再静止；陀螺仪光影（重力传感器，无需权限，只在界面可见时监听）。
- **设置**（右上角菜单）：陀螺仪光影 开/关（默认开）、玻璃强度 很弱/弱/标准/强/很强。关于页显示当前档位。
- **强度分配**：卡片中等（上面有字），顶栏/底栏/按钮强。按钮加了随光源移动的高光和暖色焦散。
- **性能**：绘制中零分配；T3 参数变化小于阈值不重建效果；T1 软件路径去掉 clipPath 与软件慢的 RadialGradient（改 64px 贴图），Robolectric 单卡 4～12ms。
- **自检**：37 项单测通过（GlassMathTest 11 项：无 NaN、色散上下限、高光朝光、回弹能停稳等）；lint 0 error；`build/reports/ui-sim/lens-cpu-reference.png`、`droplet-scroll-montage.png`、`droplet-scroll.gif` 是与 AGSL 同公式的 CPU 参考渲染（测试环境跑不了 GPU 着色器，真机效果需装机确认）。
- 产物：`dist/csu-checkin-v1.15.0-release.apk`（versionCode 35，13 项权限）。

## v1.14.0：液态玻璃按 iOS 思路重做（实时背后取样 + 三档自动降级）

- 背景层 `BackdropLayer`（品牌网格渐变 / 清晰背景图 + 遮罩）；卡片、顶栏、底栏都**实时取"自己背后那一块"**：
  - T3（Android 13+）：RenderNode 录制背后 → GPU 模糊 → AGSL 透镜（圆角 SDF 边缘折射、轻色散、法线高光、焦散带），中心不位移；
  - T2（Android 12 或 T3 失败）：RenderNode + GPU 模糊 + 饱和；
  - T1（Android 11 及以下或失败两次）：缓存的磨砂位图 + 正确的坐标映射，零分配。
- 修掉旧版"卡片中间矩形"的根因：`GlassCardView` 位图缩放用错（用了位图宽而非视图宽），且页面背景本身就是模糊图。
- 顶栏和状态栏是同一块玻璃；底栏是浮起的胶囊，按钮为有色玻璃；全部无描边。
- 菜单新增「透出系统壁纸（实验）」：`FLAG_SHOW_WALLPAPER` + 系统跨窗口模糊（机型支持才开，否则雾面兜底）。ColorOS 16 是否开放见 `docs/05` §33。
- 删除 MediaProjection 抓桌面（权限 14 → 13）。
- 安装包：`dist/csu-checkin-v1.14.0-release.apk`（versionCode 34）。

## v1.12.0：光学搬出主线程 + 抓桌面入口回归

- 卡片玻璃改为 `GlassEngine` 后台半分辨率计算（折射/色散/焦散），失败自动降级为纯色，首帧不再阻塞。
- 顶栏/底栏改为"背景取色 + 横向渐变 + 圆角裁切"，无描边。
- 恢复菜单「用当前桌面替换背景（一次授权）」：`CaptureActivity` → `CaptureService` → `Bg.save()`。
- 安装包：`dist/csu-checkin-v1.12.0-release.apk`（versionCode 32）。

针对 `Omiusis/csu-checkin` 在 GitHub Actions 上被**中南大学统一身份认证二次认证（短信验证码）**挡住的问题，给出三条可落地路线和一整套现成代码：

1. **路线 A（最小改动，用于验证假设）**：把真实浏览器的设备 cookie（`MULTIFACTOR_BROWSER_FINGERPRINT` + `CASTGC`）与 UA 搬进 Actions 重放；
2. **路线 B（主方案，安卓客户端）**：在 WebView 里人工完成一次二次认证（勾"信任此设备"），之后每天用同一套身份自动打卡——已做成可安装的 APK，并针对 OPPO / ColorOS 做了后台存活与桌面卡片适配；
3. **路线 C（兜底）**：token 长效化 + 定期人工换 Secret，不想装 App 时用。

## v1.10.2：玻璃重做 + 删除"抓桌面"

- 背景图只放背景层（`ImageView bgImage`），卡片不再采样背景 → 没有"继承背景图/鬼影"。
- 卡片用 `Glass.lens()` 预计算一次：圆角 SDF 折射 + 色散 + 焦散 + 镜面高光；顶/底栏、右上角菜单都改成"从模糊背景裁片"，不再是纯透明色块。
- **删除** MediaProjection 抓桌面（真机白屏崩溃）与所有相关权限/服务/菜单项；背景图改为"在菜单里选一张图片"。
- 校验：versionCode 29 / 1.10.2、权限 13 项、单测 20/20、lint 0 error。

## v1.11.0：先保证能打开

- 1.10.x 的自绘玻璃在首帧同步逐像素计算，真机上表现为黑屏约 3 秒后闪退；本版把所有自绘/位图运算从启动路径移走，卡片/顶栏/底栏回到纯色圆角面（仍有层次，不透明块）。
- 删除 MediaProjection 全链路；背景图仍可在菜单里选一张（只放背景层）。
- 新增崩溃日志：`Android/data/cn.edu.csu.checkin/files/crash/*.txt`。
- 校验：versionCode 31 / 1.11.0、权限 13 项、单测 20/20、lint 0 error。

## 目录

| 路径 | 内容 |
| --- | --- |
| `docs/01-诊断与方案.md` | 为什么 Actions 过不去、指纹机制、三条路线对比、待验证假设 |
| `docs/02-验证流程.md` | 15 分钟验证"指纹就是钥匙"（含本机先跑、再上 Actions、手机热点换 IP） |
| `docs/03-APK构建与安装.md` | 构建/安装/首次认证/故障处理 |
| `docs/04-协议笔记.md` | CAS + 二次认证 + 智慧学工接口的完整协议备忘（维护时看） |
| `docs/05-OPPO-ColorOS-适配与桌面卡片.md` | **App v1.7.1**：四层触发链、权限、卡片、装机验收清单、常见问题、逐轮变更与自查记录 |
| `patch/auth.py` | 直接替换仓库 `auth.py`：设备重放 + 静默换票 + 失败分类 |
| `patch/README.md` | 补丁用法与 Secrets 配置 |
| `tools/dump_device.py` | 从本机 Edge/Chrome 导出 cookie + UA（CDP） |
| `tools/token_info.py` | 解 JWT 看 token 剩余时间 |
| `android/` | 安卓 App 源码（Kotlin，AGP 8.5.2 / Kotlin 1.9.24 / minSdk 26 / targetSdk 34） |
| `android/app/src/test/` | 20 个 JVM 单测（加密向量、GCJ02 偏移、Cookie 域匹配、调度时刻） |
| `android/ci-build-apk.yml` | 拷进 `.github/workflows/` 即可在 CI 出 APK |
| `dist/` | 已构建好的 APK（可直接传到手机安装） |
| `tmp/` | 本机构建脚本与中间产物（可删） |

## v1.7.3：修「壁纸读不到」与「文字重影」

- ColorOS 拒绝 `WallpaperManager.getDrawable()`（SecurityException）→ 增加 `peekDrawable` 兜底；
- 去掉透明窗口（那是文字重影/拖影的直接原因），窗口背景恢复主题不透明；
- 卡片去掉 2dp elevation（灰边来源）；
- 壁纸不可用时自动提示「选一张桌面截图当背景」（菜单也可手动选）；
- 版本 `versionCode 22`，安装包 `dist/csu-checkin-v1.7.3-release.apk`。

## v1.7.2：壁纸模糊降强度（能认出是自己的壁纸）

- 壁纸底采样从 160px 宽 / radius 6 两遍，改为 **360px 宽 / radius 2 一遍**（等效 ~40px → ~6px 模糊）；
- 版本 `versionCode 21`，安装包 `dist/csu-checkin-v1.7.2-release.apk`；
- 仍未解决：卡片灰边、系统模糊拖影、真正的液态玻璃折射（见 docs/05 §24.4）。

## v1.9.0：删除"读壁纸/录屏抓桌面"，卡片不再画任何背景图

- 背景改为静态渐变（`bg_gradient.xml`，深色 `drawable-night`），不再读壁纸、不再申请录屏；
- 卡片只画半透明圆角面（浅 `0x3BFFFFFF` / 深 `0x45000000`），无位图、无描边、无阴影；
- 删除 `Backdrop`/`WallpaperView`/`BackdropHost`/`GlassBackdropView`/`CaptureService`/`CaptureActivity`，权限回到 13 项；
- 这直接消掉三类反馈：卡片"继承背景图"、录屏授权弹窗循环、灰色边框。
- 安装包：`dist/csu-checkin-v1.9.0-release.apk`（versionCode 26）。

## v1.8.2：修"提示不出现"的启动竞态

- 后台预热和 `onResume` 抢时序，可能不弹"自动获取桌面"提示；新增一次性 `probeBackdrop()` 同步探测（顺带预热），抓完桌面后复位重探。
- 安装包：`dist/csu-checkin-v1.8.2-release.apk`（versionCode 25）。

## v1.8.1：修掉"灰塑料感"

- 关键 bug：XML/style 里仍有一层 `cardBackgroundColor=#1FFFFFFF`，垫在玻璃下面把光学层盖成灰白 → 全部改透明；
- 折射环采样方向原来反了（往卡内收），改成 1.22× 向外取景，边缘才真的弯；
- 背景模糊 18px → 10px（认得出壁纸），卡片 alpha 0.53 → 0.69，霜面更薄，底部加 14dp 内阴影表现厚度；
- 去掉每帧 `@Synchronized` 读位图（改视图级缓存）；
- 自查：debug/release 构建、20 单测、lint 0 error、模拟图、aapt/apksigner 全过；安装包 `dist/csu-checkin-v1.8.1-release.apk`。

## v1.8.0：真实桌面自动获取 + 三层玻璃

- 壁纸读不到时**自动**弹窗引导抓一帧真实桌面（MediaProjection，一次性授权），不用再手动选图；
- 卡片/顶栏改用"弱模糊底图 + 霜面 + 边缘折射环"，与背景的强模糊形成层次；
- 去掉所有描边（之前那圈"灰色边框"），底栏改为更厚的玻璃面；
- 下拉菜单/对话框改为半透明圆角渐变；
- 自查：debug/release 构建通过、20 单测、lint 0 error、aapt/apksigner 校验通过。
- 安装包：`dist/csu-checkin-v1.8.0-release.apk`

## v1.7.1：修掉"壁纸永远读不到"与"自检必然失败"

- 真机日志暴露 `wallpaper=null(未读取)`：旧代码在 `WallpaperManager` 返回 null 时没记原因。
  现在四段式读取（自选图 → drawable → getDrawable(SYSTEM) → getWallpaperFile 解码），每条失败路径都写日志；
- 新增菜单「选一张背景图」：动态壁纸设备也能有真实背景（图片模糊后铺满）；
- 系统模糊自检期间不再垫壁纸，窗口真正透明，用户能直接判断"有没有模糊"；
- 安装包：`dist/csu-checkin-v1.7.1-release.apk`（versionCode 20，1.96 MB）。

## v1.7.0：修掉鬼影/纯黑/白线/灰黑，背景改为单一 owner

- 背景只由 `BackdropHost` 绘制，三种模式互斥（壁纸毛玻璃 / 渐变 / 系统模糊），卡片不再采样背景 → 滚动不再有鬼影与拖影。
- 删除 AGSL 玻璃（`GlassShaderFactory`/`GlassDrawable`/`GlassConfig`）；卡片与顶栏改为半透明面（`#1FFFFFFF` / `#33000000`），无描边、圆角 24dp。
- 系统模糊加**一次性自检** + 20% 壁纸垫底：不再出现纯黑；`isCrossWindowBlurEnabled=false` 时开关直接给出原因。
- 壁纸读不到时画渐变兜底；每次应用背景写一行 `背景：mode=… wallpaper=… systemBlur=…`，诊断页同步。
- 弹出菜单与对话框改成半透明圆角。
- 安装包：`dist/csu-checkin-v1.7.0-release.apk`（versionCode 19，1.96 MB）。

## v1.6.3：照着 liquid-glass 重做玻璃 + 真·系统模糊

- 玻璃改成 AGSL 着色器（Android 13+）：圆角矩形 SDF 边缘折射 + RGB 色散 + 两块漂移焦散 + 边缘镜面高光；透明的 tint 从 0.10 降到"看得见壁纸"的程度。
- 新增「真·系统模糊」开关：窗口透明 + `FLAG_BLUR_BEHIND` + `setBackgroundBlurRadius`，由系统合成器模糊窗口后面的**真实桌面**（图标、动态壁纸都能透过来）。系统不支持时自动退回壁纸毛玻璃并写日志。
- 壁纸底从 180px/blur 6 提到 240px/blur 10，放大后不再块状。
- 加固：shader 解析/设参失败自动退回位图路径；取不到壁纸回落渐变。
- 安装包：`dist/csu-checkin-v1.6.3-release.apk`（versionCode 18，2.05 MB）。

## v1.6.0：真实壁纸毛玻璃 + 液态玻璃 + 明暗模式

- 背景：读取当前桌面壁纸 → 缩小 + 两遍 box blur → 铺满整屏，换壁纸自动更新；设置里可关（回渐变）。
- 玻璃：`GlassDrawable` 四层——壁纸折射采样（跟随卡片位置）、tint、3 个漂移焦散光斑、横扫高光、亮/暗描边；顶栏与三点菜单也换成玻璃，不再是灰黑色块。
- 明暗：设置里三态 Chip（跟随系统 / 浅色 / 深色），深色下玻璃描边与 tint 自动换色。
- 时区：排期与显示统一按北京时间，手机不在东八区时"下次执行"补一行本地时间。
- 日志去掉 emoji，改 `[成功]/[失败]` 前缀。
- 安装包：`dist/csu-checkin-v1.6.0-release.apk`（versionCode 17）。

## v1.5.3：第二轮自查（鲁棒性 + 静态检查）

- 修掉 `onDraw` 每帧新建渐变对象（lint `DrawAllocation` 4→0）：shader 缓存 + `canvas.translate`，动画更省电。
- 后台入口全部兜底：闹钟广播、开机重排、桌面卡片刷新失败只写日志，不再可能弹「已停止运行」。
- 新装用户不再被「去开自动打卡」打扰（未登录时连提醒闹钟都不排）。
- 键盘弹起不再挡住底部操作条（insets 同时处理 IME）。
- 时间窗改为「用户设置 ∩ 学校时段」，不会再在 19:3x 触发一次必然失败的打卡；「不在时段」统一在 `CheckinWorker.finish` 排开窗后重试。
- 手动打卡不再要求先确认自启动（那只影响自动打卡）。
- 定位卡住 20 秒会提示超时，不再永远停在「正在定位…」。
- 静态检查：lint **0 error / 41 warning**（保留项理由见 `docs/05` §19.2）；20 个单测通过；权限仍是 13 项。
- 安装包：`dist/csu-checkin-v1.5.3-release.apk`（versionCode 16）。

## v1.5.2：修「下次执行」+ 未开启提醒 + 液态玻璃

- 顶部状态卡的「下次执行」不再空白：自动打卡关闭时明确显示「未开启（见下方开关）」；已开启但存储值缺失/过期时就地重算，并标「（今天）/（明天）」。
- 新增「未启用自动打卡」三层提醒：状态卡文案、每天时间窗后 5 分钟的提醒通知、每次打开 App 的说明对话框（每天一次）；桌面卡片同步显示「去开启」。
- 界面改为类 iOS 26 的液态玻璃：流动光斑背景 + 半透明玻璃卡片 + 顶部高光 + 透明状态栏（对照 GlassExplorer / ClassIsland-LiquidGlass 的思路，Android 侧做近似实现）。
- 安装包：`dist/csu-checkin-v1.5.2-release.apk`（versionCode 15）。

## App 功能一览（v1.5.3）

- **登录**：App 内 WebView 走学校 CAS 登录页，进页后**自动填账号密码并提交一次**（出错不重试，防锁号），短信二次认证 / 图形验证码仍由网页处理；用户勾"信任此设备"后 App 捕获 `caslogin_h5.jsp?ticket=`，换取会话时按 `静默续票(CASTGC) → 截获票据 → 账密` 三级兜底。
- **自动打卡**：精确闹钟（窗口内随机时刻）+ WorkManager 兜底 + 前台服务 + 解锁补跑 + 21:30 复查，四层触发；只有网络错误才重试，连续失败 2 次停手避免顶进图形验证码。
- **桌面卡片**：标准 AppWidget，五态（未开启/待打卡/已打卡/需要认证/打卡失败），按钮一键执行或直接进认证页。
- **通知**：结果通知、高优先级告警（含"立即重试"按钮）。
- **其他**：Material 3 界面 + 底部常驻操作条、下拉磁贴一键打卡、长按图标快捷方式、权限面板（通知/电池活动/精确闹钟/自启动可确认）、`用当前定位` 自动填坐标、可调时间窗、`复制诊断信息`、演练模式（不提交）。

## v1.5.1：按真机日志修"时常不能自动打卡"和"卡片点了没反应"

真机日志暴露两件事：① 随机点落在 19:5x，而学校时段是 20:00-23:30，旧版撞上"不在打卡时段"只记日志不重试；② ColorOS 每天把 5–6 个闹钟清掉，旧版只有打开 App 才发现，所以那几天的打卡其实都是 21:1x 手动打开 App 补的。

- 从 `queryDkbc` 的 `dksjfw` **学习服务端时段**，排期改为"用户时间窗 ∩ 服务端时段"；
- 撞上"不在打卡时段"→ 自动排一次到时段开始的重试；
- **2 小时保活 Worker 也做体检**，闹钟被清掉时由这条链路补回来；
- 补回来时**每天发一次通知**告知（不再静默）；
- 卡片"立即打卡"与通知"立即重试"改为直接拉起前台服务，点了立刻有反应；
- 修掉晨检同一天响两次。

## v1.5.0：六条体验要求（权限闸门 / 错误码 / 日志周清 / 下拉设置 / 审美）

- **权限不合格直接拒绝服务**：`Gate.kt` 定义最小权限集，前台动作在入口拦截并给出缺项清单与跳转；续期不要求闹钟与自启动；后台永不拒绝，只记 `E-GATE-01`。
- **错误码体系**：17 个 `E-*` 码 + 每个码一句建议；通知标题与日志都带码，`ApiException` 还带 HTTP 码与 requestId。
- **日志按天滚动、只留 7 天**：`files/logs/yyyy-MM-dd.log`，每小时清理一次。
- **打卡类别/地点改成下拉**：类别「校内住宿打卡（推荐）/ 其他类别…」，地点「自动（推荐）/ 中南大学校本部 / 自定义…」，下方常显"当前生效"。
- **审美**：Material 3 状态卡（状态点变色）、五张卡图标、描边、底部常驻操作条、等宽日志。
- **诊断与关于**：菜单里一页看全版本/权限/闹钟/会话/日志，可整页复制或分享。

## v1.4.2：修掉深夜误报（CASTGC 其实没失效）

真机日志显示：凌晨 1 点必报"续期失败：没有可用的 CAS 会话"，早上 7 点又"续期成功"——
那不是 cookie 失效，是夜里断网/深度休眠，而旧代码把网络异常也吞成"没有票据"。

- `Cas.silentTicketOutcome()` 三态化：`Ticket` / `NoCookie` / `Transient(reason)`，新增 `Cas.TransientError`；
- 临时失败自动排 15 分钟后重试（`Scheduler.enqueueRefreshSoon`），连续 2 次才提醒；
- **23:00–07:00 不发通知**，必须提醒时走静音渠道 `checkin_alert_quiet`（无声音/无震动）；
- 状态卡"续期凭据"行显示"上次续期 HH:mm 成功 / 第 N 次失败（自动重试中）"，按状态变色；
- 交付：`dist/csu-checkin-v1.5.2-release.apk`（1.94 MB，versionCode 15）。

## v1.4.1：失败可发现（四道保险）

针对"被打断时到底会不会提醒"这个追问，v1.4.1 把静默失败改成看得见的失败（细节见 `docs/05` §14）：

1. **晨检守望**：新增每天 08:00 的闹钟，检查"昨天有没有成功记录"，没有就发高优先级通知——昨晚所有打卡闹钟被吞也能在早上知道。
2. **闹钟体检**：`Scheduler.audit()` 用 `PendingIntent.FLAG_NO_CREATE` 逐个检查 6 个闹钟（打卡×3 / 续期 / 复查 / 晨检），缺失立刻重排并写日志；打开 App、每次前台服务跑完都会做。
3. **无 CASTGC 也提醒**：后台续期发现没有 CAS 会话时，同一天发一次高优先级通知"还没完成网页认证，自动打卡会失败"，点击直接进登录页。
4. **界面体检行**：状态卡下显示"闹钟：6 个全部就位"或"闹钟：缺失 N 个（…）"，缺失时标红。

安装包：`dist/csu-checkin-v1.4.1-release.apk`（versionCode 11）。覆盖安装即可，不用重新认证。

## v1.4.0：按五条意见重做界面（Material 3）

用户反馈的五条，逐条落在这一版里（细节见 `docs/05` §13）：

1. **剪贴板**：从未申请、也从未读取。`aapt dump permissions` 的权限清单里没有任何剪贴板权限；
   只有你点「复制日志 / 复制诊断信息」时才 **写入** 剪贴板（写不需要权限）。
2. **手机设置最后一项永远红**：自启动在 ColorOS 上无法查询，旧版写死成红色。现在改成
   "未确认=中性琥珀 → 点开对话框 → 已在设置里打开 → 绿色"，确认结果存进 `boot_confirmed`，升级不丢。
3. **"上次运行记录"对老版本无效**：旧版本没有本地日志，只能按已保存的状态"还原"（时间点、结果、
   续期凭据、指纹有无），并把这些还原记录写进持久日志；从本版起每版都会留。
4. **谷歌原生界面 + 交互效率**：Material 3 卡片流（状态卡 / 账号 / 位置 / 自动打卡 / 手机设置 / 日志）、
   工具栏溢出菜单、**底部常驻操作条**（立即打卡 / 立即续期 / 演练）、MaterialTimePicker 选时间窗、
   双击防抖、**下拉磁贴一键打卡**、复制诊断信息、深色模式。
5. **自查**：又修掉 6 个问题（`showLogDialog` 局部变量遮蔽、`LoginActivity` 未适配 binding、
   回填表单触发监听、底部条遮挡、日志时间戳两套格式、release 包因 Material 涨到 4.98 MB → 开 R8 回到 1.99 MB）。

构建与校验：`debug` 6.13 MB / `release` **1.99 MB**（R8 + 资源压缩），`versionCode=10`；
20 个 JVM 单测通过；`apksigner` 验签（v2）通过；APK 内 `RunService` / `CheckinWorker` /
`RefreshWorker` / `CheckinTileService` / `CsuWidgetProvider` 均在（R8 未误裁）。

## 快速开始

**路线 A 验证（有账号的人 15 分钟）：**

```bash
python tools/dump_device.py --browser edge     # 浏览器里过一次短信（勾信任此设备），导出 cookie+UA
# 然后把 patch/auth.py 覆盖进 csu-checkin 仓库，按 docs/02 在本机跑 --dry-run
```

**装 App（推荐）：** 从 GitHub Releases 下载最新版本（当前 `v1.15.7`），或本地构建后安装 `android/app/build/outputs/apk/release/app-release.apk`；首次认证见 `docs/03`。

**自己构建：**

```bash
gradle -p android testDebugUnitTest      # JVM 单测
gradle -p android assembleDebug          # debug 包
gradle -p android assembleRelease        # release 包（debug 证书签名，可覆盖安装）
```

## 依赖

- 脚本：Python 3.10+ 标准库（`dump_device.py` 只用 urllib + 自写 WebSocket，无需 pip 包）。
- 本地构建 APK：JDK 17+、Android SDK（platform-34 / build-tools 34.0.0）、Gradle 8.7。CI 配置见 `.github/workflows/android-build.yml`。
- 仅跑 Python 打卡：见上游仓库自身的依赖（requests、pycryptodome）。

## 输出

- `dist/csu-checkin-v1.15.7-release.apk`（当前最新：通用 APK，`cn.edu.csu.checkin` / `versionCode 42`，同签名可覆盖升级）
- `dist/csu-checkin-v1.15.6-release.apk`（上一版，保留对照）
- `dist/csu-checkin-v1.1.1-debug.apk` / `v1.1.1-release.apk`（历史版本，保留对照）
- `dist/csu-checkin-v1.0.0-debug.apk`（首版，仅 WorkManager 每日一次，留作对照）
- `android/app/build/outputs/apk/*/app-*.apk`（构建原始产物）
- `.checkin-device.json`（`dump_device.py` 生成，含凭据，勿提交）

## 状态

- [x] 协议与二次认证机制确认（含 10 年有效的指纹 cookie 实测、reAuth 协议全表）
- [x] Python 补丁（三分类失败提示，本机假账号路径已验证）
- [x] 安卓 App 源码 + CI 构建配置
- [x] **APK 构建通过**：`v1.0.0` → … → `v1.15.6` → `v1.15.7`（`versionCode 42`，APK v2 验签通过，无原生库通用包）
- [x] **63 项 JVM / Robolectric 单测通过**（含 `OutcomeTest` 6 / `ReviewTest` 4 / `SchedulerPlanTest` 7 / `GlassMathTest` 11 等）
- [x] ColorOS 适配文档与装机验收清单（`docs/05`）
- [ ] **待真人账号验证**：指纹重放能否跳过短信（H1/H2，见 `docs/01` §4）
- [ ] 待真机验证：OPPO Find X8s+（ColorOS）覆盖安装、重启广播与闹钟恢复、超级省电模式表现、通知实际响铃与去重


## v1.2.1：HttpOnly cookie 捕获（真机"CASTGC 拿不到"修复）

真机上 CAS 的登录态 cookie 是 HttpOnly 的，`CookieManager.getCookie()` 不一定给得到；而 SSO 已登录时登录页不再出现，人也没机会"再认证一次"补上。

- `LoginActivity` 用 `shouldInterceptRequest` 从 WebView 请求头抄 `Cookie:`（HttpOnly 也在内），并入设备 cookie；
- `Cas.silentTicket()` 不再要求 cookie 名叫 `CASTGC`，只要有 `ca.csu.edu.cn` 的会话 cookie 就试换票；
- 状态栏三态（CASTGC 已在 / CAS 会话 cookie 已在 / 无），登录成功日志会打印捕获结果与 cookie 名字列表；
- 一键登录加 3 秒防连点。

安装包：`dist/csu-checkin-v1.2.1-release.apk`（versionCode 6）。

## v1.3.2：复审又修掉 10 个问题

按"逐文件通读 + 反推失败路径"复审后修的（详见 `docs/05` §12）：

- **P1 最要紧**：CASTGC 失效时，每 2 小时的保活会用账密登录一次（一天最多 12 次）→ 可能把账号顶进图形码/锁定。现在后台**只做静默换票**，连续 2 次失败自动暂停密码登录 6 小时。
- **P3b**：`lastRunDay` 在失败时也写，导致"时间窗结束复查"永远认为今天已打卡、**永不提醒** → 改用 `lastOkToday`。
- P2 解锁补跑越界、P3 复查时刻写死 21:30、P4 `casCookies` 并发、P5 打开 App 补打不看 token、P6 范围校验被丢弃、P7 `dkdz` 为空、P8 日志并发丢行、P9 立即打卡无重入保护、P10 补 `USE_EXACT_ALARM`。
- 单测 20 个仍全通过；debug 2,449,175 B / release 1,787,368 B。

安装包：`dist/csu-checkin-v1.4.0-release.apk`（versionCode 9）。

## v1.3.1：补上 `SCHEDULE_EXACT_ALARM`（真机第二天的真正元凶）

`AndroidManifest.xml` 一直没声明 `android.permission.SCHEDULE_EXACT_ALARM`。Android 12+ 没有它时 `canScheduleExactAlarms()` 恒为 false，`setExactAndAllowWhileIdle` 直接抛 `SecurityException`，全部降级成 `setAndAllowWhileIdle`——系统可以把闹钟推迟几小时，于是"第二天什么都没发生"。

- 声明 `SCHEDULE_EXACT_ALARM`（`setAlarmClock` 与 `setExactAndAllowWhileIdle` 才能精确）；
- 装机后到"手机设置"面板点开"精确闹钟 → 允许设定闹钟和提醒"；
- 顺带加一层兜底：**当天时间窗内打开 App 且还没打卡，就立刻自动补一次**（日志："窗口内且今天还没打卡：自动补一次"）。

安装包：`dist/csu-checkin-v1.3.1-release.apk`（versionCode 8）。

## v1.3.0：把"第二天没自动打卡"这条链路补硬

真机反馈：第一天登录 + 打卡成功、捕获了 CASTGC，第二天却一整天没动静，打开 App 显示登录过期。定位到三个叠加原因，逐个修掉：

- **不再把唯一的执行机会交给 WorkManager**：闹钟到点后直接 `startForegroundService`（新增 `RunService`）执行打卡/续期，前台服务跑完即退；只有系统禁止后台起服务时才退回 WorkManager；
- **`setAlarmClock` 调度**：比 `setExactAndAllowWhileIdle` 更抗 Doze 与产线省电（代价是状态栏闹钟图标）；
- **一天三个打卡闹钟**：时间窗三等分，各自按日期种子随机，第一次失败后面还有两次；`nextSlots` 跨天补齐；
- **保活从 6 小时缩到 2 小时**：CAS 的 TGT 是空闲超时，太久不活动会被回收；
- **持久日志（最近 120 行）+ 状态栏"上次续期"+ 新增"立即续期"按钮**：失败不再只靠一闪而过的通知，事后能看出卡在哪一步。

安装包：`dist/csu-checkin-v1.3.1-release.apk`（versionCode 7）。自查方法与"最后一行日志 → 含义"对照表见 `docs/05` §11。

## v1.2.0：会话自动续期（不用每天手动登录）

平台签发的 JWT 只到当天 24:00，但 App 手里有 `CASTGC`（CAS 服务端会话票，登录时开了 `rememberMe`），可以静默换票换新 token：

- **每天"时间窗开始前 20 分钟"** 一个精确闹钟跑 `REFRESH`：用 CASTGC 换票 → `login-other` → 新 token，打卡时不再需要登录；
- **每 6 小时** 一个 `RefreshWorker` 保活：token 过期也无所谓，顺带把 CASTGC 的空闲计时推后；
- 续期失败（CASTGC 被作废或被要求二次认证）才弹高优先级通知"会话过期，需要重新认证"，点通知直接进登录页，同一天最多提醒一次；
- 状态栏新增 **续期凭据：CASTGC 已在/无**，以及"打卡 HH:mm · 续期 HH:mm"；
- `onResume` 会重新布防闹钟：清过后台、覆盖安装、改过时间窗后打开一次 App 就回到正轨。

**不需要常驻后台**：打卡时被唤醒 20–40 秒（前台服务 `dataSync`）后退出；从最近任务划掉不影响已排的闹钟；重启手机由 `BootReceiver` 重新布防；只有"设置里强行停止"会取消闹钟，再打开一次 App 即恢复。详见 `docs/05` §8–§9。

安装包：`dist/csu-checkin-v1.3.1-release.apk`（versionCode 5）。

## v1.1.2：DES 密钥改用 `casual`（按 H5 快照核对后修正）

用户把 `https://zhxg.csu.edu.cn/znzhxgpt_h5/` 的首页与"校内住宿打卡"页在浏览器里另存为快照（放在 `docs/*.html` + `docs/*_files/`），据此把打卡协议的三方一致性核对完（详见 `docs/04-协议笔记.md` §8）：

- **路由**：无 token 且 URL 不带 `uid|lzc|token|casual|number` → `#/pages/login/entry`；带这些参数就是 CAS 回跳，进 `#/pages/login/myindex` 换 token。与仓库四步同构。
- **请求头**：`Authorization` 与 `token` 同值、`deviceType:4`、`AppCode:znzhxgpt`、`Content-Type: application/json; charset=utf-8`；`401` 或 `errorCode === "UNAUTHORIZED_LOGIN"` 视为需要重新登录。
- **接口与入参**：`queryKqDkbc` / `jcqqwzsjsfndk` 用 `{paramsData:{…}}` 包装，`xspadk` **顶格** `{jd,wd,dkbc,dkdz}`；响应字段 `kdk/bkyy/sfydk/dkbc/dksjfw/canDk/pcMi/fwMi/yxMc/bxwz` 与 App 一致。
- **密钥（本次修正点）**：H5 的 `postDes` 用 `uni.getStorageSync("casual")` 做 DES-ECB/PKCS7 密钥，而 `casual` 是登录时**客户端自己生成的 16 位 `caasual`** 写进 storage 的（`uni.setStorageSync("casual", queryParams.caasual)`）。JWT 里的 `user_info.userToken` 不参与 H5 的对称加密。仓库 `auth.py` 写的是 `_jwt_user_token(token) or casual`，两者相等时无感、不等时就解不开密文。
- **改法**：`Cas.loginOther()` 现在返回 `Session(token, casual, name, sid, userToken)`；`Api.post()` 先用 `casual` 加密，只有服务端回 400/401/403/500 才换 `userToken` 再试一次，成功后锁定该密钥，日志打印 `DES 密钥：casual / userToken`，方便一眼判断服务端认哪一个。

安装包：`dist/csu-checkin-v1.1.2-release.apk`（versionCode 4）。

## v1.1.1：真机反馈的两个问题（已修）

真机（OPPO Find X8s+ / ColorOS）首轮测试暴露两个问题，v1.1.1 针对它们改了登录链路：

**问题 1：进入 CAS 登录页后不自动登录，还要人工输账密。**

原来登录页刻意不碰密码框（"由人输入"）。现在 `LoginActivity` 在页面加载完成后注入脚本自动登录，只点**一次**，且页面已显示错误提示（密码错 / 图形码）时不再自动提交，避免连续失败三次把账号顶进图形码。二次认证页没有密码框，脚本自然跳过，仍由人完成。

这个主题的 DOM 有个坑：首屏 `#loginViewDiv` 是空的、由 JS 渲染出"账号密码登录 / 手机动态码登录"入口；真正的账密表单藏在 `#pwdLoginDiv`（`display:none`）里的 `#pwdFromId`，而 `document.getElementById('username')` 拿到的是隐藏的**手机号登录**表单里同名元素（页面里 `username`、`login_submit` 各有两份）。所以脚本不是"往 #username 里塞值"，而是先找**可见的** `input[type=password]`；找不到就点"账号密码 / 密码登录"入口，700 ms 后重试（最多 5 轮），然后在同一 `form` 内填账号密码并点它自己的提交按钮。

**问题 2：完成一次认证后再点"一键登录"，网页 0.x 秒就退回，日志报 `票据换取 uid/lzc 失败（HTTP 302，页面结构可能已变更）`。**

两个原因叠在一起：

1. `caslogin_h5.jsp?ticket=` 这一步服务端可能先 302 再渲染带 `uid/lzc` 的页面。仓库的 Python 版用 `requests.get`（默认跟随重定向），而安卓版当初只发单个 GET 且 `instanceFollowRedirects=false`，于是把 302 误判成"页面结构已变更"。v1.1.1 给 `Http` 加了 `requestFollowing()`（最多 5 跳、逐跳吸收 Set-Cookie），`Cas.exchange()` 改用它，失败时错误信息会带完整重定向链。
2. 票据是**一次性**的：WebView 拿到 ticket 的同时会话已经建立，再单独拿这张票去换经常已被消耗。v1.1.1 改成三级兜底 `Cas.resumeOrLogin()`：① 先用 WebView 留下的 `CASTGC` **静默续票**（最稳，不动那张票）→ ② 再用截获的 ticket → ③ 最后才用账号密码。App 日志会逐条打印每一级的失败原因。

安装包：`dist/csu-checkin-v1.1.2-release.apk`。覆盖安装即可，不需要卸载。
