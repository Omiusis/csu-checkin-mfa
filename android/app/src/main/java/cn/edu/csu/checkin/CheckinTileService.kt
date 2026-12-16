package cn.edu.csu.checkin

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * 下拉快捷开关里的"一键打卡"磁贴。
 *
 * 存在的理由：ColorOS 上从桌面/下拉点一下，比"解锁 → 找图标 → 打开 App → 点按钮"快得多，
 * 而且是唯一能在不打开 App 的情况下手动触发打卡的入口（卡片也算一个）。
 */
class CheckinTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        val ok = RunService.start(this, refreshOnly = false, force = true)
        if (!ok) {
            // 前台服务被系统拒绝（比如后台启动限制）时退回 WorkManager
            Scheduler.enqueueRun(this, force = true)
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val store = Store(this)
        tile.label = getString(R.string.app_name)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat)
        tile.state = if (store.lastOkToday) Tile.STATE_INACTIVE else Tile.STATE_ACTIVE
        tile.contentDescription = when {
            store.lastOkToday -> "今天已打卡"
            store.autoEnabled -> "点一下立即打卡（自动打卡已开启）"
            else -> "点一下立即打卡"
        }
        tile.updateTile()
    }
}
