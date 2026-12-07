-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# ONNX Runtime JNI (AAR does not bundle consumer rules)
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# SQLCipher JNI
-keep class net.zetetic.** { *; }

# Room entities, DAOs, embedded/relation models, and app data layer
-keep class com.pictag.app.data.** { *; }
-keep class * extends androidx.room.RoomDatabase { *; }

# Manifest components & launcher aliases
-keep class com.pictag.app.MainActivity { *; }
-keep class com.pictag.app.PicTagApplication { *; }
-keep class com.pictag.app.TaggingService { *; }
-keep class com.pictag.app.Launcher* { *; }

# Preserve all native JNI entry points
-keepclasseswithmembernames class * {
    native <methods>;
}

# ── R8 运行期反射/服务发现（release 包必须，否则冷启动就崩）───────────────────
# kotlinx.coroutines：Dispatchers.Main 通过 ServiceLoader 找 MainDispatcherFactory，
# 找不到会退回 Default，表现为“界面永不刷新”，比崩溃更难查。
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-dontwarn kotlinx.coroutines.**

# DataStore / Paging / Lifecycle：都是靠泛型签名 + 反射构造
-keep class androidx.datastore.** { *; }
-dontwarn androidx.datastore.**
-keep class androidx.paging.** { *; }
-dontwarn androidx.paging.**
-keep class androidx.lifecycle.** { *; }

# Room 生成代码里的 Dao 实现是反射实例化的
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Compose 运行时不需要全量 keep，但保留可组合函数的元数据有助于堆栈可读性
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ONNX Runtime 的可选后端（NNAPI/QNN）在 AAR 里是软引用
-dontwarn ai.onnxruntime.platform.**
-dontwarn org.slf4j.**

# SQLCipher 4.x 依赖的 JNI 与可选 provider
-dontwarn net.zetetic.**
-dontwarn org.sqlite.**

# 加密/归档用到的 JCA provider 名称是运行时拼出来的
-keep class javax.crypto.** { *; }
-dontwarn javax.crypto.**
