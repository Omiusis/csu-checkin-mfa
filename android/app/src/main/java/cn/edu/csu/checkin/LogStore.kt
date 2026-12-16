package cn.edu.csu.checkin

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 文件日志：按天滚动，只保留最近 [KEEP_DAYS] 天。
 *
 * 为什么不用 SharedPreferences 存：SP 是"整串覆盖写"，日志一多就要反复重写并且没有时间边界；
 * 真正需要"事后查昨晚发生了什么"时，按天分文件的追加写更可靠，也能自动过期清理。
 */
object LogStore {

    /** 只保留最近 7 天（用户要求：最多一周，防止堆积）。 */
    const val KEEP_DAYS = 7

    private const val DIR_NAME = "logs"
    private val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
    private val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val lock = Any()

    @Volatile
    private var lastPruneAt = 0L

    fun dir(ctx: Context): File = File(ctx.applicationContext.filesDir, DIR_NAME)

    /** 追加一行（自动加时间戳）。任何 IO 异常都不允许影响主流程。 */
    fun append(ctx: Context, line: String) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            try {
                val d = dir(ctx)
                if (!d.exists()) d.mkdirs()
                val f = File(d, dayFmt.format(Date(now)) + ".log")
                val safe = LogPrivacy.redact(line.replace('\r', ' ').replace('\n', ' '))
                f.appendText("[${stamp.format(Date(now))}] $safe\n", Charsets.UTF_8)
            } catch (_: Exception) {
                // 日志写失败不能影响打卡
            }
        }
        if (now - lastPruneAt > 3_600_000L) {
            lastPruneAt = now
            prune(ctx)
        }
    }

    /** 删除超过 [KEEP_DAYS] 天的日志文件；文件名不是 yyyy-MM-dd.log 的一律忽略。 */
    fun prune(ctx: Context) {
        // 保留"今天 + 前 6 天"= 恰好 7 个文件
        val cutoff = System.currentTimeMillis() - (KEEP_DAYS - 1) * 24L * 3600_000L
        val cutoffDay = dayFmt.format(Date(cutoff))
        synchronized(lock) {
            val files = dir(ctx).listFiles() ?: return
            for (f in files) {
                val name = f.name
                if (!name.endsWith(".log")) continue
                val day = name.removeSuffix(".log")
                if (day.length != 10) continue
                // 文件名按 ISO 日期排序等价于按时间排序，直接比字符串即可
                if (day < cutoffDay) {
                    try {
                        f.delete()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    /** 最近 [maxLines] 行（按时间顺序，跨天拼接）。 */
    fun recent(ctx: Context, maxLines: Int = 400): String {
        val files = sortedFiles(ctx)
        if (files.isEmpty()) return ""
        val lines = ArrayList<String>()
        for (f in files) {
            try {
                lines.addAll(f.readLines(Charsets.UTF_8))
            } catch (_: Exception) {
            }
        }
        val keep = if (lines.size > maxLines) lines.subList(lines.size - maxLines, lines.size) else lines
        // 读取时也过滤升级前写入的日志。
        return keep.joinToString("\n", transform = LogPrivacy::redact)
    }

    /** 指定某一天（yyyy-MM-dd）的全部行。 */
    fun day(ctx: Context, day: String): String {
        val f = File(dir(ctx), "$day.log")
        return try {
            if (f.exists()) LogPrivacy.redact(f.readText(Charsets.UTF_8).trimEnd('\n')) else ""
        } catch (e: Exception) {
            ""
        }
    }

    fun days(ctx: Context): List<String> =
        sortedFiles(ctx).map { it.name.removeSuffix(".log") }

    /** 日志占用（人类可读），用于设置页显示"日志最多保留 7 天"。 */
    fun sizeText(ctx: Context): String {
        val bytes = sortedFiles(ctx).sumOf { it.length() }
        return when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
        }
    }

    fun clear(ctx: Context) {
        synchronized(lock) {
            runCatching { File(ctx.noBackupFilesDir, "last-crash.txt").delete() }
            dir(ctx).listFiles()?.forEach {
                try {
                    it.delete()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun sortedFiles(ctx: Context): List<File> =
        (dir(ctx).listFiles() ?: emptyArray())
            .filter { it.name.endsWith(".log") && it.length() > 0 }
            .sortedBy { it.name }
}
