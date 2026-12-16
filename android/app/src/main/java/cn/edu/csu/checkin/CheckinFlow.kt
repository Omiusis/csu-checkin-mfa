package cn.edu.csu.checkin

import android.content.Context
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * 打卡编排：登录（静默换票 → 账密 → 失败即抛需要人工）→ 查班次 → 判定中心 → 范围校验 → 上报。
 *
 * 结果带 [Kind]（给卡片/通知/重试策略分级）与 [code]（给排查用的稳定错误码）：
 * 每一条失败都必须能回答"卡在哪一步、为什么、下一步做什么"。
 */
object CheckinFlow {

    enum class Kind {
        OK,          // 打卡成功
        ALREADY,     // 今天已经打过卡
        NOT_WINDOW,  // 还没到打卡时段
        NEED_AUTH,   // 需要人工完成二次认证 / 图形码
        NO_CRED,     // 没配置账号
        NO_COORD,    // 没配置坐标
        NO_BLOCK,    // 查不到班次
        GATE,        // 权限不足（被闸门拒绝）
        NETWORK,     // 网络/连接异常（可重试）
        FAILED       // 其它失败（不重试）
    }

    data class Result(
        val kind: Kind,
        val code: String,
        val title: String,
        val detail: String,
        val hint: String = ""
    ) {
        /** 对"今天是否已经打过卡"而言的成功（含 ALREADY）。 */
        val ok: Boolean get() = kind == Kind.OK || kind == Kind.ALREADY

        val needAuth: Boolean get() = kind == Kind.NEED_AUTH

        /** 通知正文：详情 + 建议，一行一个。 */
        val body: String
            get() = buildString {
                append(detail)
                if (hint.isNotBlank()) append("\n建议：").append(hint)
                append("\n").append(Err.tag(code, ""))
            }.trim()

        companion object {
            fun fail(kind: Kind, code: String, title: String, detail: String): Result =
                Result(kind, code, title, detail, Err.hint(code))

            fun ok(title: String, detail: String): Result =
                Result(Kind.OK, "", title, detail, "")

            fun already(title: String, detail: String): Result =
                Result(Kind.ALREADY, "", title, detail, "")
        }
    }

    fun run(ctx: Context, dryRun: Boolean = false, log: (String) -> Unit = {}): Result =
        try {
            execute(ctx, dryRun, log)
        } catch (e: SocketTimeoutException) {
            Result.fail(Kind.NETWORK, Err.NET_TIMEOUT, "网络超时", e.message ?: "连接学校服务器超时")
        } catch (e: ApiException) {
            Result.fail(Kind.FAILED, Err.API_ERROR, "服务端拒绝", e.message ?: "服务端返回错误")
        } catch (e: IOException) {
            Result.fail(Kind.NETWORK, Err.NET_IO, "网络异常", e.message ?: "无法连接学校服务器")
        } catch (e: Exception) {
            Result.fail(Kind.FAILED, Err.INT_UNKNOWN, "打卡异常", e.message ?: e.toString())
        }

