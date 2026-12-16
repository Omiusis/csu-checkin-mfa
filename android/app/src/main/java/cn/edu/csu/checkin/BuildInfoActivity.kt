package cn.edu.csu.checkin

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import cn.edu.csu.checkin.databinding.ActivityBuildinfoBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 诊断与关于（v1.5.0）。
 *
 * 目的：用户遇到问题时不用来回问"什么版本、权限给了吗、闹钟排上了吗"，
 * 一页看完并整页复制。所有内容都来自 App 自己的状态，没有网络请求。
 */
class BuildInfoActivity : AppCompatActivity() {

    private lateinit var b: ActivityBuildinfoBinding
    private val store by lazy { Store(this) }
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityBuildinfoBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.toolbar.setNavigationOnClickListener { finish() }
        b.btnRefresh.setOnClickListener { b.tvReport.text = report() }
        b.btnCopy.setOnClickListener {
            copyToClipboard(report())
            Toast.makeText(this, "已复制，可直接粘贴发送", Toast.LENGTH_SHORT).show()
        }
        b.btnShare.setOnClickListener {
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "CSU 打卡诊断信息")
                putExtra(Intent.EXTRA_TEXT, report())
            }
            startActivity(Intent.createChooser(i, "分享诊断信息"))
        }

        b.tvReport.text = report()
    }

    private fun report(): String {
        val sb = StringBuilder()
        val perm = StringBuilder()
        perm.append("通知=").append(if (Gate.notificationsEnabled(this)) "开" else "关")
        perm.append(" 电池优化豁免=").append(if (Gate.ignoringBattery(this)) "是" else "否")
        perm.append(" 精确闹钟=").append(if (Gate.canExactAlarm(this)) "可用" else "不可用")
        perm.append(" 自启动=").append(if (store.bootConfirmed) "已确认" else "未确认")

        sb.append("== 版本 ==\n")
        sb.append("App ").append(BuildConfig.VERSION_NAME).append("（").append(BuildConfig.VERSION_CODE).append("）")
        sb.append("  ").append(BuildConfig.BUILD_TYPE).append("\n")
        sb.append("包名 ").append(packageName).append("\n")
        sb.append("机型 ").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
        sb.append(" · Android ").append(Build.VERSION.RELEASE).append("（API ").append(Build.VERSION.SDK_INT).append("）\n")
        sb.append("\n== 液态玻璃 ==\n")
        sb.append("玻璃 ").append((GlassCardView.currentTier() ?: GlassEngine.bestTier()).label)
        sb.append("（本机上限 ").append(GlassEngine.bestTier().label).append("）\n")
        sb.append("跨窗口模糊 ").append(GlassEngine.crossWindowBlur(this)).append("\n")
        sb.append("玻璃强度 ×").append(store.glassStrength)
            .append(" · 陀螺仪光影 ").append(if (store.glassTilt) "开" else "关").append("\n")
        GlassEngine.lastDowngrade?.let { sb.append(it).append("\n") }
        sb.append("\n== 权限 ==\n").append(perm).append("\n")
        sb.append("\n== 闹钟 ==\n")
        sb.append(Scheduler.healthText(this, store)).append("\n")
        sb.append("计划时刻 ").append(if (store.nextPlanAt > 0) fmt.format(Date(store.nextPlanAt)) else "未排期").append("\n")
        sb.append(Scheduler.describeNext(store)).append("\n")
        sb.append("\n== 账号与会话 ==\n")
        sb.append("账号 ").append(store.username.ifBlank { "（未填）" })
        sb.append("  姓名 ").append(store.name.ifBlank { "—" }).append("\n")
        sb.append("token ").append(if (store.token.isBlank()) "无" else "到期 " + fmt.format(Date(Crypto.jwtExp(store.token) * 1000))).append("\n")
        sb.append("凭证 ").append(if (store.hasCastgc) "CASTGC" else if (store.hasCasCookie) "CAS cookie" else "无").append("\n")
        sb.append("指纹 ").append(store.jar().fingerprint()?.take(16) ?: "无").append("\n")
        sb.append("\n== 自动打卡 ==\n")
        sb.append(if (store.autoEnabled) "已开启" else "已关闭")
        sb.append("  时间窗 ").append(String.format(Locale.CHINA, "%02d:%02d-%02d:%02d", store.winStartMin / 60, store.winStartMin % 60, store.winEndMin / 60, store.winEndMin % 60)).append("\n")
        sb.append("打卡类别 ").append(store.dklb).append("  打卡地点 ").append(store.dkdz.ifBlank { "自动" }).append("\n")
        sb.append("连续失败 ").append(store.failStreak).append(" 次\n")
        sb.append("\n== 最近运行 ==\n")
        sb.append("上次打卡 ").append(if (store.lastRunAt > 0) fmt.format(Date(store.lastRunAt)) + " · " + store.lastResult else "无").append("\n")
        sb.append("上次续期 ").append(if (store.lastRefreshAt > 0) fmt.format(Date(store.lastRefreshAt)) + " · " + (if (store.lastRefreshOk) "成功" else "失败：" + store.lastRefreshMsg) + "（第 " + store.refreshFails + " 次失败）" else "无").append("\n")
        sb.append("\n== 日志 ==\n")
        sb.append(store.logSize()).append("  ·  保留 ").append(store.logDays().joinToString(", ").ifBlank { "无" }).append("\n")
        sb.append("\n").append(store.recentLog().ifBlank { "（暂无日志）" })
        return sb.toString()
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("CSU 打卡诊断", text))
    }
}
