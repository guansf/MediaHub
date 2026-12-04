# =============================================================================
# release 混淆规则
#
# 这份文件的每一条 keep 都对应一个「编译期完全正常、装到手机上才开始崩」的坑：
# 静态引用链被 R8 看得见，字符串里的类名、已编译好的外部 jar 引用，它看不见。
# 改动前先想清楚引用方是谁：Kotlin 代码直接调用 → 不用 keep；字符串/外部产物引用 → 必须 keep。
# =============================================================================

# 崩溃堆栈保留源文件名与行号。
# 混淆后默认只剩无意义的 "a.b.c(Unknown Source)"，真机上报一次崩溃就再也定不到行。
# 这一项对体积几乎无影响，是唯一不能省的可观测性。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# -----------------------------------------------------------------------------
# 1. Python 运行时（Chaquopy）
#
# src/main/python/mediahub_lib.py 里是这么取宿主的：
#     PyBridge = jclass("com.example.mediahub.PyBridge")
# 类名是**字符串**。R8 看不到这条引用，一旦把 PyBridge 重命名成 a.b.c，
# Python 侧 jclass 直接抛 ClassNotFoundException —— 表现是所有 Python 爬虫
# 在 release 包里全废，而 debug 包一切正常。
# 方法名同理：Python 侧按名字调 req / post / log，混淆后名字对不上。
# -----------------------------------------------------------------------------
-keep class com.example.mediahub.PyBridge { *; }

# Chaquopy 自身：JNI 侧按类名/方法名回调 Java 层，其 AAR 未提供 consumer 规则。
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**

# -----------------------------------------------------------------------------
# 2. 动态爬虫 ABI（宿主对外的全部可反射面）
#
# JAR 是**外部预先编译**的产物（用户导入或演练资产），字节码里写死的类名就是字符串：
#     implements com.example.mediahub.core.dynamic.DynamicSpiderAbi
#     invokestatic com/example/mediahub/core/dynamic/SpiderNetBridge.req(...)
# R8 看不到这两条边。第一版只 keep 了接口，结果真机 release 包点「JAR 爬虫」：
#     dynamic home failed: NoClassDefFoundError: SpiderNetBridge
# （debug 包完全正常，因为不混淆）。所以这里按「包」而不是按「类」保：
# 整个 dynamic 包的 public 成员都是给外部脚本/jar 用的 ABI，名字不能动。
# 私有实现仍会被优化，代价可接受。
# -----------------------------------------------------------------------------
-keep class com.example.mediahub.core.dynamic.** { public *; }
-keep interface com.example.mediahub.core.dynamic.DynamicSpiderAbi { *; }

# -----------------------------------------------------------------------------
# 3. Rhino JS 引擎
#
# Rhino 内部大量使用反射与动态属性访问（Scriptable 的属性表按字符串索引方法），
# 且它会自己 new 出解释器类。这类库一旦被裁剪，症状往往是脚本执行到某个
# 分支才抛 ClassNotFound / NoSuchMethod，极难复现。整包 keep，体积代价可接受。
# -----------------------------------------------------------------------------
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**
# Rhino 带的 tools 包（shell/调试器）引用了 Android 上不存在的 AWT/Swing 类，
# 只用引擎本身，这些警告直接忽略。
-dontwarn java.awt.**
-dontwarn javax.swing.**

# 注入到 JS 沙箱的宿主函数（req / log）由 Rhino 按 Scriptable 接口动态调用，
# 保留其实现类，避免属性查找时方法被裁掉。
-keep class com.example.mediahub.core.dynamic.JsSpiderHost$* { *; }

# -----------------------------------------------------------------------------
# 4. TVBox / catvod 生态垫片
#
# 配置里 csp_Xxx 站点的实现全在**外部 jar** 里，那些字节码写死了：
#     super com/github/catvod/crawler/Spider
#     invokevirtual com/github/catvod/crawler/Spider;.homeContent:(Z)Ljava/lang/String;
# 宿主必须提供同名同签名的类。R8 只看得到我们自己 Kotlin 里的 `CatVodSpider::class.java`
# 类型引用，看不到 jar 侧那条边，于是默认会重命名/裁剪这些类。
# 真机表现（本轮实测）：壳 jar 能解出真 dex，但一解析父类就
#     NoClassDefFoundError: Failed resolution of Lcom/github/catvod/crawler/Spider;
# APK 里搜 `com/github/catvod/crawler/Spider` 是 -1，即类名已被混淆掉。
# debug 包正常、release 包必现 —— 和第 2 节是完全同一个坑。
#
# 顺带保住 jar 会直接引用的三套第三方 runtime：它们的类名同样由 jar 字节码写死，
# 被重命名后 jar 里 `new com.google.gson.Gson()` 一样会 NoClassDefFoundError。
# -----------------------------------------------------------------------------
-keep class com.github.catvod.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.jsoup.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-dontwarn com.github.catvod.**

# -----------------------------------------------------------------------------
# 5. 其他
# -----------------------------------------------------------------------------

# 枚举的 values()/valueOf() 在部分路径下被反射调用；项目里枚举不多，整表保留更省心。
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Parcelable / Serializable 的 CREATOR 字段按名反射取。
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