    private fun execute(ctx: Context, dryRun: Boolean, log: (String) -> Unit): Result {
        val store = Store(ctx)
        val ua = store.ensureUa()

        val user = store.username.trim()
        if (user.isEmpty()) {
            return Result.fail(Kind.NO_CRED, Err.CRED_NO_ACCOUNT, "未配置账号", "请先在 App 里填写学号与密码")
        }

        // 1) 会话
        var session = Session(store.token, store.casual, store.name, user)
        if (store.token.isBlank() || store.casual.isBlank() || session.expired()) {
            log("token 失效或为空，开始登录 ...")
            if (store.password.isEmpty()) {
                return Result.fail(
                    Kind.NEED_AUTH, Err.CRED_NO_PASSWORD, "需要人工登录",
                    "token 已失效且未保存密码，请点『一键登录』"
                )
            }
            session = try {
                login(store, ua, log)
            } catch (e: Cas.MfaRequired) {
                return Result.fail(
                    Kind.NEED_AUTH, Err.AUTH_MFA, "需要人工完成二次认证",
                    "服务端要求短信验证码：请点『一键登录』，在网页里完成一次认证（勾选『信任此设备』）。"
                )
            } catch (e: Cas.CaptchaRequired) {
                return Result.fail(
                    Kind.NEED_AUTH, Err.AUTH_CAPTCHA, "需要人工登录",
                    "账号被要求图形验证码（多为上次密码错误或风控）：请点『一键登录』手动完成一次。"
                )
            } catch (e: Cas.TransientError) {
                return Result.fail(Kind.NETWORK, Err.AUTH_TRANSIENT, "登录暂时失败", e.message ?: "请稍后重试")
            } catch (e: Cas.LoginException) {
                val code = if ((e.message ?: "").contains("暂停")) Err.AUTH_COOLDOWN else Err.AUTH_FAILED
                return Result.fail(Kind.FAILED, code, "登录失败", e.message ?: "未知原因")
            }
        }

        val api = Api(session, ua)
        log("DES 密钥：${api.keySource}")

        // 2) 班次
        log("查询打卡班次（dklb=${store.dklb}）...")
        val info = api.queryDkbc(store.dklb)
        if (info.dkbc.isBlank()) {
            return Result.fail(
                Kind.NO_BLOCK, Err.BLOCK_QUERY, "查询班次失败",
                info.message.ifBlank { "接口未返回 dkbc（可能是今天没有打卡安排，或打卡类别不对）" }
            )
        }
        log("班次 ${info.dkbc}，时段 ${info.dksjfw}，可打=${info.kdk}，已打=${info.sfydk}")
        if (store.learnServerWindow(info.dksjfw)) {
            log("记住服务端时段：${info.dksjfw}（之后只在此时段内排闹钟，避免提前跑空）")
            Scheduler.scheduleNext(ctx, store)
        }
        if (info.sfydk) return Result.already("今日已打卡", "班次 ${info.dkbc} 已完成打卡")
        if (!info.kdk) {
            return Result.fail(
                Kind.NOT_WINDOW, Err.BLOCK_NOT_OPEN, "不在打卡时段",
                "现在不在学校允许的打卡时间内（时段：${info.dksjfw.ifBlank { "未知" }}），到点会自动重试"
            )
        }

        // 3) 判定中心
        val baseLng = store.lng
        val baseLat = store.lat
        if (baseLng == 0.0 && baseLat == 0.0) {
            return Result.fail(Kind.NO_COORD, Err.CRED_NO_COORD, "未配置坐标", "请先在 App 里填写打卡点经纬度")
        }

        val center = Geo.toGcj02(baseLng, baseLat, store.coord)
        var clng = center[0]
        var clat = center[1]
        if (store.hasCenter) {
            clng = store.centerLng
            clat = store.centerLat
            log("使用缓存的判定中心 (${"%.6f".format(clng)}, ${"%.6f".format(clat)})")
        } else {
            log("三点探测判定中心 ...")
            try {
                val est = Geo.estimateCenter(clng, clat) { qLng, qLat ->
                    val (ok, ri) = api.checkRange(qLng, qLat, store.dklb)
                    if (ok) ri.pcMi else null
                }
                clng = est[0]
                clat = est[1]
                store.centerLng = clng
                store.centerLat = clat
                log("判定中心 (${"%.6f".format(clng)}, ${"%.6f".format(clat)})")
            } catch (e: Exception) {
                log("判定中心探测失败，直接用输入坐标：${e.message}")
            }
        }

        // 4) 随机点 + 范围校验（不在范围内就换个点重试，最多 4 次）
        val radius = store.driftRadiusM
        var p = Geo.randomPointWithinRadius(clng, clat, radius)
        var range = api.checkRange(p[0], p[1], store.dklb).second
        var attempt = 1
        while (range.canDk == false && attempt < 4) {
            log("范围校验未通过（canDk=false），换一个随机点重试 ...")
            p = Geo.randomPointWithinRadius(clng, clat, radius)
            range = api.checkRange(p[0], p[1], store.dklb).second
            attempt++
        }
        log("范围校验 canDk=${range.canDk} 距离=${range.pcMi} 范围=${range.fwMi} 楼栋=${range.yxMc}（第 $attempt 个点）")

        if (range.canDk == false) {
            return Result.fail(
                Kind.FAILED, Err.COORD_RANGE, "不在打卡范围",
                "距判定中心 ${range.pcMi?.let { "%.0f 米".format(it) } ?: "未知"}，" +
                        "允许范围 ${range.fwMi?.let { "%.0f 米".format(it) } ?: "未知"}；已试 $attempt 个随机点"
            )
        }

        if (dryRun) {
            return Result(
                Kind.OK, "", "演练完成",
                "班次 ${info.dkbc}；坐标 (${"%.6f".format(p[0])}, ${"%.6f".format(p[1])})；canDk=${range.canDk}"
            )
        }

        // 5) 上报
        log("上报打卡 ...")
        val dkdz = store.dkdz.ifBlank { DEFAULT_DKDZ }
        val (_, msg) = api.submit(p[0], p[1], info.dkbc, dkdz)
        return Result(
            Kind.OK, "", "打卡成功",
            "班次 ${info.dkbc}；坐标 (${"%.6f".format(p[0])}, ${"%.6f".format(p[1])})" +
                    if (msg.isNotBlank()) "；$msg" else ""
        )
    }

