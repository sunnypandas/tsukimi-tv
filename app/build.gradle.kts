import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// 弹幕服务的私密配置放在 local.properties（不入库），也可以运行时在手机控制台里填写。
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

fun quoted(key: String): String = "\"" + localProps.getProperty(key, "")
    .replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("\r", "\\r")
    .replace("\n", "\\n")
    .replace("\t", "\\t") + "\""

android {
    namespace = "com.panpan.tsukimi"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.panpan.tsukimi"
        minSdk = 24
        targetSdk = 36
        versionCode = 6
        versionName = "0.3.2"

        buildConfigField("String", "DANDAN_APP_ID", quoted("dandanplay.appId"))
        buildConfigField("String", "DANDAN_APP_SECRET", quoted("dandanplay.appSecret"))
        buildConfigField("String", "DANMU_API_URL", "\"\"")
        buildConfigField("String", "DANMU_API_TOKEN", "\"\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        val storePath = localProps.getProperty("signing.storeFile")?.takeIf { it.isNotBlank() }
        if (storePath != null && rootProject.file(storePath).exists()) {
            create("customRelease") {
                storeFile = rootProject.file(storePath)
                storePassword = localProps.getProperty("signing.storePassword") ?: ""
                keyAlias = localProps.getProperty("signing.keyAlias") ?: ""
                keyPassword = localProps.getProperty("signing.keyPassword") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            buildConfigField("String", "DANMU_API_URL", quoted("danmuApi.url"))
            buildConfigField("String", "DANMU_API_TOKEN", quoted("danmuApi.token"))
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 优先使用 local.properties 配置的专属签名（跨机器/CI 覆盖安装不失效），未配置时回退 debug 签名
            signingConfig = signingConfigs.findByName("customRelease") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }

    lint {
        // Media3 的 @UnstableApi 仅是稳定性提示，本项目直接使用
        disable += "UnsafeOptInUsageError"
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // 焦点回归测试（Robolectric + Compose UI Test）需要应用资源
        unitTests.isIncludeAndroidResources = true
    }
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.webkit)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material.icons)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
    implementation(libs.tv.material)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.ui)
    implementation(libs.media3.datasource.okhttp)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.jsoup)
    implementation(libs.jsoup.xpath) {
        exclude(group = "org.jsoup", module = "jsoup")
    }
    implementation(libs.zxing.core)
    implementation(libs.nanohttpd)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
