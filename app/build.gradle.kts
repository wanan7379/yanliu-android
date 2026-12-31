import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * 版本号规则：小功能 x.x.x 自增；新功能 x.x.0；大版本 x.0.0。后缀拼接构建时间。
 *
 * `-Pvn` / `-Pvc` 由 CI 从 tag 传进来（见 .github/workflows/release.yml）：
 * tag 形如 `v0.27.14-330` → versionName 前缀 0.27.14、versionCode 330。
 * 不传则用下面的默认值，本机手动出包照旧。
 */
val appVersionName = providers.gradleProperty("vn").getOrElse("0.27.16") +
    "-" + SimpleDateFormat("MMddHHmm").format(Date())
val appVersionCode = providers.gradleProperty("vc").map(String::toInt).getOrElse(332)

val keystoreProps = Properties().apply {
    val file = rootProject.file("keystore.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "com.yanchi.music"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    signingConfigs {
        create("release") {
            if (keystoreProps.isNotEmpty()) {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "com.yanchi.music"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        // 方法数超 64K 时自动拆成 classes.dex / classes2.dex…（现在 R8 后 34.5k，还没触发拆分）
        multiDexEnabled = true
        versionName = appVersionName
        // 念澄口径：安装包只编 arm64。prebuilt AAR 自带的 .so 之前会四个 ABI 全打进去，
        // 这里统一收口到 arm64-v8a（真机 vivo V2361A 就是 arm64）
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
        )
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":model"))
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":player"))
    implementation(project(":ui"))

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.media3.exoplayer)
    // 直播原生播放走 HLS：HlsMediaSource 在这个 artifact 里，media3-exoplayer 本身不含
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.ui)
    implementation(libs.androidx.media3.session)

    implementation(libs.okhttp)
    implementation(libs.jsoup)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
