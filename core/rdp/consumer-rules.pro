# JNI：libwaypoint-rdp.so 按名字找这些类和方法（third_party/freerdp/jni/waypoint_rdp.c），不能被 R8 改名或删掉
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
