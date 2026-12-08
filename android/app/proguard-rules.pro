# Waypoint 混淆规则（M0 为空，随各模块补齐）
-keepattributes SourceFile,LineNumberTable

# RDP 的 JNI 入口：包名必须与 libwaypoint-rdp.so 导出的 JNI 符号一致（Java_com_ywr_waypoint_core_rdp_RdpNative_*），
# 改名会导致 RDP 静默失效（v1.2.0 的事故）。core/rdp/consumer-rules.pro 里已有同样的 keep，这里再写一遍防止以后被顺手删掉。
-keep class com.ywr.waypoint.core.rdp.RdpNative { native <methods>; }
