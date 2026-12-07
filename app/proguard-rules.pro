# OkHttp / kotlinx.serialization 由 R8 全量优化，保留反射入口
-keepattributes *Annotation*, InnerClasses
-dontwarn kotlinx.serialization.**
-dontwarn okhttp3.**
-dontwarn org.slf4j.**
