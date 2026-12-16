package cn.edu.csu.checkin

/**
 * 错误码：让"日志里的一句话"可以直接被搜索、被截图、被对照。
 *
 * 约定：`E-<子系统>-<序号>`。子系统：
 * - `CRED` 账号配置
 * - `AUTH` 登录 / 二次认证
 * - `NET`  网络
 * - `API`  服务端返回的错误
 * - `BLOCK` 打卡班次
 * - `COORD` 坐标 / 范围
 * - `SUBMIT` 上报
 * - `INT`  内部异常
 * - `GATE` 权限闸门
 */
object Err {

    // 账号
    const val CRED_NO_ACCOUNT = "E-CRED-01"
    const val CRED_NO_PASSWORD = "E-CRED-02"
    const val CRED_NO_COORD = "E-CRED-03"

    // 登录
    const val AUTH_MFA = "E-AUTH-01"
    const val AUTH_CAPTCHA = "E-AUTH-02"
    const val AUTH_COOLDOWN = "E-AUTH-03"
    const val AUTH_FAILED = "E-AUTH-04"
    const val AUTH_NO_COOKIE = "E-AUTH-05"
    const val AUTH_TRANSIENT = "E-AUTH-06"

    // 网络
    const val NET_TIMEOUT = "E-NET-01"
    const val NET_IO = "E-NET-02"

    // 服务端
    const val API_ERROR = "E-API-01"
    const val API_NOT_JSON = "E-API-02"

    // 班次
    const val BLOCK_QUERY = "E-BLOCK-01"
    const val BLOCK_NOT_OPEN = "E-BLOCK-02"

    // 坐标
    const val COORD_RANGE = "E-COORD-01"
    const val COORD_PROBE = "E-COORD-02"

    // 上报
    const val SUBMIT_REJECTED = "E-SUBMIT-01"

    // 其它
    const val INT_UNKNOWN = "E-INT-01"

    // 权限
    const val GATE_DENIED = "E-GATE-01"

    /** 给每个错误码一句"该怎么办"，用于通知正文与详情弹窗。 */
    fun hint(code: String): String = when (code) {
        CRED_NO_ACCOUNT -> "在 App 的『账号』里填学号并保存。"
        CRED_NO_PASSWORD -> "token 已过期且没有保存密码：填一次密码并点『一键登录』。"
        CRED_NO_COORD -> "在『打卡位置』里点『用当前位置填入』，或手动填经纬度。"
        AUTH_MFA -> "点『一键登录』，在网页里完成一次短信验证（勾选『信任此设备』），之后可自动续期。"
        AUTH_CAPTCHA -> "账号被要求图形验证码：点『一键登录』在网页里手动过一次，通常当天就能恢复。"
        AUTH_COOLDOWN -> "为避免账号被锁，密码登录已自动暂停；可点『一键登录』用网页手动恢复。"
        AUTH_FAILED -> "检查学号/密码是否正确，或点『一键登录』确认网页能进。"
        AUTH_NO_COOKIE -> "点『一键登录』在网页里登录一次，App 会保存 CAS 会话用于静默续期。"
        AUTH_TRANSIENT -> "多为手机休眠/断网导致，App 会在 15 分钟后自动重试，通常无需处理。"
        NET_TIMEOUT, NET_IO -> "检查网络（校园网/VPN/流量）后点『立即打卡』重试。"
        API_ERROR -> "服务端拒绝了请求。若反复出现，把这条错误码和 requestId 一起反馈。"
        API_NOT_JSON -> "服务端返回了非 JSON（可能是网关拦截或登录态失效），稍后重试。"
        BLOCK_QUERY -> "服务端没返回打卡班次：确认当前是打卡日，或稍后再试。"
        BLOCK_NOT_OPEN -> "还没到打卡时段，到点会自动打；也可点『立即打卡』手动试。"
        COORD_RANGE -> "坐标不在允许范围：点『用当前位置填入』重新定位，或删掉缓存的判定中心后重试。"
        COORD_PROBE -> "三点探测失败：确认网络正常、位置真实；必要时清空判定中心缓存。"
        SUBMIT_REJECTED -> "服务端拒绝打卡：看上面的原因；若提示不在范围，重新定位后再试。"
        GATE_DENIED -> "按提示把缺失的系统权限补齐后再试。"
        else -> "把这条错误码连同日志一起反馈。"
    }

    /** 统一格式：`E-XXX-01 说明`。 */
    fun tag(code: String, message: String): String =
        if (code.isBlank()) message else "$code $message"
}
