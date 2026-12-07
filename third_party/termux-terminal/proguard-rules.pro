# Waypoint fork: consumer 规则。JNI 符号名绑定在 com.termux.terminal.JNI 上，类名与 native 方法不能被混淆。
-keep class com.termux.terminal.JNI { native <methods>; }
