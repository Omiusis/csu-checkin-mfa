package cn.edu.csu.checkin

import android.content.Context
import android.webkit.WebSettings

/** 配置与运行状态的持久化（SharedPreferences）。 */
class Store(ctx: Context) {

    private val app = ctx.applicationContext
    private val sp = app.getSharedPreferences("csu_checkin", Context.MODE_PRIVATE)
    private val secrets = SecretStore(app, sp)

    init {
        secrets.migrateAll()
    }

    var username: String
        get() = secrets.get(K_USER) ?: ""
        set(v) = secrets.put(K_USER, v)

    /** 由 Android Keystore 加密保存，应用不保存可导出的密钥。 */
    var password: String
        get() = secrets.get(K_PASS) ?: ""
        set(v) = secrets.put(K_PASS, v)

    var token: String
        get() = secrets.get(K_TOKEN) ?: ""
        set(v) = secrets.put(K_TOKEN, v)

    var casual: String
        get() = secrets.get(K_CASUAL) ?: ""
        set(v) = secrets.put(K_CASUAL, v)

    var name: String
        get() = secrets.get(K_NAME) ?: ""
        set(v) = secrets.put(K_NAME, v)

    var lng: Double
        get() = secrets.get(K_LNG)?.toDoubleOrNull() ?: 0.0
        set(v) = secrets.put(K_LNG, v.toString())

    var lat: Double
        get() = secrets.get(K_LAT)?.toDoubleOrNull() ?: 0.0
        set(v) = secrets.put(K_LAT, v.toString())

    var coord: String
        get() = sp.getString(K_COORD, "gcj02") ?: "gcj02"
        set(v) = sp.edit().putString(K_COORD, v).apply()

    /** 打卡时围绕基准点的随机漂移半径（米）；0 表示固定坐标。 */
    var driftRadiusM: Double
        get() = sp.getFloat(K_DRIFT_RADIUS, 100f).toDouble().coerceIn(0.0, 1000.0)
        set(v) = sp.edit().putFloat(K_DRIFT_RADIUS, v.toFloat().coerceIn(0f, 1000f)).apply()

    var dklb: String
        get() = sp.getString(K_DKLB, "PA") ?: "PA"
        set(v) = sp.edit().putString(K_DKLB, v).apply()

    var dkdz: String
        get() = sp.getString(K_DKDZ, "") ?: ""
        set(v) = sp.edit().putString(K_DKDZ, v).apply()

    var centerLng: Double
        get() = secrets.get(K_CLNG)?.toDoubleOrNull() ?: 0.0
        set(v) = secrets.put(K_CLNG, v.toString())

    var centerLat: Double
        get() = secrets.get(K_CLAT)?.toDoubleOrNull() ?: 0.0
        set(v) = secrets.put(K_CLAT, v.toString())

    val hasCenter: Boolean
        get() = centerLng != 0.0 && centerLat != 0.0

    fun clearCenter() {
        secrets.remove(K_CLNG)
        secrets.remove(K_CLAT)
    }

    /** CAS cookie 快照（JSON）；设备信任的 MULTIFACTOR_BROWSER_FINGERPRINT 就在这里。 */
    var deviceJson: String
        get() = secrets.get(K_DEVICE) ?: ""
        set(v) = secrets.put(K_DEVICE, v)

    /**
     * 与校园 CAS 交互时使用的 User-Agent。
     *
     * 设备信任的真正键是 cookie `MULTIFACTOR_BROWSER_FINGERPRINT` 的值（服务端只认它）；
     * UA 保持一致只是为了少一个变量，换 UA 并不会让指纹失效。
     */
    var ua: String
        get() = sp.getString(K_UA, "") ?: ""
        set(v) = sp.edit().putString(K_UA, v).apply()

    fun ensureUa(): String {
        if (ua.isBlank()) {
            ua = try {
                WebSettings.getDefaultUserAgent(app)
            } catch (e: Exception) {
                Http.UA
            }
        }
        return ua
    }

    var autoEnabled: Boolean
        get() = sp.getBoolean(K_AUTO, false)
        set(v) = sp.edit().putBoolean(K_AUTO, v).apply()