    /**
     * 登录并把会话写回 Store；MFA/图形码会抛出可读异常。
     *
     * [allowPassword] = false 时**只**用 CASTGC 静默换票（后台续期用这条路径）：
     * 账密登录是"高风险动作"——连续失败会把账号顶进图形码状态，甚至触发锁定。
     * 另外加一道闸门：密码连错 2 次就停 6 小时，期间只用静默续期。
     */
    fun login(store: Store, ua: String, log: (String) -> Unit = {}, allowPassword: Boolean = true): Session {
        val jar = store.jar()
        val now = System.currentTimeMillis()

        if (!allowPassword) {
            log("静默续期（不动密码，已有 cookie ${jar.snapshot().size} 条）...")
            when (val o = Cas.silentTicketOutcome(jar, ua)) {
                is Cas.SilentOutcome.Ticket -> {
                    val (uid, lzc) = Cas.exchange(o.value, jar, ua)
                    return persist(store, jar, Cas.loginOther(uid, lzc, jar, ua), log)
                }
                is Cas.SilentOutcome.NoCookie ->
                    throw Cas.LoginException("没有 CAS 会话 cookie（需要完成一次网页认证）")
                is Cas.SilentOutcome.Transient ->
                    throw Cas.TransientError("静默续期这次没换到票据（${o.reason}）")
            }
        }

        if (store.passwordBlockUntil > now) {
            val waitMin = ((store.passwordBlockUntil - now) / 60000).coerceAtLeast(1)
            throw Cas.LoginException("密码登录已暂停 ${waitMin} 分钟（之前连续失败过，避免把账号顶进图形码）；可在 App 里点『一键登录』手动恢复")
        }

        log("CAS 登录中（UA 长度 ${ua.length}，已有 cookie ${jar.snapshot().size} 条）...")
        val session = try {
            Cas.resumeOrLogin(store.username.trim(), store.password, null, jar, ua) { m -> log("  $m") }
        } catch (e: Cas.LoginException) {
            store.passwordFails += 1
            if (store.passwordFails >= 2) {
                store.passwordBlockUntil = now + 6 * 3600_000L
                log("密码登录已连续失败 ${store.passwordFails} 次，暂停 6 小时（避免触发图形码/锁定）")
            }
            throw e
        }
        store.passwordFails = 0
        store.passwordBlockUntil = 0
        return persist(store, jar, session, log)
    }

    private fun persist(store: Store, jar: CookieJar, session: Session, log: (String) -> Unit): Session {
        store.token = session.token
        store.casual = session.casual
        if (session.name.isNotBlank()) store.name = session.name
        store.saveJar(jar)
        log("登录成功：${session.name}（${session.studentId}）")
        return session
    }

    /** dkdz 留空时用一个可读的默认地址，避免提交空字符串被服务端拒。 */
    const val DEFAULT_DKDZ = "湖南省长沙市岳麓区中南大学"
}
