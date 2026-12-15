import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// 构建参数：支持通过 -P 覆盖目标包名、平台签名目录、版本号及多车机目标配置
val oemPackage = (project.findProperty("oemPackage") as String?)?.trim().orEmpty().ifEmpty { "ecarx.launcher3" }

val platformKeyFile = (project.findProperty("oemPlatformKeyDir") as String?)
    ?.trim()
    ?.takeIf { it.isNotEmpty() }
    ?.let { rootProject.file(it).resolve("cardesk-platform.jks") }
    ?: rootProject.file("platform-key/cardesk-platform.jks")

val versionProps = Properties().apply {
    val f = rootProject.file("version.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val defaultVersionCode = versionProps.getProperty("versionCode")?.trim()?.toIntOrNull() ?: 4390
val defaultVersionName = versionProps.getProperty("versionName")?.trim().orEmpty().ifEmpty { "2.0.0" }
val versionCodeOverride = (project.findProperty("oemVersionCode") as String?)?.toIntOrNull() ?: defaultVersionCode
val versionNameOverride = (project.findProperty("oemVersionName") as String?)?.trim().orEmpty().ifEmpty { defaultVersionName }

// 多车机目标配置（由 targets/<target>.env 通过 build-oem-enhanced-launcher.sh 传入）
val oemTarget = (project.findProperty("oemTarget") as String?)?.trim().orEmpty().ifEmpty { "820a" }
val oemUpdatePrefix = (project.findProperty("oemUpdatePrefix") as String?)?.trim()?.trim('/').orEmpty().ifEmpty { "oem-enhancer" }
val oemDockHeightDp = (project.findProperty("oemDockHeightDp") as String?)?.toIntOrNull() ?: 112
val oemDockRroAsset = (project.findProperty("oemDockRroAsset") as String?)?.trim() ?: "oem-dock-glass-overlay.apk"
val oemDockRroPkg = (project.findProperty("oemDockRroPkg") as String?)?.trim() ?: "com.cardesk.oemdock.glass.overlay"
val oemDockRroVersion = (project.findProperty("oemDockRroVersion") as String?)?.toIntOrNull() ?: 3
val oemSystemUiPluginAsset = (project.findProperty("oemSystemUiPluginAsset") as String?)?.trim().orEmpty()
val oemSystemUiPluginPkg = (project.findProperty("oemSystemUiPluginPkg") as String?)?.trim().orEmpty()
val oemSystemUiPluginVersion = (project.findProperty("oemSystemUiPluginVersion") as String?)?.toIntOrNull() ?: 0
val oemMediaCenterAsset = (project.findProperty("oemMediaCenterAsset") as String?)?.trim().orEmpty()
val oemMediaCenterPkg = (project.findProperty("oemMediaCenterPkg") as String?)?.trim().orEmpty()
val oemMediaCenterVersion = (project.findProperty("oemMediaCenterVersion") as String?)?.toIntOrNull() ?: 0

android {
    namespace = "com.cardesk.launcher"
    // 保持 compileSdk/targetSdk=29 以兼容车机私有 SDK 及隐藏 API 反射
    compileSdk = 29

    defaultConfig {
        applicationId = oemPackage
        minSdk = 26
        targetSdk = 29
        versionCode = versionCodeOverride
        versionName = versionNameOverride.ifEmpty { "2.0.0" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "OEM_TARGET", "\"$oemTarget\"")
        buildConfigField("String", "OEM_UPDATE_PREFIX", "\"$oemUpdatePrefix\"")
        buildConfigField("int", "OEM_DOCK_HEIGHT_DP", "$oemDockHeightDp")
        buildConfigField("String", "OEM_DOCK_RRO_ASSET", "\"$oemDockRroAsset\"")
        buildConfigField("String", "OEM_DOCK_RRO_PKG", "\"$oemDockRroPkg\"")
        buildConfigField("int", "OEM_DOCK_RRO_VERSION", "$oemDockRroVersion")
        buildConfigField("String", "OEM_SYSTEMUI_PLUGIN_ASSET", "\"$oemSystemUiPluginAsset\"")
        buildConfigField("String", "OEM_SYSTEMUI_PLUGIN_PKG", "\"$oemSystemUiPluginPkg\"")
        buildConfigField("int", "OEM_SYSTEMUI_PLUGIN_VERSION", "$oemSystemUiPluginVersion")
        buildConfigField("String", "OEM_MEDIACENTER_ASSET", "\"$oemMediaCenterAsset\"")
        buildConfigField("String", "OEM_MEDIACENTER_PKG", "\"$oemMediaCenterPkg\"")
        buildConfigField("int", "OEM_MEDIACENTER_VERSION", "$oemMediaCenterVersion")
    }

    buildFeatures {
        buildConfig = true
    }

    // 平台签名（存在 platform-key 时自动启用，否则退回 debug 签名）
    signingConfigs {
        create("platform") {
            if (platformKeyFile.exists()) {
                storeFile = platformKeyFile
                storePassword = "cardesk"
                keyAlias = "cardesk"
                keyPassword = "cardesk"
            }
        }
    }

    buildTypes {
        release {
            // 仅裁剪未用代码与资源，不混淆、不优化（见 proguard-rules.pro）
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android.txt"), "proguard-rules.pro")
        }
        create("system") {
            // 继承 release 配置；需要调试时可传 -PoemDebuggable=true
            initWith(getByName("release"))
            val debuggableOverride = (project.findProperty("oemDebuggable") as String?)?.toBoolean() == true
            isDebuggable = debuggableOverride
            signingConfig = if (platformKeyFile.exists()) {
                signingConfigs.getByName("platform")
            } else {
                signingConfigs.getByName("debug")
            }
            applicationIdSuffix = ""
            versionNameSuffix = (project.findProperty("oemSystemSuffix") as String?) ?: "-oem"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        checkReleaseBuilds = false
    }

    kotlinOptions {
        jvmTarget = "1.8"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "3g"
        }
    }
}

dependencies {
    // 零三方运行时依赖，纯 Android framework API 实现
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.12.2")
    androidTestImplementation("androidx.test:runner:1.3.0")
}