    /** 上次因为"需要重新认证"弹通知的日期（yyyy-MM-dd），用于同一天去重。 */
    var authAlertDay: String
        get() = sp.getString(K_AUTH_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_AUTH_DAY, v).apply()

    /** "自动打卡未开启"的提醒弹过的日期（每天最多弹一次）。 */
    var autoRemindDay: String
        get() = sp.getString(K_AUTO_REMIND_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_AUTO_REMIND_DAY, v).apply()

    /** "自动抓取桌面当玻璃底"提示过的日期（每天最多一次）。 */
    var captureAskDay: String
        get() = sp.getString(K_CAPTURE_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_CAPTURE_DAY, v).apply()

    /** 明暗模式：0 跟随系统 / 1 浅色 / 2 深色。 */
    var themeMode: Int
        get() = sp.getInt(K_THEME_MODE, ThemeMode.FOLLOW)
        set(v) = sp.edit().putInt(K_THEME_MODE, v).apply()

    /** v1.14.0：系统壁纸模式（窗口透出桌面壁纸，支持时由系统做跨窗口模糊）。默认关。 */
    var glassWallpaper: Boolean
        get() = sp.getBoolean("glass_wallpaper_v114", false)
        set(v) = sp.edit().putBoolean("glass_wallpaper_v114", v).apply()

    /** 陀螺仪光影（v1.15.0）：倾斜手机时玻璃高光跟着动。默认开。 */
    var glassTilt: Boolean
        get() = sp.getBoolean("glass_tilt_v115", true)
        set(v) = sp.edit().putBoolean("glass_tilt_v115", v).apply()

    /** 玻璃强度倍数（v1.15.0）：0.6 / 0.8 / 1.0 / 1.25 / 1.5。 */
    var glassStrength: Float
        get() = sp.getFloat("glass_strength_v115", 1f).coerceIn(0.3f, 2f)
        set(v) = sp.edit().putFloat("glass_strength_v115", v).apply()

    /** 背景效果：true = 真实桌面壁纸毛玻璃，false = 渐变色。 */
    var wallpaperBg: Boolean
        get() = sp.getBoolean(K_WALLPAPER_BG, true)
        set(v) = sp.edit().putBoolean(K_WALLPAPER_BG, v).apply()

    /**
     * 背景模式 2：真·系统模糊。窗口用 `FLAG_BLUR_BEHIND` + `setBackgroundBlurRadius`，
     * 由系统合成器模糊**我们窗口后面的真实桌面**（图标、动态壁纸都能透过来）。
     * 只有 Android 12+ 且系统开启跨窗口模糊时才生效，见 MainActivity.applyBackgroundMode()。
     */
    var realBlur: Boolean
        get() = sp.getBoolean(K_REAL_BLUR, false)
        set(v) = sp.edit().putBoolean(K_REAL_BLUR, v).apply()

    /**
     * 系统模糊是否通过了一次性自检（用户确认"能看到模糊"）。
     * 未通过时不把窗口设成全透明，而是保留 20% 不透明度的壁纸垫底，避免纯黑。
     */
    var systemBlurVerified: Boolean
        get() = sp.getBoolean(K_BLUR_VERIFIED, false)
        set(v) = sp.edit().putBoolean(K_BLUR_VERIFIED, v).apply()

    /** 用户自己选的一张图（内容 URI）：壁纸取不到时用它做模糊背景。 */
    /** 背景图路径（清空 = 用渐变）。只给页面背景用，卡片永远不读它。 */
    var bgImage: String
        get() = sp.getString("bg_image", "") ?: ""
        set(v) = sp.edit().putString("bg_image", v).apply()

    var customBg: String
        get() = sp.getString(K_CUSTOM_BG, "") ?: ""
        set(v) = sp.edit().putString(K_CUSTOM_BG, v).apply()

    /** 三选一背景模式的只读视图：2=系统模糊 / 0=壁纸毛玻璃 / 1=渐变色。 */
    val bgMode: Int
        get() = when {
            realBlur && systemBlurVerified -> 2
            wallpaperBg -> 0
            else -> 1
        }

