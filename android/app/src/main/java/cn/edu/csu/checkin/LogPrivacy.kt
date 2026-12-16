package cn.edu.csu.checkin

/** 日志边界的兜底过滤。命中敏感字段后舍弃整行余下部分，避免留下带空格的值或后续 Cookie。 */
internal object LogPrivacy {
    private const val MASK = "[已隐藏]"
    private val sensitive = Regex(
        """登录成功[：:]|判定中心|坐标|经纬度|距离[：:=]|楼栋|https?://|bearer\s+|(?:ST|TGT)-[\w-]+|""" +
            """(?:学号|姓名|账号|用户名|密码|验证码|密钥|票据|经度|纬度|地址|student_?id|user_?id|username|name|account|password|pwd|token|cookie|authorization|ticket|castgc|jsessionid|session_?id|casual|secret|otp|fingerprint|multifactor|dynamic_?code|auth_?code|reauthtype|uuid|state|code|lat(?:itude)?|lng|lon(?:gitude)?|yxMc)["']?[ \t]*[:：=]""",
        RegexOption.IGNORE_CASE
    )
    private val numeric = Regex("""[-+]?\d{1,3}\.\d{4,}|\d{7,}""")

    fun redact(text: String): String = text.lineSequence().joinToString("\n") { line ->
        val hit = sensitive.find(line)
        val safe = if (hit == null) line else line.take(hit.range.first) + MASK
        numeric.replace(safe, MASK)
    }

    fun crashReport(error: Throwable): String = buildString {
        var current: Throwable? = error
        repeat(5) {
            val cause = current ?: return@buildString
            appendLine(cause.javaClass.name)
            cause.stackTrace.take(48).forEach { appendLine("    at $it") }
            current = cause.cause
        }
    }.let(::redact)
}
