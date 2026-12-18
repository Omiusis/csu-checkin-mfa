package cn.edu.csu.checkin

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AppCompatDelegate
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateFormat
import android.transition.ChangeBounds
import android.transition.ChangeClipBounds
import android.transition.Fade
import android.transition.Transition
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.os.CancellationSignal
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputLayout
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import cn.edu.csu.checkin.databinding.ActivityMainBinding
import cn.edu.csu.checkin.databinding.RowPermBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 主界面（Material 3）：状态卡 → 账号 → 位置 → 自动打卡 → 手机设置 → 日志。
 * 高频动作（立即打卡 / 立即续期 / 演练）放在底部常驻操作条，不用滚动。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var b: ActivityMainBinding
    private lateinit var store: Store

    private lateinit var rowNotify: RowPermBinding
    private lateinit var rowBattery: RowPermBinding
    private lateinit var rowAlarm: RowPermBinding
    private lateinit var rowBoot: RowPermBinding

    private val io = Executors.newSingleThreadExecutor()
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())

    // ---- 打卡类别 / 地点：给用户看得懂的选择，而不是让ta去读接口文档 ----
    private val dklbLabels = arrayOf("校内住宿打卡（推荐）", "其他类别…")
    private var dklbCode = "PA"
    private val dkdzLabels = arrayOf("自动（推荐）", "中南大学校本部", "自定义…")
    private var dkdzValue = ""
    // 所有对外显示的时刻都按北京时间（学校时区）；手机在境外时不会错位
    private val fmt = SchoolTime.fmt()
    private val runInFlight = AtomicBoolean(false)

    private var loginInFlight = false
    private var lastLoginAt = 0L
    /** 程序化回填表单时不要触发"改动即保存"。 */
    private var filling = false

    private val userPresent = UserPresentReceiver()
    private var userPresentRegistered = false

    // ---------- Activity Result ----------

    private val loginLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            loginInFlight = false
            onLoginResult(result.resultCode, result.data)
        }

    private val locationPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted.values.any { it }) locate() else toast("没有定位权限，可以手动填经纬度")
            renderStatus()
        }

    /** 选一张本地图片当背景（SAF，不需要任何权限）。 */
    private val pickBgLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            val bmp = contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it) }
            if (bmp != null && Bg.save(this, bmp)) {
                log("背景：已换成你选的图片（${bmp.width}×${bmp.height}）")
                applyBg()
                snack("背景已更新")
            } else {
                log("背景：这张图读不出来（${Bg.lastError ?: "未知"}）")
                snack("这张图读不出来，换一张试试")
            }
        }.onFailure {
            log("背景：打开图片失败（${it.javaClass.simpleName}）")
            snack("打开图片失败")
        }
    }

    private val notifyPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { renderStatus() }

    // ---------- 生命周期 ----------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        // 液态玻璃：内容铺到状态栏/导航栏下面，靠 insets 留出安全区
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        WindowCompat.getInsetsController(window, b.root).isAppearanceLightStatusBars = !GlassTone.isNight(this)
        ViewCompat.setOnApplyWindowInsetsListener(b.root) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            // 键盘弹起时底部操作条要被顶上去，否则"立即打卡"被键盘挡住
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            // 背景层与滚动内容铺满整屏（玻璃底下要有东西可折射）；顶栏玻璃盖住状态栏，底栏浮在导航条上方
            b.appBar.setPadding(bars.left, bars.top, bars.right, 0)
            val lp = b.bottomBar.layoutParams as android.view.ViewGroup.MarginLayoutParams
            lp.leftMargin = dp(12) + bars.left
            lp.rightMargin = dp(12) + bars.right
            lp.bottomMargin = dp(12) + maxOf(bars.bottom, ime.bottom)
            b.bottomBar.layoutParams = lp
            b.scroll.setPadding(bars.left, b.scroll.paddingTop, bars.right, b.scroll.paddingBottom)
            insets
        }
        // 滚动内容从顶栏/底栏玻璃下面穿过：上下留白 = 两条栏的实际高度
        val syncScrollPadding = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val top = b.appBar.height + dp(4)
            val blp = b.bottomBar.layoutParams as android.view.ViewGroup.MarginLayoutParams
            val bottom = b.bottomBar.height + blp.bottomMargin + dp(20)
            if (b.scroll.paddingTop != top || b.scroll.paddingBottom != bottom) {
                b.scroll.post { b.scroll.setPadding(b.scroll.paddingLeft, top, b.scroll.paddingRight, bottom) }
            }
        }
        b.appBar.addOnLayoutChangeListener(syncScrollPadding)
        b.bottomBar.addOnLayoutChangeListener(syncScrollPadding)
        GlassEngine.logger = { msg -> runCatching { log(msg) } }

        store = Store(this)
        GlassMotion.strength = store.glassStrength
        b.scroll.setOnScrollChangeListener { _: android.view.View, _: Int, y: Int, _: Int, oldY: Int ->
            GlassMotion.onScroll(y - oldY, resources.displayMetrics.density)
        }
        store.ensureUa() // 提前在 UI 线程确定 UA，Worker 里不再依赖 WebSettings
        Scheduler.migrate(this)
        Notify.ensureChannels(this)

        buildPermRows()
        wireUi()
        tintedGlass(b.btnRun, 0xD98C1B23.toInt())
        tintedGlass(b.btnRefresh, 0x59B3261E)
        tintedGlass(b.btnDry, 0x1F8C1B23)
        loadForm()
        b.showDetails.setOnClickListener { revealDetails(!b.showDetails.isExpanded()) }
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false)
        registerUserPresent()
        askNotificationPermission()
        seedLog()
        handleIntent(intent)
        applyBg()
        renderStatus()
        syncAppearanceControls()
    }

    /** 染色玻璃按钮：底色来自品牌色，上面一层高光，外圈一层几乎看不见的亮线。 */
    private fun tintedGlass(btn: android.widget.TextView, base: Int, ripple: Int = 0x33FFFFFF) {
        val glass = TintedGlassDrawable(base, resources.displayMetrics.density, 26f)
        val rp = android.content.res.ColorStateList.valueOf(ripple)
        btn.background = android.graphics.drawable.RippleDrawable(rp, glass, null)
        glass.attachHost(btn)
        btn.isClickable = true
    }

    private fun wireUi() {

        b.btnRun.setOnClickListener { runCheckin(dryRun = false) }
        b.btnDry.setOnClickListener { runCheckin(dryRun = true) }
        b.btnRefresh.setOnClickListener { manualRefresh() }
        b.btnLoginWeb.setOnClickListener { startWebLogin() }
        b.btnLocate.setOnClickListener { locate() }

        // 漂移半径是独立配置，不需要先点“立即打卡/保存”才生效；
        // 输入后立即落盘，离开页面时再兜底保存一次，避免重启后回到默认 100 米。
        b.etDriftRadius.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                if (!filling) saveDriftRadiusFromField()
            }
        })
        b.etDriftRadius.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus && !filling) saveDriftRadiusFromField()
        }

        b.groupTheme.setOnCheckedStateChangeListener { _, ids ->
            val m = when (ids.firstOrNull()) {
                R.id.chipLight -> ThemeMode.LIGHT
                R.id.chipDark -> ThemeMode.DARK
                else -> ThemeMode.FOLLOW
            }
            if (m != store.themeMode) {
                store.themeMode = m
                log("界面：明暗模式切换为 ${themeName(m)}")
                AppCompatDelegate.setDefaultNightMode(ThemeMode.toDelegate(m))
            }
        }


        setupOverflow()

        b.chipWinStart.setOnClickListener { pickWindow(start = true) }
        b.chipWinEnd.setOnClickListener { pickWindow(start = false) }

        b.swAuto.setOnCheckedChangeListener { _, checked ->
            if (filling) return@setOnCheckedChangeListener
            if (checked) {
                if (!gateOrExplain(requireAlarm = true, what = "开启自动打卡")) {
                    filling = true
                    b.swAuto.isChecked = false
                    filling = false
                    renderStatus()
                    return@setOnCheckedChangeListener
                }
                Scheduler.enable(this)
                askBatteryExemption()
                log("已开启自动打卡：时间窗内随机时刻执行，精确闹钟优先、WorkManager 兜底")
            } else {
                Scheduler.disable(this)
                log("已关闭自动打卡")
            }
            ReviewWorker.sync(this, store.autoEnabled)
            renderStatus()
            CsuWidget.updateAll(this)
        }

        setupDklb()
        setupDkdz()

        b.groupCoord.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || filling) return@addOnButtonCheckedListener
            val coord = when (checkedId) {
                R.id.btnWgs84 -> "wgs84"
                R.id.btnBd09 -> "bd09"
                else -> "gcj02"
            }
            store.coord = coord
            saveForm()
        }

        b.btnCopyLog.setOnClickListener { copyToClipboard("CSU 打卡 日志", store.recentLog()) }
        b.btnFullLog.setOnClickListener { showLogDialog() }
        b.btnClearLog.setOnClickListener { confirmClearLog() }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent != null) {
            setIntent(intent)
            handleIntent(intent)
        }
    }

    /** 桌面卡片、通知按钮、系统快捷方式都通过 Intent 进来。 */
    private fun handleIntent(i: Intent) {
        when {
            i.getBooleanExtra(EXTRA_OPEN_LOGIN, false) -> startWebLogin()
            i.action == ACTION_SHORTCUT_RUN -> runCheckin(dryRun = false, source = "快捷方式")
            i.action == ACTION_SHORTCUT_LOGIN -> startWebLogin()
        }
        i.action = null
        i.removeExtra(EXTRA_OPEN_LOGIN)
    }

    override fun onPause() {
        GlassMotion.stop()
        if (!filling) saveDriftRadiusFromField()
        if (b.details.visibility == View.VISIBLE) revealDetails(false, animate = false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        PowerTrace.sample(this, "返回前台")
        runCatching { GlassMotion.start(this, store.glassTilt) }
        applyBg()
        // 打开 App 时重新布防：清过后台、覆盖安装、改过时间窗后，闹钟都能立刻回到正轨
        ReviewWorker.sync(this, store.autoEnabled)
        // 先体检（用上一次的排期判断“到点却没跑”），再重排——顺序反了就看不出漏跑
        val alarmProblem = runCatching { Scheduler.audit(this, store) }.getOrNull()
        runCatching { if (store.autoEnabled) Scheduler.scheduleNext(this, store) }
        if (alarmProblem != null) {
            log("布防检查：$alarmProblem")
            snack("布防检查：$alarmProblem")
        }
        renderStatus()
        remindIfAutoOff()
        CsuWidget.updateAll(this)
        catchUpIfNeeded()
    }

    override fun onDestroy() {
        if (userPresentRegistered) {
            runCatching { unregisterReceiver(userPresent) }
            userPresentRegistered = false
        }
        io.shutdown()
        super.onDestroy()
    }

    /**
     * 自动打卡没开时：排上"每天提醒"闹钟，并在当天第一次打开时弹一次说明。
     * 用户最怕的就是"以为它在自动跑，其实开关没开"。
     */
    private fun remindIfAutoOff() {
        if (store.autoEnabled) return
        // 还没登录过就不打扰：先让用户把账号和一键登录做完
        if (store.token.isBlank() && store.username.isBlank()) return
        runCatching { Scheduler.scheduleNudge(this, store) }
        val today = dayKey()
        if (store.autoRemindDay == today) return
        log("提醒：自动打卡未开启（已排每日提醒；手动「立即打卡」仍然可用）")
        MaterialAlertDialogBuilder(this)
            .setTitle("自动打卡还没有开启")
            .setMessage(
                "现在 App 只会在你手动点「立即打卡」时执行，不会自己打卡。\n\n" +
                        "打开下面的「自动打卡」开关，App 才会在时间窗内自动执行；" +
                        "如果开关打不开，说明「手机设置」里还有权限没给。"
            )
            .setPositiveButton("去开启") { _, _ ->
                // swAuto.top 只是它在卡片里的位置；换算到滚动内容坐标，再扣掉顶栏玻璃的留白
                val r = android.graphics.Rect()
                b.swAuto.getDrawingRect(r)
                b.scroll.offsetDescendantRectToMyCoords(b.swAuto, r)
                val y = (r.top + b.scroll.scrollY - b.scroll.paddingTop - dp(12)).coerceAtLeast(0)
                b.scroll.smoothScrollTo(0, y)
                snack("把「自动打卡」开关打开即可")
            }
            .setNegativeButton("稍后", null)
            .show()
        // 对话框真的弹出来之后才记账，避免 show 失败后当天再也不提醒
        store.autoRemindDay = today
    }

    // ---------- 表单 ----------

    private fun loadForm() {
        filling = true
        b.etUser.setText(store.username)
        // 不把已保存密码回填到输入框；留空保存时保留原密码。
        b.etPass.setText("")
        setPasswordHint(store.password.isNotEmpty())
        if (store.lng != 0.0) b.etLng.setText(String.format(Locale.US, "%.6f", store.lng))
        if (store.lat != 0.0) b.etLat.setText(String.format(Locale.US, "%.6f", store.lat))
        b.etDriftRadius.setText(
            if (store.driftRadiusM == store.driftRadiusM.toLong().toDouble())
                store.driftRadiusM.toLong().toString()
            else String.format(Locale.US, "%.1f", store.driftRadiusM)
        )
        dklbCode = store.dklb.ifBlank { "PA" }
        b.etDklb.setText(labelOfDklb(dklbCode), false)
        dkdzValue = store.dkdz
        b.etDkdz.setText(labelOfDkdz(dkdzValue), false)
        b.swAuto.isChecked = store.autoEnabled
        when (store.coord) {
            "wgs84" -> b.groupCoord.check(R.id.btnWgs84)
            "bd09" -> b.groupCoord.check(R.id.btnBd09)
            else -> b.groupCoord.check(R.id.btnGcj02)
        }
        filling = false
        renderWindow()
    }

    private fun renderWindow() {
        b.chipWinStart.text = "开始 " + hhmm(store.winStartMin)
        b.chipWinEnd.text = "结束 " + hhmm(store.winEndMin)
    }

    private fun hhmm(minuteOfDay: Int): String =
        String.format(Locale.CHINA, "%02d:%02d", minuteOfDay / 60, minuteOfDay % 60)

    private fun saveForm(): Boolean {
        val user = b.etUser.text?.toString()?.trim().orEmpty()
        if (user.isEmpty()) {
            snack("请填写学号")
            return false
        }
        val lng = b.etLng.text?.toString()?.trim()?.toDoubleOrNull()
        val lat = b.etLat.text?.toString()?.trim()?.toDoubleOrNull()
        if (lng != null && (lng < -180 || lng > 180)) {
            snack("经度不合法")
            return false
        }
        if (lat != null && (lat < -90 || lat > 90)) {
            snack("纬度不合法")
            return false
        }
        val coord = when (b.groupCoord.checkedButtonId) {
            R.id.btnWgs84 -> "wgs84"
            R.id.btnBd09 -> "bd09"
            else -> "gcj02"
        }
        val drift = b.etDriftRadius.text?.toString()?.trim()?.toDoubleOrNull()
        if (drift == null || drift < 0.0 || drift > 1000.0) {
            snack("漂移半径需在 0 到 1000 米之间")
            return false
        }
        try {
            store.username = user
            val newPassword = b.etPass.text?.toString().orEmpty()
            if (newPassword.isNotEmpty()) {
                store.password = newPassword
                b.etPass.setText("")
                setPasswordHint(true)
            }
            store.lng = lng ?: 0.0
            store.lat = lat ?: 0.0
            store.coord = coord
            store.driftRadiusM = drift
            store.dklb = dklbCode.ifBlank { "PA" }
            store.dkdz = dkdzValue
        } catch (t: Throwable) {
            log("保存失败：${t.javaClass.simpleName}")
            snack("保存失败：凭据存储异常，请重试")
            return false
        }
        return true
    }

    /** 仅保存漂移半径：填了合法数值就立即写入 SharedPreferences，不依赖其他表单项。 */
    private fun saveDriftRadiusFromField(): Boolean {
        val v = b.etDriftRadius.text?.toString()?.trim()?.toDoubleOrNull() ?: return false
        if (v < 0.0 || v > 1000.0) return false
        if (store.driftRadiusM != v) store.driftRadiusM = v
        return true
    }

    // ---------- 状态渲染 ----------

    /**
     * 背景（v1.14.0）：背景层显示**清晰**原图（或网格渐变），玻璃自己实时模糊它背后那一块。
     * 解码在后台线程；系统壁纸模式下背景层透明，交给系统合成器做跨窗口模糊。
     */
    private fun applyBg() {
        applyWallpaperMode(store.glassWallpaper)
        if (store.glassWallpaper) return
        if (store.bgImage.isBlank()) {
            b.bgLayer.showPhoto(null)
            return
        }
        Bg.peekSharp()?.let { b.bgLayer.showPhoto(it); return }
        Bg.loadAsync(this, resources.displayMetrics.widthPixels) { bmp ->
            if (isFinishing || isDestroyed) return@loadAsync
            if (bmp == null) log("[失败] 背景：读取失败（${Bg.lastError ?: "未知"}），已回退网格渐变")
            b.bgLayer.showPhoto(bmp)
        }
    }

    private var blurListener: java.util.function.Consumer<Boolean>? = null

    /** 系统壁纸模式：窗口透出桌面壁纸；系统支持跨窗口模糊就让合成器模糊它，否则加一层雾面兜底。 */
    private fun applyWallpaperMode(on: Boolean) {
        val wasOn = b.bgLayer.wallpaperMode
        if (!on && !wasOn) return
        b.bgLayer.setWallpaper(on)
        if (on) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            if (Build.VERSION.SDK_INT >= 31) {
                val apply = java.util.function.Consumer<Boolean> { enabled ->
                    window.setBackgroundBlurRadius(if (enabled) dp(60) else 0)
                    window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(wallpaperFog(enabled)))
                }
                if (blurListener == null) {
                    blurListener = apply
                    runCatching { windowManager.addCrossWindowBlurEnabledListener(mainExecutor, apply) }
                        .onFailure { apply.accept(false) }
                }
            } else {
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(wallpaperFog(false)))
            }
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            if (Build.VERSION.SDK_INT >= 31) {
                blurListener?.let { runCatching { windowManager.removeCrossWindowBlurEnabledListener(it) } }
                blurListener = null
                window.setBackgroundBlurRadius(0)
            }
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(
                if (GlassTone.isNight(this)) 0xFF140C10.toInt() else 0xFFF6EEF3.toInt()))
        }
        GlassCardView.refreshAll()
        GlassAppBar.refreshAll()
        GlassBottomBar.refreshAll()
    }

    private fun wallpaperFog(blurOn: Boolean): Int {
        val night = GlassTone.isNight(this)
        return when {
            blurOn && night -> 0x66000000
            blurOn -> 0x40FFFFFF
            night -> 0x99000000.toInt()
            else -> 0x80FFFFFF.toInt()
        }
    }

    private fun toggleWallpaperMode() {
        val on = !store.glassWallpaper
        store.glassWallpaper = on
        applyBg()
        if (on) {
            val st = GlassEngine.crossWindowBlur(this)
            log("背景：系统壁纸模式已开启（跨窗口模糊：$st）")
            snack(if (st == "支持") "已透出桌面壁纸，系统模糊已开启" else "已透出桌面壁纸；本机未开启系统模糊，改用雾面")
        } else {
            log("背景：已退出系统壁纸模式")
            snack("已恢复应用内背景")
        }
    }

    private fun setPasswordHint(hasSaved: Boolean) {
        val layout = b.etPass.parent as? TextInputLayout ?: return
        layout.hint = getString(if (hasSaved) R.string.password_saved_hint else R.string.label_password)
    }

    private var detailsTransition: Transition? = null

    /**
     * 账号与位置区域展开/收起：平台 Transition 负责高度与透明度过渡，
     * 结束后再让玻璃层重算底图，避免动画期间出现硬切和旧模糊区域。
     */
    private fun revealDetails(show: Boolean, animate: Boolean = true) {
        if (b.details.visibility == (if (show) View.VISIBLE else View.GONE) &&
            b.showDetails.isExpanded() == show) return
        b.showDetails.setExpanded(show, animate)
        if (!show) {
            b.etPass.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            b.details.clearFocus()
            WindowCompat.getInsetsController(window, b.root).hide(WindowInsetsCompat.Type.ime())
        }
        if (show) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        detailsTransition?.let { runCatching { TransitionManager.endTransitions(b.scroll) } }
        val canAnimate = animate && android.animation.ValueAnimator.areAnimatorsEnabled() && b.scroll.isLaidOut
        if (canAnimate) {
            val set = TransitionSet().apply {
                addTransition(ChangeBounds())
                addTransition(Fade())
                addTransition(ChangeClipBounds())
                duration = 240L
                interpolator = FastOutSlowInInterpolator()
            }
            set.addListener(object : Transition.TransitionListener {
                override fun onTransitionStart(transition: Transition) {}
                override fun onTransitionEnd(transition: Transition) {
                    detailsTransition = null
                    refreshGlass()
                }
                override fun onTransitionCancel(transition: Transition) {
                    detailsTransition = null
                    refreshGlass()
                }
                override fun onTransitionPause(transition: Transition) {}
                override fun onTransitionResume(transition: Transition) {}
            })
            detailsTransition = set
            TransitionManager.beginDelayedTransition(b.scroll, set)
        }
        b.details.visibility = if (show) View.VISIBLE else View.GONE
        if (!canAnimate) refreshGlass()
        if (show) {
            b.scroll.post {
                if (!isFinishing) {
                    val r = android.graphics.Rect()
                    b.details.getDrawingRect(r)
                    b.scroll.offsetDescendantRectToMyCoords(b.details, r)
                    val y = (r.top + b.scroll.scrollY - b.scroll.paddingTop - dp(8)).coerceAtLeast(0)
                    b.scroll.smoothScrollTo(0, y)
                }
            }
        }
    }

    private fun refreshGlass() {
        GlassCardView.refreshAll()
        GlassAppBar.refreshAll()
        GlassBottomBar.refreshAll()
    }

    private fun setupOverflow() {
        val size = (48 * resources.displayMetrics.density).toInt()
        val btn = android.widget.ImageButton(this)
        btn.setImageResource(R.drawable.ic_more)
        btn.background = null
        btn.contentDescription = "更多"
        btn.layoutParams = androidx.appcompat.widget.Toolbar.LayoutParams(size, size, android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL)
        btn.setOnClickListener { showFrostMenu(btn) }
        b.toolbar.addView(btn)
    }

    private fun toggleTilt() {
        store.glassTilt = !store.glassTilt
        val on = runCatching { GlassMotion.start(this, store.glassTilt) }.getOrDefault(false)
        log(if (store.glassTilt) {
            if (on) "[成功] 陀螺仪光影已打开" else "[失败] 陀螺仪光影：本机没有重力/加速度传感器"
        } else "界面：陀螺仪光影已关闭")
    }

    private val strengthSteps = floatArrayOf(0.6f, 0.8f, 1f, 1.25f, 1.5f)
    private val strengthNames = arrayOf("很弱", "弱", "标准", "强", "很强")

    private fun strengthName(v: Float): String {
        val i = strengthSteps.indices.minByOrNull { kotlin.math.abs(strengthSteps[it] - v) } ?: 2
        return strengthNames[i]
    }

    private fun pickStrength() {
        val cur = strengthSteps.indices.minByOrNull { kotlin.math.abs(strengthSteps[it] - store.glassStrength) } ?: 2
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("玻璃强度")
            .setSingleChoiceItems(strengthNames, cur) { d, which ->
                store.glassStrength = strengthSteps[which]
                GlassMotion.strength = strengthSteps[which]
                GlassCardView.refreshAll()
                GlassAppBar.refreshAll()
                GlassBottomBar.refreshAll()
                log("界面：玻璃强度设为 ${strengthNames[which]}（×${strengthSteps[which]}）")
                d.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showFrostMenu(anchor: android.view.View) {
        val density = resources.displayMetrics.density
        val widthPx = minOf(dp(260), (b.root.width - dp(24)).coerceAtLeast(dp(120)))
        val items = listOf(
            (if (store.glassWallpaper) "退出系统壁纸模式" else "透出系统壁纸（实验）") to { toggleWallpaperMode() },
            (if (store.glassTilt) "陀螺仪光影：开（点此关闭）" else "陀螺仪光影：关（点此打开）") to { toggleTilt() },
            "玻璃强度：${strengthName(store.glassStrength)}" to { pickStrength() },
            "选一张图片当背景" to { pickBg() },
            "恢复渐变背景" to { clearBg() },
            "一键登录 / 换设备认证" to { startWebLogin() },
            "隐私与开源许可" to { showPrivacy() },
            "诊断与关于" to { startActivity(Intent(this, BuildInfoActivity::class.java)) },
            "查看全部日志" to { showLogDialog() },
            "清空日志" to { confirmClearLog() },
        )
        val night = GlassTone.isNight(this)
        val list = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt(), (8 * density).toInt())
        }
        val popup = android.widget.PopupWindow(
            android.widget.ScrollView(this).apply { addView(list) }, widthPx, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, true
        )
        items.forEach { (label, action) ->
            val tv = android.widget.TextView(this).apply {
                text = label
                minHeight = dp(48)
                isFocusable = true
                textSize = 15f
                setTextColor(getColor(if (night) R.color.on_surface_dark else R.color.on_surface_light))
                setPadding((14 * density).toInt(), (13 * density).toInt(), (14 * density).toInt(), (13 * density).toInt())
                isClickable = true
                setOnClickListener {
                    popup.dismiss()
                    runCatching { action() }
                }
            }
            list.addView(tv, android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        // 半透明圆角底，不用位图（弹窗只在点击时创建，但要保证任何机型都不崩）
        popup.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 20f * density
            setColor(if (night) 0xF21A1112.toInt() else 0xF2FFFDFB.toInt())
            setStroke((1 * density).toInt(), if (night) 0x33FFFFFF else 0x1A8C1B23)
        })
        list.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        popup.height = minOf(list.measuredHeight, popup.getMaxAvailableHeight(anchor, dp(6)).coerceAtLeast(dp(48)))
        popup.isOutsideTouchable = true
        popup.elevation = 10 * density
        popup.showAsDropDown(anchor, 0, (6 * density).toInt(), android.view.Gravity.END)
    }

    private fun showPrivacy() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("隐私与数据")
            .setMessage("非学校官方应用。学号、密码、登录凭据和位置保存在应用私有空间，当前版本的密码未加密。认证和打卡需要向学校传输相应数据，地址解析可能向地图服务发送位置。请勿在共用设备上保存账号。\n\n本地日志保留七日，诊断信息复制前会尝试脱敏，请分享前自行核对。清空日志不会清除账号或旧版外部崩溃文件。如需移除应用内全部数据，可在系统应用信息中清除存储。")
            .setPositiveButton("开源软件许可") { _, _ ->
                val body = runCatching { assets.open("notices.txt").bufferedReader().use { it.readText() } }.getOrDefault("无法读取许可文件")
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this).setTitle("开源软件许可").setMessage(body).setPositiveButton("关闭", null).show()
            }.setNeutralButton("清空日志") { _, _ -> confirmClearLog() }.setNegativeButton("关闭",null).show()
    }

    private fun pickBg() {
        runCatching { pickBgLauncher.launch(arrayOf("image/*")) }
            .onFailure { log("背景：打不开选图器（${it.javaClass.simpleName}）") }
    }

    private fun clearBg() {
        store.bgImage = ""
        store.glassWallpaper = false
        runCatching { Bg.reload(this) }
        applyBg()
        log("背景：已恢复内置渐变色")
        snack("已恢复渐变背景")
    }

    private fun syncAppearanceControls() {
        filling = true
        when (store.themeMode) {
            ThemeMode.LIGHT -> b.groupTheme.check(R.id.chipLight)
            ThemeMode.DARK -> b.groupTheme.check(R.id.chipDark)
            else -> b.groupTheme.check(R.id.chipFollow)
        }
        filling = false
    }

    private fun themeName(mode: Int): String = when (mode) {
        ThemeMode.LIGHT -> "浅色"
        ThemeMode.DARK -> "深色"
        else -> "跟随系统"
    }

    private fun renderStatus() {
        val exp = Crypto.jwtExp(store.token.ifBlank { null })
        val nowSec = System.currentTimeMillis() / 1000
        val sessionText = when {
            store.token.isBlank() -> "无"
            exp <= 0 -> "已保存"
            exp - nowSec > 0 -> "有效至 ${fmt.format(Date(exp * 1000))}"
            else -> "已过期"
        }
        val sessionColor = when {
            store.token.isBlank() -> color(R.color.bad)
            exp in 1..nowSec -> color(R.color.bad)
            else -> color(R.color.ok)
        }

        val credText = when {
            store.lastRefreshAt <= 0L -> "暂无记录"
            store.lastRefreshOk -> fmt.format(Date(store.lastRefreshAt))
            else -> "更新失败"
        }
        val credColor = if (store.lastRefreshAt > 0L && !store.lastRefreshOk) color(R.color.warn) else b.tvNext.currentTextColor

        // 下次执行：store 里的值可能还没写（刚升级/清过后台），就地重算，绝不显示空白
        val nextAt = Scheduler.plannedAt(store)
        val nextText = when {
            !store.autoEnabled -> "未开启"
            nextAt <= 0L -> "待排期"
            else -> {
                SchoolTime.fmt().format(Date(nextAt))
            }
        }

        // 大标题：一眼看清今天状态
        val review = Review.current(store)
        Review.check(this, store)
        val (title, sub) = when {
            store.lastOkToday -> (if (store.conflictToday) "今日已有成功记录" else getString(R.string.status_done)) to store.successSummary()
            review == Review.State.DUE -> "今日待核对" to Review.MESSAGE
            review == Review.State.CLOSED -> "已过记录中的截止时间" to Review.MESSAGE
            store.token.isBlank() ->
                getString(R.string.status_off) to "请在「账号与位置设置」中登录。"

            store.lastKind == CheckinFlow.Kind.NEED_AUTH.name ->
                getString(R.string.status_auth) to "会话过期且无法静默续期。点「一键登录」补一次网页认证即可。"

            store.failStreak >= 2 -> getString(R.string.status_failed) to
                    "连续失败 ${store.failStreak} 次，已暂停自动重试。${store.lastResult}"

            store.autoEnabled -> getString(R.string.status_idle) to
                    "已安排自动打卡。"

            else -> getString(R.string.status_idle) to
                    "还没开启自动打卡。打开下面的开关，App 会在时间窗内自己跑。"
        }
        b.tvStatusBig.text = title
        b.tvStatusSub.text = sub

        // 标题左侧的状态点：一眼看出是正常/待办/需要处理
        val accent = when {
            store.conflictToday -> color(R.color.warn)
            store.lastOkToday -> color(R.color.ok)
            review != Review.State.NONE -> color(R.color.warn)
            store.token.isBlank() -> color(R.color.bad)
            store.failStreak >= 2 -> color(R.color.bad)
            store.lastKind == CheckinFlow.Kind.NEED_AUTH.name -> color(R.color.warn)
            else -> if (GlassTone.isNight(this)) 0xFF97CCFF.toInt() else 0xFF205FAD.toInt()
        }
        val dot = ContextCompat.getDrawable(this, R.drawable.ic_dot)?.mutate()
        dot?.setTint(accent)
        dot?.setBounds(0, 0, dp(12), dp(12))
        b.tvStatusBig.setCompoundDrawables(dot, null, null, null)
        b.tvNext.text = nextText
        b.tvSession.text = sessionText
        b.tvSession.setTextColor(sessionColor)
        b.tvCred.text = credText
        b.tvCred.setTextColor(credColor)

        val sched = if (store.autoEnabled) {
            "时间窗 ${hhmm(store.winStartMin)}–${hhmm(store.winEndMin)}；" +
                    "静默续期 ${Scheduler.describeRefresh(store)}；精确闹钟" +
                    if (Scheduler.canExact(this)) "可用" else "不可用（会退化为不精确闹钟）"
        } else {
            "自动打卡未开启；“立即打卡”和“演练”随时可用。"
        }
        b.tvSchedule.text = sched
        renderDklbApplied()
        if (store.autoEnabled) {
            val health = Scheduler.healthText(this, store)
            val blocked = Notify.blocked(this)
            b.tvSchedule.append("\n$health\n${Review.bootStatus(this)}")
            if (blocked != null) b.tvSchedule.append("\n$blocked，请检查通知设置")
            b.tvSchedule.setTextColor(color(if (blocked != null || health.contains("缺失")) R.color.bad else R.color.muted))
        }

        renderPerms()
        renderWindow()
    }

    // ---------- 权限面板 ----------

    private fun buildPermRows() {
        b.containerPerms.removeAllViews()
        rowNotify = addRow()
        rowBattery = addRow()
        rowAlarm = addRow()
        rowBoot = addRow()
    }

    private fun addRow(): RowPermBinding {
        val row = RowPermBinding.inflate(layoutInflater, b.containerPerms, true)
        return row
    }

    private fun renderPerms() {
        // ① 通知
        val notifyOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        paintRow(
            rowNotify, "通知（结果/失败提醒）", notifyOk,
            grantedText = "已允许",
            deniedText = "未允许 · 打卡结果不会弹出",
            action = "去开启"
        ) {
            if (!notifyOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                openNotificationSettings()
            }
        }

        // ② 忽略电池优化（后台活动）
        val batteryOk = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) true else {
            (getSystemService(POWER_SERVICE) as android.os.PowerManager).isIgnoringBatteryOptimizations(packageName)
        }
        paintRow(
            rowBattery, "后台活动（忽略电池优化）", batteryOk,
            grantedText = "已允许",
            deniedText = "未允许 · 闹钟可能被系统压掉",
            action = "去允许"
        ) { askBatteryExemption() }

        // ③ 精确闹钟
        val exactOk = Scheduler.canExact(this)
        paintRow(
            rowAlarm, "精确闹钟", exactOk,
            grantedText = "可用",
            deniedText = "不可用 · 打卡时间会被推迟",
            action = "去设置"
        ) { openExactAlarmSettings() }

        // ④ 自启动：系统不提供查询接口，只能"用户确认"
        val bootOk = store.bootConfirmed
        paintRow(
            rowBoot, "自启动 / 允许后台运行（需手动确认）", bootOk,
            grantedText = "已标记为已设置",
            deniedText = "ColorOS 不开放查询，请在系统设置里打开",
            action = if (bootOk) "已设置" else "去设置",
            warnWhenDenied = true
        ) { bootDialog() }
    }

    private fun paintRow(
        row: RowPermBinding,
        title: String,
        ok: Boolean,
        grantedText: String,
        deniedText: String,
        action: String,
        warnWhenDenied: Boolean = false,
        onClick: () -> Unit
    ) {
        row.tvPermTitle.text = title
        row.tvPermStatus.text = if (ok) grantedText else deniedText
        row.tvPermStatus.setTextColor(
            when {
                ok -> color(R.color.ok)
                warnWhenDenied -> color(R.color.warn) // 无法自动检测 → 用中性提示色，不要一直红着吓人
                else -> color(R.color.bad)
            }
        )
        row.tvPermDot.setTextColor(
            when {
                ok -> color(R.color.ok)
                warnWhenDenied -> color(R.color.warn)
                else -> color(R.color.bad)
            }
        )
        row.tvPermAction.text = action
        row.root.setOnClickListener { onClick() }
    }

    /** 自启动项：打开系统设置 + 让用户自己确认，确认后不再显示警告。 */
    private fun bootDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("自启动 / 后台运行")
            .setMessage(
                "ColorOS 没有给第三方 App 查询“自启动是否已允许”的接口，所以这一项只能由你确认。\n\n" +
                        "路径（版本略有差异）：\n" +
                        "设置 → 应用 → 应用管理 → CSU 打卡 → 耗电管理 → 允许后台活动 / 允许自启动\n\n" +
                        "打开后回来点“已在设置里打开”，这里就会变成已设置。"
            )
            .setPositiveButton("已在设置里打开") { _, _ ->
                store.bootConfirmed = true
                renderPerms()
                snack("已记录：自启动手动确认完成")
            }
            .setNeutralButton("打开系统设置") { _, _ -> openAppDetails() }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------- 日志 ----------

    private fun log(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())
        runCatching { store.log(line) }
        ui.post {
            b.tvLog.append("[$ts] ${LogPrivacy.redact(line)}\n")
            val text = b.tvLog.text.toString()
            if (text.length > 12000) b.tvLog.text = text.substring(text.length - 8000)
        }
    }

    /** 启动时把历史贴出来：升级到本版本之前没有本地日志，就按已保存的状态还原一次。 */
    private fun seedLog() {
        val v = BuildConfig.VERSION_NAME
        if (store.logMigrationVersion != v) {
            store.log("升级到 v$v：本版本起记录本地日志（更早的版本没有日志）")
            if (store.lastRunAt > 0L) {
                store.log("还原：上次运行 ${fmt.format(Date(store.lastRunAt))} · ${store.lastKind} · ${store.lastResult}")
            } else {
                store.log("还原：没有“上次运行”记录（本版本之前从没跑过，或数据已清）")
            }
            if (store.lastRefreshAt > 0L) {
                store.log(
                    "还原：上次续期 ${fmt.format(Date(store.lastRefreshAt))} · " +
                            if (store.lastRefreshOk) "成功" else "失败：${store.lastRefreshMsg}"
                )
            }
            store.log(
                "还原：续期凭据=" + booleanText(store.hasCasCookie) +
                        " · 指纹=" + booleanText(!store.jar().fingerprint().isNullOrBlank()) +
                        " · 账号=" + booleanText(store.username.isNotBlank())
            )
            store.logMigrationVersion = v
        }
        val tail = runCatching { store.recentLog() }.getOrNull().orEmpty()
        if (tail.isNotBlank()) {
            b.tvLog.text = "—— 最近记录（含升级前还原）——\n" + tail.lines().takeLast(10).joinToString("\n") + "\n"
        }
    }

    private fun booleanText(v: Boolean) = if (v) "有" else "无"

    private fun showLogDialog() {
        val body = runCatching { store.recentLog() }.getOrNull().orEmpty().ifBlank { "（还没有日志）" }
        val tv = TextView(this).apply {
            this.text = body
            setTextIsSelectable(true)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            setPadding(48, 32, 48, 32)
        }
        val sv = ScrollView(this).apply { addView(tv) }
        MaterialAlertDialogBuilder(this)
            .setTitle("运行日志（最近 120 行）")
            .setView(sv)
            .setPositiveButton("复制") { _, _ -> copyToClipboard("CSU 打卡 日志", body) }
            .setNeutralButton("清空") { _, _ -> doClearLog() }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun confirmClearLog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("清空日志？")
            .setMessage("只会删掉本机的运行记录，不影响账号与会话。")
            .setPositiveButton("清空") { _, _ -> doClearLog() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun doClearLog() {
        runCatching { store.clearLog() }
        b.tvLog.text = ""
        snack("日志已清空")
    }

    // ---------- 剪贴板（只写、只在你点按钮时） ----------

    private fun copyToClipboard(label: String, text: String) {
        if (text.isBlank()) {
            snack("没有可复制的内容")
            return
        }
        runCatching {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText(label, LogPrivacy.redact(text)).apply {
                if (android.os.Build.VERSION.SDK_INT >= 33) description.extras = android.os.PersistableBundle().apply { putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true) }
            })
            snack("已复制到剪贴板")
        }.onFailure { snack("复制失败：${it.message}") }
    }

    /** 一键复制诊断信息：排查时把这段发出来就够了，不用截图。 */
    private fun copyDiagnose() {
        val exp = Crypto.jwtExp(store.token.ifBlank { null })
        val sb = StringBuilder()
        sb.appendLine("CSU 打卡 v${BuildConfig.VERSION_NAME} (versionCode ${BuildConfig.VERSION_CODE})")
        sb.appendLine("设备：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("账号：${store.username.ifBlank { "未填写" }}${if (store.name.isNotBlank()) "（${store.name}）" else ""}")
        sb.appendLine(
            "自动打卡：" + (if (store.autoEnabled) "已开启" else "未开启") +
                    " · 时间窗 ${hhmm(store.winStartMin)}–${hhmm(store.winEndMin)}" +
                    " · 下次 " + if (store.nextPlanAt > 0) fmt.format(Date(store.nextPlanAt)) else "未排期"
        )
        sb.appendLine("精确闹钟：" + if (Scheduler.canExact(this)) "可用" else "不可用")
        sb.appendLine(
            "token：" + when {
                store.token.isBlank() -> "无"
                exp <= 0 -> "已保存（到期未知）"
                exp * 1000 > System.currentTimeMillis() -> "有效至 ${fmt.format(Date(exp * 1000))}"
                else -> "已过期"
            }
        )
        sb.appendLine("CASTGC：" + booleanText(store.hasCastgc) + " · CAS cookie：" + booleanText(store.hasCasCookie))
        sb.appendLine("设备指纹：" + (store.jar().fingerprint()?.take(8) ?: "无"))
        sb.appendLine("失败连续：" + store.failStreak + " · 密码闸门：" + if (store.passwordBlockUntil > System.currentTimeMillis()) "暂停中" else "正常")
        sb.appendLine("上次运行：" + if (store.lastRunAt == 0L) "无" else "${fmt.format(Date(store.lastRunAt))} · ${store.lastKind} · ${store.lastResult}")
        sb.appendLine("上次续期：" + if (store.lastRefreshAt == 0L) "无" else "${fmt.format(Date(store.lastRefreshAt))} · " + (if (store.lastRefreshOk) "成功" else "失败：${store.lastRefreshMsg}"))
        sb.appendLine()
        sb.append("—— 日志 ——\n")
        sb.append(store.recentLog().ifBlank { "（无）" })
        copyToClipboard("CSU 打卡 诊断信息", sb.toString())
    }

    // ---------- 定位 ----------

    private fun locate() {
        try {
            locateInternal()
        } catch (t: Throwable) {
            log("定位失败：${t.javaClass.simpleName}: ${t.message}")
            snack("定位失败，请重试或手动填写坐标")
        }
    }

    private fun locateInternal() {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            locationPermLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            return
        }
        val lm = getSystemService(LocationManager::class.java)
        if (lm == null) {
            snack("此设备不支持定位")
            return
        }
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        if (providers.isEmpty()) {
            snack("系统定位服务没开，请到设置里打开定位")
            return
        }

        var best: Location? = null
        for (p in providers) {
            runCatching { lm.getLastKnownLocation(p) }.getOrNull()?.let {
                if (best == null || it.time > best!!.time) best = it
            }
        }
        if (best != null) {
            fillLocation(best!!)
            return
        }

        snack("正在定位…")
        // 只申请到粗略定位时不能用 GPS provider（Android 12+ 会直接抛 SecurityException）。
        val provider = listOfNotNull(
            if (fine) LocationManager.GPS_PROVIDER else null,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        ).firstOrNull { it in providers }
        if (provider == null) {
            snack("当前没有可用的定位提供方，请手动填写坐标")
            return
        }
        val handler = Handler(Looper.getMainLooper())
        val signal = CancellationSignal()
        var timedOut = false
        val timeoutTask = Runnable {
            timedOut = true
            runCatching { signal.cancel() }
            if (!isFinishing && !isDestroyed) {
                snack("定位超时（室内常收不到信号）：到窗边或室外再试，也可以直接手填坐标")
            }
        }
        handler.postDelayed(timeoutTask, 20_000)
        try {
            // androidx 兼容层会按系统版本选择 getCurrentLocation / requestLocationUpdates，
            // 避免旧 requestSingleUpdate 在 ColorOS / Android 12+ 上异常退出。
            LocationManagerCompat.getCurrentLocation(
                lm, provider, signal, ContextCompat.getMainExecutor(this)
            ) { l ->
                handler.removeCallbacks(timeoutTask)
                if (l != null && !isFinishing && !isDestroyed) {
                    fillLocation(l)
                } else if (!timedOut && !isFinishing && !isDestroyed) {
                    snack("定位失败：未获取到位置，请手动填写坐标")
                }
            }
        } catch (t: Throwable) {
            handler.removeCallbacks(timeoutTask)
            runCatching { signal.cancel() }
            log("定位失败：${t.javaClass.simpleName}: ${t.message}")
            snack("定位失败：${t.message ?: "系统未返回位置"}")
        }
    }

    /** 系统给的是 WGS-84，直接换算成 GCJ-02 填进去，省得用户再改坐标系。 */
    private fun fillLocation(l: Location) {
        val p = try {
            Geo.wgs84ToGcj02(l.longitude, l.latitude)
        } catch (t: Throwable) {
            log("坐标换算失败：${t.javaClass.simpleName}")
            return
        }
        ui.post {
            if (isFinishing || isDestroyed) return@post
            b.etLng.setText(String.format(Locale.US, "%.6f", p[0]))
            b.etLat.setText(String.format(Locale.US, "%.6f", p[1]))
            b.groupCoord.check(R.id.btnGcj02)
            saveForm()
            snack("已填入当前位置（已转 GCJ-02）")
            renderStatus()
        }
    }

    // ---------- 时间窗 ----------

    private fun pickWindow(start: Boolean) {
        val cur = if (start) store.winStartMin else store.winEndMin
        val picker = MaterialTimePicker.Builder()
            .setTimeFormat(
                if (DateFormat.is24HourFormat(this)) TimeFormat.CLOCK_24H else TimeFormat.CLOCK_12H
            )
            .setHour(cur / 60)
            .setMinute(cur % 60)
            .setTitleText(if (start) "时间窗开始" else "时间窗结束")
            .build()
        picker.addOnPositiveButtonClickListener {
            val v = picker.hour * 60 + picker.minute
            if (start) {
                if (v >= store.winEndMin) {
                    snack("开始时间要早于结束时间")
                    return@addOnPositiveButtonClickListener
                }
                store.winStartMin = v
            } else {
                if (v <= store.winStartMin) {
                    snack("结束时间要晚于开始时间")
                    return@addOnPositiveButtonClickListener
                }
                store.winEndMin = v
            }
            renderWindow()
            if (store.autoEnabled) Scheduler.scheduleNext(this, store)
            renderStatus()
            CsuWidget.updateAll(this)
            snack("时间窗：${hhmm(store.winStartMin)}–${hhmm(store.winEndMin)}")
        }
        picker.show(supportFragmentManager, "window_pick")
    }

    // ---------- 网页登录 ----------

    private fun startWebLogin() {
        if (loginInFlight && System.currentTimeMillis() - lastLoginAt < 3000) {
            snack("正在打开登录页…")
            return
        }
        loginInFlight = true
        lastLoginAt = System.currentTimeMillis()
        if (!saveForm()) {
            loginInFlight = false
            return
        }
        log("打开统一身份认证网页 ...")
        loginLauncher.launch(Intent(this, LoginActivity::class.java))
    }

    private fun onLoginResult(resultCode: Int, data: Intent?) {
        if (resultCode != RESULT_OK) {
            log("网页登录已取消")
            renderStatus()
            return
        }
        val ticket = data?.getStringExtra("ticket")
        if (ticket.isNullOrBlank()) {
            log("未拿到 ticket，请重试")
            return
        }
        log("已截获 CAS ticket，正在换取业务会话 ...")
        work {
            val jar = store.jar()
            val ua = store.ensureUa()
            try {
                val session = Cas.resumeOrLogin(store.username, store.password, ticket, jar, ua) { m -> log("  $m") }
                store.token = session.token
                store.casual = session.casual
                if (session.name.isNotBlank()) store.name = session.name
                store.failStreak = 0
                // 人工完成了一次认证：解除密码登录闸门
                store.passwordFails = 0
                store.passwordBlockUntil = 0
                store.saveJar(jar)
                log("登录成功：${session.name}（${session.studentId}）")
                val names = store.jar().snapshot().joinToString(",") { it.name }
                if (!store.jar().castgc().isNullOrBlank()) {
                    log("续期凭据：CASTGC 已捕获（之后可静默换票，不用再点登录）")
                } else {
                    log("续期凭据：未捕获 CASTGC；网页已留存的 cookie：$names")
                }
                ui.post {
                    renderStatus()
                    CsuWidget.updateAll(this)
                    if (store.autoEnabled) Scheduler.scheduleNext(this, store)
                }
            } catch (e: Cas.MfaRequired) {
                log("需要再走一次网页认证：${e.message}")
                ui.post { snack("请再点一次「一键登录」，在网页里完成这次认证") }
            } catch (e: Exception) {
                log("换取会话失败：${e.message}")
            }
        }
    }

    // ---------- 打卡类别 / 打卡地点 ----------

    private fun setupDklb() {
        val adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_list_item_1, dklbLabels
        )
        b.etDklb.setAdapter(adapter)
        b.etDklb.setOnItemClickListener { _, _, pos, _ ->
            if (pos == 1) {
                // 「其他类别」：让用户填一个短代码，并给出例子
                val input = android.widget.EditText(this).apply {
                    hint = "类别代码，例如 PA / SA"
                    setText(if (dklbCode == "PA") "" else dklbCode)
                }
                MaterialAlertDialogBuilder(this)
                    .setTitle("其他打卡类别")
                    .setMessage("默认的「校内住宿打卡」就是 PA，绝大多数同学不用改。\n" +
                            "只有学校明确给了你别的类别代码时才需要填（填错会查不到班次）。")
                    .setView(input)
                    .setPositiveButton("确定") { _, _ ->
                        val code = input.text?.toString()?.trim().orEmpty().uppercase()
                        if (code.isBlank()) {
                            b.etDklb.setText(labelOfDklb(dklbCode), false)
                            return@setPositiveButton
                        }
                        dklbCode = code
                        store.dklb = code
                        b.etDklb.setText(labelOfDklb(code), false)
                        renderDklbApplied()
                        log("打卡类别改为 $code")
                    }
                    .setNegativeButton("取消") { _, _ -> b.etDklb.setText(labelOfDklb(dklbCode), false) }
                    .show()
            } else {
                dklbCode = "PA"
                store.dklb = "PA"
                renderDklbApplied()
            }
        }
    }

    private fun setupDkdz() {
        val adapter = android.widget.ArrayAdapter(
            this, android.R.layout.simple_list_item_1, dkdzLabels
        )
        b.etDkdz.setAdapter(adapter)
        b.etDkdz.setOnItemClickListener { _, _, pos, _ ->
            when (pos) {
                0 -> {
                    dkdzValue = ""
                    store.dkdz = ""
                    log("打卡地点改为自动（由坐标生成）")
                }
                1 -> {
                    dkdzValue = CheckinFlow.DEFAULT_DKDZ
                    store.dkdz = dkdzValue
                    log("打卡地点改为「中南大学校本部」")
                }
                else -> {
                    val input = android.widget.EditText(this).apply {
                        hint = "例如：中南大学南校区升华公寓"
                        setText(dkdzValue)
                    }
                    MaterialAlertDialogBuilder(this)
                        .setTitle("自定义打卡地点名称")
                        .setMessage("这个名称只用于记录，不影响定位；不填等于自动。")
                        .setView(input)
                        .setPositiveButton("确定") { _, _ ->
                            dkdzValue = input.text?.toString()?.trim().orEmpty()
                            store.dkdz = dkdzValue
                            b.etDkdz.setText(labelOfDkdz(dkdzValue), false)
                        }
                        .setNegativeButton("取消", null)
                        .show()
                }
            }
            b.etDkdz.setText(labelOfDkdz(dkdzValue), false)
        }
    }

    private fun labelOfDklb(code: String): String =
        if (code.isBlank() || code == "PA") dklbLabels[0] else "其他类别（$code）"

    private fun labelOfDkdz(v: String): String = when {
        v.isBlank() -> dkdzLabels[0]
        v == CheckinFlow.DEFAULT_DKDZ -> dkdzLabels[1]
        else -> "自定义（$v）"
    }

    private fun renderDklbApplied() {
        val dkdz = if (store.dkdz.isBlank()) "自动生成" else store.dkdz
        b.tvDklbApplied.text = "当前生效：${labelOfDklb(store.dklb.ifBlank { "PA" })} · 地点：$dkdz"
    }

    // ---------- 权限闸门 ----------

    /**
     * 权限不齐就直接拒绝执行（用户 2026-12-01 的要求）：
     * 与其让 App “看起来在跑”，不如当场说清缺什么。
     */
    private fun gateOrExplain(
        requireAlarm: Boolean,
        what: String,
        requireBoot: Boolean = true
    ): Boolean {
        val issues = Gate.issuesForRun(this, store, requireAlarm, requireBoot)
        if (issues.isEmpty()) return true
        log(Err.tag(Err.GATE_DENIED, "拒绝执行「$what」：${Gate.describe(issues)}"))
        MaterialAlertDialogBuilder(this)
            .setTitle("权限未就绪，已拒绝$what")
            .setMessage(
                issues.joinToString("\n\n") { "• ${it.title}\n   ${it.detail}" } +
                        "\n\n补齐后可以再点一次。"
            )
            .setPositiveButton("去设置") { _, _ -> openIssue(issues.first()) }
            .setNeutralButton("全部检查") { _, _ -> renderStatus() }
            .setNegativeButton("稍后", null)
            .show()
        return false
    }

    private fun openIssue(issue: Gate.Issue) {
        when (issue.key) {
            Gate.KEY_NOTIFY -> askNotificationPermission()
            Gate.KEY_BATTERY -> askBatteryExemption()
            Gate.KEY_ALARM -> openExactAlarmSettings()
            Gate.KEY_BOOT -> bootDialog()
            else -> openAppDetails()
        }
    }

    // ---------- 失败详情 ----------

    private fun showResultDialog(r: CheckinFlow.Result) {
        val msg = buildString {
            append(r.detail)
            if (r.hint.isNotBlank()) append("\n\n建议：").append(r.hint)
            append("\n\n错误码：").append(r.code)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(r.title)
            .setMessage(msg)
            .setPositiveButton("复制诊断") { _, _ -> copyDiagnose() }
            .setNegativeButton("关闭", null)
            .show()
    }

    // ---------- 打卡 ----------

    private fun runCheckin(dryRun: Boolean, source: String = "首页按钮") {
        if (!saveForm()) return
        // 手动打卡不需要"自启动"确认：那个只在开启自动打卡时才影响可靠性
        if (!dryRun && !gateOrExplain(requireAlarm = true, what = "打卡", requireBoot = false)) return
        if (!runInFlight.compareAndSet(false, true)) {
            snack("上一次打卡还在进行中")
            return
        }
        log(if (dryRun) "开始演练 ..." else "开始打卡 ...")
        work {
            try {
                val trace = "$source/${java.util.UUID.randomUUID().toString().take(8)}"
                PowerTrace.sample(this, trace)
                val r = CheckinFlow.run(this, dryRun) { line -> log("[$trace] $line") }
                log("${if (r.ok) "[成功]" else "[失败]"} ${r.title}：${r.detail}")
                if (!dryRun) CheckinWorker.finish(this, store, r, trace)
                ui.post {
                    renderStatus()
                    if (!dryRun && !r.ok && store.lastOkToday) {
                        snack(store.successSummary())
                    } else if (r.ok) {
                        snack("${r.title}：${r.detail}")
                    } else {
                        snack("${r.title}（${r.code}）")
                        showResultDialog(r)
                    }
                }
            } finally {
                runInFlight.set(false)
            }
        }
    }

    private fun manualRefresh() {
        if (!saveForm()) return
        if (!gateOrExplain(requireAlarm = false, what = "续期", requireBoot = false)) return
        if (store.username.isBlank() || store.password.isBlank()) {
            snack("先填学号和密码")
            return
        }
        log("手动续期：开始（CAS cookie=${if (store.hasCasCookie) "有" else "无"}，token 过期=${store.tokenExpired}）")
        work {
            val ok = SessionKeeper.refresh(this@MainActivity, store, force = true) { line -> log(line) }
            ui.post {
                log(if (ok) "手动续期：成功，token 已更新" else "手动续期：失败（原因见上）")
                renderStatus()
                snack(if (ok) "续期成功，token 已更新" else "续期失败，看日志最后一行")
            }
        }
    }

    private fun work(block: () -> Unit) {
        io.execute {
            try {
                block()
            } catch (e: Exception) {
                ui.post { snack("出错：${e.message}") }
            }
        }
    }

    // ---------- 打开 App 时补一次 ----------

    /**
     * 自动打卡开着、今天还没打、现在就在时间窗内 → 立刻补一次。
     * 人打开 App 的那一刻进程一定在跑，不会被执行限制拦住。
     */
    private fun catchUpIfNeeded() {
        if (!store.autoEnabled || store.lastOkToday) return
        // token 都没了就别顺手触发一次密码登录——那是把账号往图形码上推
        if (store.tokenExpired) return
        if (runInFlight.get()) return
        val now = System.currentTimeMillis()
        val start = Scheduler.windowStartToday(store, now)
        val end = Scheduler.windowEndToday(store, now)
        if (now < start || now > end) return
        if (store.failStreak >= 2) return
        log("窗口内且今天还没打卡：自动补一次")
        runCheckin(dryRun = false, source = "前台补查")
    }

    // ---------- 接收器 / 权限 ----------

    private fun registerUserPresent() {
        if (userPresentRegistered) return
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(userPresent, filter, RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                registerReceiver(userPresent, filter)
            }
            userPresentRegistered = true
        }
    }

    private fun askNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifyPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun askBatteryExemption() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val pm = getSystemService(POWER_SERVICE) as android.os.PowerManager
            if (pm.isIgnoringBatteryOptimizations(packageName)) {
                snack("已经允许后台活动了")
                return
            }
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            snack("请到「设置 → 电池 → 应用耗电管理」里允许本应用后台运行")
            openAppDetails()
        }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            snack("这个系统不需要额外授权")
            return
        }
        if (Scheduler.canExact(this)) {
            snack("精确闹钟已经可用")
            return
        }
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            openAppDetails()
        }
    }

    private fun openNotificationSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        } catch (e: Exception) {
            openAppDetails()
        }
    }

    private fun openAppDetails() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            snack("请到系统设置里找到本应用")
        }
    }

    // ---------- 小工具 ----------

    private fun color(id: Int) = ContextCompat.getColor(this, id)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun snack(msg: String) {
        Snackbar.make(b.root, msg, Snackbar.LENGTH_SHORT).setAnchorView(b.bottomBar).show()
    }

    private fun toast(msg: String) {
        ui.post { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    }

    companion object {
        const val EXTRA_OPEN_LOGIN = "open_login"
        const val ACTION_SHORTCUT_RUN = "cn.edu.csu.checkin.shortcut.RUN"
        const val ACTION_SHORTCUT_LOGIN = "cn.edu.csu.checkin.shortcut.LOGIN"
    }
}