    /** 上次因为“没有 CAS 会话、自动打卡必然失败”弹通知的日期，同一天只提醒一次。 */
    var noCookieAlertDay: String
        get() = sp.getString(K_NOCOOKIE_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_NOCOOKIE_DAY, v).apply()

    /** 上次静默续期的时间/结果，用来告诉用户"续期到底有没有跑"。 */
    var lastRefreshAt: Long
        get() = sp.getLong(K_REFRESH_AT, 0L)
        set(v) = sp.edit().putLong(K_REFRESH_AT, v).apply()

    var lastRefreshOk: Boolean
        get() = sp.getBoolean(K_REFRESH_OK, false)
        set(v) = sp.edit().putBoolean(K_REFRESH_OK, v).apply()

    /** 连续续期失败次数：用于“别把一次网络抖动当成会话失效”。 */
    var refreshFails: Int
        get() = sp.getInt(K_REFRESH_FAILS, 0)
        set(v) = sp.edit().putInt(K_REFRESH_FAILS, v).apply()

    /** 服务端打卡时段（分钟，-1 = 还不知道）。从 queryDkbc 的 dksjfw 学到。 */
    var serverWinStartMin: Int
        get() = sp.getInt(K_SRV_START, -1)
        set(v) = sp.edit().putInt(K_SRV_START, v).apply()

    var serverWinEndMin: Int
        get() = sp.getInt(K_SRV_END, -1)
        set(v) = sp.edit().putInt(K_SRV_END, v).apply()

    /** "闹钟被系统清掉、已自动重排"通知的日期去重。 */
    var alarmAlertDay: String
        get() = sp.getString(K_ALARM_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_ALARM_DAY, v).apply()

    /**
     * 从服务端返回的时段字符串（如 "20:00-23:30"）学习真实可打卡时段。
     *
     * 为什么必须学：App 里的"时间窗"只是**我们想跑的时间**，学校真正的打卡窗口是另一个区间
     * （实测 20:00-23:30）。过去只用用户时间窗排期，19:52 这种点会直接撞上"不在打卡时段"。
     *
     * @return true 表示这次学到或更新了值（调用方据此重排闹钟）。
     */
    fun learnServerWindow(text: String): Boolean {
        val m = Regex("(\\d{1,2}):(\\d{2})\\s*[-—~至]\\s*(\\d{1,2}):(\\d{2})").find(text) ?: return false
        val start = m.groupValues[1].toInt() * 60 + m.groupValues[2].toInt()
        val end = m.groupValues[3].toInt() * 60 + m.groupValues[4].toInt()
        if (start !in 0..1439 || end !in 0..1439 || end <= start) return false
        if (serverWinStartMin == start && serverWinEndMin == end) return false
        serverWinStartMin = start
        serverWinEndMin = end
        return true
    }

    var lastRefreshMsg: String
        get() = sp.getString(K_REFRESH_MSG, "") ?: ""
        set(v) = sp.edit().putString(K_REFRESH_MSG, v).apply()

    var lastRunAt: Long
        get() = sp.getLong(K_LAST_AT, 0L)
        set(v) = sp.edit().putLong(K_LAST_AT, v).apply()

    var lastResult: String
        get() = sp.getString(K_LAST, "") ?: ""
        set(v) = sp.edit().putString(K_LAST, v).apply()

    /** 最近一次结果的类型（见 [CheckinFlow.Kind]），卡片与通知据此分级。 */
    var lastKind: String
        get() = sp.getString(K_LAST_KIND, "") ?: ""
        set(v) = sp.edit().putString(K_LAST_KIND, v).apply()

    /** 最近一次真正执行过的日期（yyyy-MM-dd），用于"今天是否已经跑过"。 */
    var lastRunDay: String
        get() = sp.getString(K_LAST_DAY, "") ?: ""
        set(v) = sp.edit().putString(K_LAST_DAY, v).apply()

    /** 下一次计划执行的时间戳（毫秒），只用于展示。 */
    var nextPlanAt: Long
        get() = sp.getLong(K_NEXT_AT, 0L)
        set(v) = sp.edit().putLong(K_NEXT_AT, v).apply()

