# CSU 轻提醒 1.16.0-preview1

独立 Android 预览应用 `campus.air`，与旧客户端并排安装。入口为 `src/main/java/campus/air/Home.java`。学校页面由外部浏览器打开，用户自行完成操作后可在首页标记或撤销。标记不与校方同步。首页展示最近七天，旧标记保留至清空或卸载。系统闹钟由时钟应用管理，请确认重复日期及设备时区，卸载不会代为删除闹钟。

右上角菜单支持系统选图、恢复渐变、主题、隐私说明及数据清除。壁纸仅保存最长边 768 px 的本机副本。不导入旧版数据，也不会删除旧客户端保存的密码。

构建入口 `run.cmd` 使用本工作区的 JDK 21、Gradle 8.7、AGP 8.5.2、SDK 34 和离线 Robolectric 镜像。任务为 assembleDebug、testDebugUnitTest、lintDebug。调试包在 `build/outputs/apk/debug/CampusAirPreview-debug.apk`。报告和软件模拟图位于 `build/reports/`。测试依赖见 `build.gradle`，未引入第三方运行库。

模拟覆盖浅色、深色、合成背景和本地标记切换。API 33+ 硬件折射、ColorOS 15 边缘布局、时钟接收行为与学校入口仍需真机确认。此包仅供试用。
