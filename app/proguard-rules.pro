# 稳健 R8 规则（梯度 2a）：
# - 保留 -dontobfuscate 与行号，确保实车崩溃堆栈 100% 可读；
# - 保留 -dontoptimize，避免字节码重排影响车机隐藏 API 反射与诊断；
# - 仅保留 OEM 增强模式实际入口（Smali 钩子 + 融合 Manifest 组件 + com.ecarx.**），
#   让 R8 自动 Tree-Shaking 裁掉独立版桌面未使用的页面与组件，大幅瘦身 classes2.dex。

-dontobfuscate
-dontoptimize

# 保留堆栈文件名、行号及反射/注解元数据
-keepattributes SourceFile,LineNumberTable
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*

# 1. OEM 增强层全部入口（Smali 钩子 OemCardEnhancer、OemSettingsActivity、OemKeepAliveService、
#    OemScenePageHost、14 个桌面小组件 Provider 等）
-keep class com.cardesk.launcher.oem.** { *; }

# 2. 融合 Manifest 注册的其余四大组件（避免被误判为无引用）
-keep class com.cardesk.launcher.core.media.MediaNotificationListener { *; }
-keep class com.cardesk.launcher.cluster.ClusterLyricsService { *; }
-keep class com.cardesk.launcher.core.media.ArtworkProvider { *; }
-keep class com.cardesk.launcher.core.update.ApkFileProvider { *; }
-keep class com.cardesk.launcher.core.SystemOps$InstallResultReceiver { *; }
-keep class com.cardesk.launcher.core.TaskReceiver { *; }
-keep class com.cardesk.launcher.BootReceiver { *; }
-keep class com.cardesk.launcher.ui.OemKeyReceiver { *; }

# 3. 车机私有 SDK 命名空间
-keep class com.ecarx.** { *; }

# 4. 保留反射/JNI/序列化入口
-keepclasseswithmembers class * {
    public static void main(java.lang.String[]);
}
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
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