    /** 自动打卡时间窗：起点，自午夜起的分钟数（默认 19:30）。 */
    var winStartMin: Int
        get() = sp.getInt(K_WIN_START, 19 * 60 + 30)
        set(v) = sp.edit().putInt(K_WIN_START, v).apply()

    /** 自动打卡时间窗：终点（默认 21:00）。 */
    var winEndMin: Int
        get() = sp.getInt(K_WIN_END, 21 * 60)
        set(v) = sp.edit().putInt(K_WIN_END, v).apply()

    /** 连续失败次数；达到阈值就停止自动重试，避免把账号顶进图形码状态。 */
    var failStreak: Int
        get() = sp.getInt(K_FAIL_STREAK, 0)
        set(v) = sp.edit().putInt(K_FAIL_STREAK, v).apply()

    /** 密码登录连续失败次数（成功一次即清零）。 */
    var passwordFails: Int
        get() = sp.getInt(K_PWD_FAILS, 0)
        set(v) = sp.edit().putInt(K_PWD_FAILS, v).apply()

    /** 密码登录被暂停到的时间点（毫秒）；到点前只用 CASTGC 静默续期，不再试密码。 */
    var passwordBlockUntil: Long
        get() = sp.getLong(K_PWD_BLOCK, 0L)
        set(v) = sp.edit().putLong(K_PWD_BLOCK, v).apply()

    /** 今天是否已经成功（含"今日已打卡"）。 */
    val lastOkToday: Boolean
        get() = okOn(dayKey())

    /** 指定日期（yyyy-MM-dd）当天是否真的打卡成功过。 */
    fun okOn(day: String): Boolean = day.isNotBlank() && (sp.contains("success.$day") ||
        (lastRunDay == day && (lastKind == "OK" || lastKind == "ALREADY")))

    val conflictToday: Boolean get() = lastRunDay == dayKey() && lastOkToday &&
        lastKind != "OK" && lastKind != "ALREADY"

    fun successSummary(): String {
        val at = sp.getLong("success.${dayKey()}", lastRunAt)
        return "${SchoolTime.hhmm(at)} 有成功记录" + if (conflictToday) "，后续请求异常，请核对学校页面" else "（北京时间）"
    }

    /** 按北京时间保留七天的首次成功时间，兼容升级前的最后一次成功。 */
    fun recordOutcome(r: CheckinFlow.Result, now: Long) = synchronized(Store::class.java) {
        val day = dayKey(now)
        val oldest = dayKey(now - 6 * 86400000L)
        val edit = sp.edit()
        val previous = lastRunDay
        if (previous in oldest..day && !sp.contains("success.$previous") && okOn(previous)) {
            edit.putLong("success.$previous", lastRunAt)
        }
        if (r.ok && !okOn(day)) edit.putLong("success.$day", now)
        sp.all.keys.filter { it.startsWith("success.") && it < "success.$oldest" }.forEach { edit.remove(it) }
        val label = if (r.code.isBlank()) r.title else "${r.title}（${r.code}）"
        edit.putLong(K_LAST_AT, now).putString(K_LAST, "$label：${r.detail}")
            .putString(K_LAST_KIND, r.kind.name).putString(K_LAST_DAY, day).apply()
    }

    /** 旧版本 WorkManager 的 unique work 是否已迁移清理。 */
    var migrated: Boolean
        get() = sp.getBoolean(K_MIGRATED, false)
        set(v) = sp.edit().putBoolean(K_MIGRATED, v).apply()

    /** WebView / CAS 留下的会话票（CASTGC）还在不在——在就能静默续期，不需要再手动登录。 */
    val hasCastgc: Boolean
        get() = !jar().castgc().isNullOrBlank()

    /** 当前 token 是否已过期（无 token 也算过期）。 */
    val tokenExpired: Boolean
        get() {
            if (token.isBlank()) return true
            val exp = Crypto.jwtExp(token)
            if (exp <= 0) return false
            return exp * 1000L <= System.currentTimeMillis()
        }

    /**
     * 日志写到应用私有目录 `files/logs/yyyy-MM-dd.log`，由 [LogStore] 按天滚动、
     * 只保留最近 7 天——既不占空间，也不会像 SP 那样整串重写。
     */
    fun log(line: String) = LogStore.append(app, line)

