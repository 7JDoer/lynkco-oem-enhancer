# 稳健精准 R8 规则（v2.2.0 手术刀级入口保留）：
# - 保留 -dontobfuscate 与 SourceFile/LineNumberTable，确保实车诊断堆栈 100% 明文可读；
# - 保留 -dontoptimize，避免字节码指令重排影响车机隐藏 API 反射与诊断；
# - 移除包级通配符 -keep class com.cardesk.launcher.oem.** { *; }，改为仅锁定：
#     1) Smali 钩子直接调用的 OemCardEnhancer 13 个静态入口方法；
#     2) 融合 AndroidManifest.xml 静态注册的 8 个四大组件构造入口（生命周期覆写由 proguard-android.txt 自动保留）；
#     3) 车机私有 SDK 命名空间 com.ecarx.**；
#   让 R8 对 com.cardesk.launcher.** 全包执行跨模块未使用类与未使用方法精确 Tree-Shaking。

-dontobfuscate
-dontoptimize

# 保留堆栈文件名、行号及反射/注解元数据
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# 1. Smali 注入钩子精确入口（与 tools/build-oem-enhanced-launcher.sh 一一对应）
-keep class com.cardesk.launcher.oem.OemCardEnhancer {
    public static void onLauncherResume(android.app.Activity);
    public static void onLauncherPause(android.app.Activity);
    public static void onLauncherStop(android.app.Activity);
    public static void onLauncherDestroy(android.app.Activity);
    public static void onLauncherNewIntent(android.app.Activity, android.content.Intent);
    public static boolean returnToOemHome(android.app.Activity);
    public static void onWorkspaceEditModeChanged(android.view.ViewGroup, boolean);
    public static java.util.ArrayList filterBindScreenIds(java.lang.Object, java.util.ArrayList, int);
    public static void onDesktopScreensBound(java.lang.Object, int);
    public static boolean shouldSkipDesktopAppWidget(java.lang.Object);
    public static boolean shouldConsumeDesktopLongClick(java.lang.Object, android.view.View);
    public static java.util.ArrayList filterVirtualScreenIdsCopy(java.util.ArrayList);
    public static void detachViewFromParentIfNeeded(android.view.View);
}

# 2. 融合 Manifest 静态注册的 8 个 Android 组件入口（与 AndroidManifest.xml / build-oem-enhanced-launcher.sh 严格对齐）
-keep class com.cardesk.launcher.oem.OemSettingsActivity { public <init>(); }
-keep class com.cardesk.launcher.oem.OemKeepAliveService { public <init>(); }
-keep class com.cardesk.launcher.core.media.MediaNotificationListener { public <init>(); }
-keep class com.cardesk.launcher.core.media.ArtworkProvider { public <init>(); }
-keep class com.cardesk.launcher.core.update.ApkFileProvider { public <init>(); }
-keep class com.cardesk.launcher.core.SystemOps$InstallResultReceiver { public <init>(); }
-keep class com.cardesk.launcher.BootReceiver { public <init>(); }
-keep class com.cardesk.launcher.ui.OemKeyReceiver { public <init>(); }

# 3. 车机私有 SDK 命名空间
-keep class com.ecarx.** { *; }

# 4. 保留 JNI/序列化标准入口
-keepclasseswithmembernames class * {
    native <methods>;
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    !static !transient <fields>;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectOutputStream);
    private void readObjectNoData();
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
