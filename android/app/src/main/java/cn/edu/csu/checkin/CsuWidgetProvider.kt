package cn.edu.csu.checkin

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/** 卡片本体：状态全部由 [CsuWidget] 从 Store 现算，所以任何事件都只需重刷一次。 */
class CsuWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        CsuWidget.updateAll(ctx)
    }

    override fun onAppWidgetOptionsChanged(
        ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle
    ) {
        CsuWidget.updateAll(ctx)
    }
}
