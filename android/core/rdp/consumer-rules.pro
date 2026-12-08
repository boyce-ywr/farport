# JNI：libwaypoint-rdp.so 按名字找这些类和方法（third_party/freerdp/jni/waypoint_rdp.c），不能被 R8 改名或删掉。
# 包名必须与 so 导出的 JNI 符号一致（Java_com_ywr_waypoint_core_rdp_RdpNative_*），改名会导致 RDP 静默失效（v1.2.0 的事故）。
-keep class com.ywr.waypoint.core.rdp.RdpNative { native <methods>; }
-keep interface com.ywr.waypoint.core.rdp.RdpNative$Callback { *; }
-keep class * implements com.ywr.waypoint.core.rdp.RdpNative$Callback {
    void onConnected(int, int);
    void onResize(int, int);
    void onUpdate(int, int, int, int);
    java.lang.String[] onAuthenticate(java.lang.String, java.lang.String, int);
    int onVerifyCertificate(java.lang.String, int, java.lang.String, java.lang.String, java.lang.String, java.lang.String, java.lang.String, int);
    void onClipboard(java.lang.String);
    void onDisconnected(int, java.lang.String);
}
