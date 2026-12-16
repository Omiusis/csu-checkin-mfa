package cn.edu.csu.checkin

import android.content.Context

/**
 * 会话续期：用 WebView/CAS 留下的 [Store.hasCastgc] 静默换票 → 换新 token。
 *
 * 平台签发的 JWT 只到当天 24:00，所以"每天续一次"是常态；只要 CASTGC 还在，
 * 续期全程无人工、无短信。失败（多半是 CASTGC 也过期了）才提醒人工点一次登录。
 */
object SessionKeeper {

    /**
     * 成功返回 true。失败时不抛异常，只写回状态。
     *
     * [force] = true（用户点『立即续期』）时允许退到账密登录；后台定时续期一律 [force] = false，
     * 只用 CASTGC 静默换票——否则 CASTGC 一失效，2 小时一次的保活就变成每天 12 次密码登录，
     * 很容易把账号顶进图形码状态。
     */
    fun refresh(app: Context, store: Store, force: Boolean = false, log: (String) -> Unit = {}): Boolean {
        if (!store.autoEnabled && !force) {
            log("自动打卡未开启，跳过续期")
            return false
        }
        if (!force && !store.hasCasCookie) {
            store.lastRefreshAt = System.currentTimeMillis()
            store.lastRefreshOk = false
            store.lastRefreshMsg = "没有 CAS 会话（需完成一次网页登录）"
            store.log("续期跳过：没有 CASTGC（不在后台试密码，避免风控）")
            log("续期跳过：没有 CAS 会话（CASTGC）")
            // 没有 CASTGC 时后台什么也做不了：必须让用户知道，否则每天都会静默失败
            if (store.noCookieAlertDay != dayKey()) {
                store.noCookieAlertDay = dayKey()
                Notify.showAlert(
                    app, "还没完成网页认证，自动打卡会失败",
                    "后台没有可用的 CAS 会话。打开 App 点“一键登录”，在网页里勾选“信任此设备”完成一次认证即可。",
                    openLogin = true
                )
            }
            return false
        }
        val ua = store.ensureUa()
        store.lastRefreshAt = System.currentTimeMillis()
        return try {
            val s = CheckinFlow.login(store, ua, log, allowPassword = force)
            store.lastResult = "会话已续期" + if (s.name.isNotBlank()) "（${s.name}）" else ""
            store.lastRefreshOk = true
            store.lastRefreshMsg = "成功"
            store.failStreak = 0
            store.refreshFails = 0
            store.log("续期成功（CASTGC 静默换票）")
            CsuWidget.updateAll(app)
            true
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            store.refreshFails += 1
            val n = store.refreshFails
            val transient = e is Cas.TransientError
            store.lastRefreshOk = false
            store.lastRefreshMsg = msg
            store.log("续期失败（第 $n 次${if (transient) "，临时性" else ""}）：$msg")
            log("续期失败（第 $n 次）：$msg")
            if (transient) Scheduler.enqueueRefreshSoon(app)
            // 临时失败先不惊动用户：连续 2 次（约 30 分钟后仍不行）或明确需要人工认证时才提醒；
            // 深夜（23:00–07:00）一律不响铃——夜里吵醒人也不能处理，07:00 后的周期会再提醒。
            val needHuman = e is Cas.MfaRequired || e is Cas.CaptchaRequired
            val quiet = isQuietHour()
            when {
                needHuman -> notifyOnce(app, store, e, silent = quiet)
                quiet -> store.log("夜间续期失败（第 $n 次）已记录：07:00 后再提醒；已排 15 分钟后的重试")
                n >= 2 -> notifyOnce(app, store, e)
                else -> store.log("第 $n 次失败未达提醒阈值：${if (transient) "15 分钟后自动重试" else "稍后重试"}")
            }
            CsuWidget.updateAll(app)
            false
        }
    }

    /** 深夜（23:00–07:00）不发带声音的提醒：这时候人也不会去处理。 */
    private fun isQuietHour(): Boolean {
        val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return h >= 23 || h < 7
    }

    /** 同一天只提醒一次，避免 2 小时一次的保活任务反复弹通知。 */
    fun notifyOnce(app: Context, store: Store, e: Exception, silent: Boolean = false) {
        val nth = store.refreshFails.coerceAtLeast(1)
        val today = dayKey()
        if (store.authAlertDay == today) return
        store.authAlertDay = today
        when (e) {
            is Cas.MfaRequired -> Notify.showAlert(
                app, "会话过期，需要重新认证",
                "点一下『一键登录』，在网页里确认『信任此设备』，之后又能自动续期。",
                openLogin = true, silent = silent
            )
            is Cas.CaptchaRequired -> Notify.showAlert(
                app, "登录被要求图形验证码",
                "打开 App 点『一键登录』，在浏览器里手动登录一次即可恢复。",
                openLogin = true, silent = silent
            )
            else -> Notify.showAlert(
                app, "续期暂时失败（第 $nth 次）",
                "${e.message ?: "未知原因"}\n" +
                        "如果只是网络/系统休眠导致的，App 会自动重试，不用管；" +
                        "连续失败再打开 App 点『一键登录』。",
                openLogin = true, silent = silent
            )
        }
    }
}
