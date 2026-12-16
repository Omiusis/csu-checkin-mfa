# R8 规则（release 开启压缩，debug 不压缩）

# 本应用的所有组件（Activity/Service/Receiver/Tile/AppWidgetProvider/Worker）
# 都是"按名字被系统或 WorkManager 创建"的，保留整包最稳，体积代价很小。
-keep class cn.edu.csu.checkin.** { *; }

# WorkManager 用反射实例化 Worker；androidx.work 自带 consumer rules 已覆盖，
# 这里再显式声明一次，防止升级 AGP / WorkManager 后规则变化。
-keep class * extends androidx.work.ListenableWorker { *; }
-keep class * extends androidx.work.Worker { *; }

# 我们只做 DES/AES 的纯字节运算，不涉及任何反射式加密实现
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.**
