# nsh 运行时与 TSX 反射
-keep class com.longbridge.nsh.** { *; }
-dontwarn com.longbridge.nsh.**

# kotlinx.serialization 的 @Serializable 数据类
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# ML Kit / CameraX 由各自的 consumer rules 处理，这里保留反射入口
-keep class com.google.mlkit.** { *; }