    fun recentLog(): String = LogStore.recent(app, 300)

    fun clearLog() {
        LogStore.clear(app)
        sp.edit().remove(K_LOG).apply() // 清掉旧版本遗留的 SP 日志
    }

    fun logSize(): String = LogStore.sizeText(app)

    fun logDays(): List<String> = LogStore.days(app)

    /**
     * 自启动（ColorOS 的"允许自启动"）没有可读 API，只能由用户自己确认。
     * 用户点过"标记已设置"之后就不用再一直挂着红色警告了。
     */
    var bootConfirmed: Boolean
        get() = sp.getBoolean(K_BOOT_OK, false)
        set(v) = sp.edit().putBoolean(K_BOOT_OK, v).apply()

    /** 日志迁移只对每个版本做一次（升级说明不该每天刷屏）。 */
    var logMigrationVersion: String
        get() = sp.getString(K_LOG_MIGRATED, "") ?: ""
        set(v) = sp.edit().putString(K_LOG_MIGRATED, v).apply()

    /** 有没有 CAS 侧的会话 cookie（CASTGC 可能被 WebView 藏起来，见 LoginActivity.casCookies）。 */
    val hasCasCookie: Boolean
        get() = !jar().headerFor("ca.csu.edu.cn").isNullOrBlank()

    fun jar(): CookieJar {
        val j = CookieJar()
        j.loadFrom(deviceJson)
        return j
    }

    fun saveJar(j: CookieJar) {
        deviceJson = j.toJson()
    }

    companion object {
        private const val K_AUTH_DAY = "auth_alert_day"
        private const val K_CAPTURE_DAY = "capture_ask_day"
    private const val K_AUTO_REMIND_DAY = "auto_remind_day"
        private const val K_NOCOOKIE_DAY = "no_cookie_alert_day"
        private const val K_REFRESH_AT = "last_refresh_at"
        private const val K_REFRESH_OK = "last_refresh_ok"
        private const val K_REFRESH_MSG = "last_refresh_msg"
        private const val K_REFRESH_FAILS = "refresh_fails"
        private const val K_SRV_START = "server_win_start"
        private const val K_SRV_END = "server_win_end"
        private const val K_ALARM_DAY = "alarm_alert_day"
        private const val K_CUSTOM_BG = "custom_bg"
        private const val K_LOG = "recent_log"
        private const val K_USER = "username"
        private const val K_PASS = "password"
        private const val K_TOKEN = "token"
        private const val K_CASUAL = "casual"
        private const val K_NAME = "name"
        private const val K_LNG = "lng"
        private const val K_LAT = "lat"
        private const val K_COORD = "coord"
        private const val K_DRIFT_RADIUS = "drift_radius_m"
        private const val K_DKLB = "dklb"
        private const val K_DKDZ = "dkdz"
        private const val K_CLNG = "center_lng"
        private const val K_CLAT = "center_lat"
        private const val K_DEVICE = "device"
        private const val K_UA = "ua"
        private const val K_AUTO = "auto"
        private const val K_LAST_AT = "last_at"
        private const val K_LAST = "last_result"
        private const val K_LAST_KIND = "last_kind"
        private const val K_LAST_DAY = "last_day"
        private const val K_NEXT_AT = "next_plan_at"
        private const val K_WIN_START = "win_start_min"
        private const val K_WIN_END = "win_end_min"
        private const val K_FAIL_STREAK = "fail_streak"
        private const val K_PWD_FAILS = "pwd_fails"
        private const val K_PWD_BLOCK = "pwd_block_until"
        private const val K_MIGRATED = "migrated_v2"
        private const val K_BOOT_OK = "boot_confirmed"
        private const val K_LOG_MIGRATED = "log_migrated_version"
        private const val K_THEME_MODE = "theme_mode"
        private const val K_WALLPAPER_BG = "wallpaper_bg"
        private const val K_BLUR_VERIFIED = "system_blur_verified"
        private const val K_REAL_BLUR = "real_blur"
    }
}

/** 北京时间的日期键（yyyy-MM-dd），用于"今天是否已经跑过"。 */
fun dayKey(millis: Long = System.currentTimeMillis()): String = SchoolTime.day(millis)
