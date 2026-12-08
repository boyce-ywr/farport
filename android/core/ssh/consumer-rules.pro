# MINA sshd 大量用反射/按类名加载（SecurityProviderRegistrar、IoServiceFactoryFactory、BuiltinXXX 枚举等），
# 这里整体保留，换取稳定；体积代价见 PR 说明。
-keep class org.apache.sshd.** { *; }
-keep class net.i2p.crypto.eddsa.** { *; }
-dontwarn org.apache.sshd.**
-dontwarn net.i2p.crypto.eddsa.**
-dontwarn org.slf4j.**
-dontwarn javax.management.**
-dontwarn javax.security.auth.**
-dontwarn org.bouncycastle.**
-dontwarn org.apache.tomcat.jni.**
-dontwarn org.ietf.jgss.**
-dontwarn sun.security.**
