# R8 规则（slim 构建专用；debug 不混淆，release 目前也没开 minify）
#
# 判断依据：混淆最容易打穿的是「靠字符串/反射找类」的库。逐项核对过本工程：
#   - 业务代码：零 Class.forName、零 getDeclaredField、零 getIdentifier，
#     所有资源走 R.xxx 静态引用，R8 能全程追踪。
#   - Moshi：全部 @JsonClass(generateAdapter = true) + KSP codegen，
#     运行时靠「类名 + JsonAdapter 后缀」反射加载，所以必须保名字。
#   - Room / ML Kit：自带 consumer rules，这里不重复。
#   - 桌面小组件：在 Manifest 里声明，AGP 自动 keep。

# ── 行号 ──────────────────────────────────────────────────────
# 堆栈要能对上源码行号。瘦身版一旦崩了，没有行号等于没法查。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ── Moshi codegen ─────────────────────────────────────────────
# Util.generatedJsonAdapterName() 拼的是 "<原类名>JsonAdapter" 再 Class.forName。
# 只 keepnames：保留名字，但允许 R8 照常删除、裁剪、内联，不增加体积。
-keepnames class **JsonAdapter

# @JsonClass 标注的模型类要保住无参构造，否则生成的 adapter 实例化不到。
-keepclasseswithmembers class * {
    @com.squareup.moshi.JsonClass <init>(...);
}

-dontwarn com.squareup.moshi.**

# ── OkHttp ────────────────────────────────────────────────────
# OkHttp 对 Conscrypt / BouncyCastle / 多个可选 TLS 后端有软引用，
# 这些类在 Android 上不参与编译，R8 会报找不到。
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ── ML Kit 中文 OCR ──────────────────────────────────────────
# 这套 internal 实现类之间用「包内可见的字段直接赋值」互相配合，
# 一旦被合并/重排就会变成 null 字段（实测过，见 gradle.properties 里
# enableR8.fullMode 那段注释）。整包保留，代价只有几十 KB，
# 换 OCR 这条核心链路稳。
-keep class com.google.mlkit.vision.text.** { *; }

# ── 桌面小组件 ────────────────────────────────────────────────
# WidgetRefresher 用 Provider::class.java 直接实例化，编译期引用，本来就不会被裁。
# 这里只防一种情况：RemoteViews 里把 Provider 当字符串传给系统。
-keep class com.example.widget.ScheduleWidgetProvider { <init>(); }
-keep class com.example.widget.TodoWidgetProvider { <init>(); }
