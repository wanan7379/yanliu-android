plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** 基础设施层：日志 / JSON / HTTP / 前端的 WebView 桥 / 偏好 / 源开关。不依赖 data 与 ui。 */
android {
    namespace = "com.yanchi.music.core.lib"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 宿主机单测跑真实 okhttp / JSON：android.util.Log 这类桩返回默认值即可
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":model"))
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jsoup:jsoup:1.21.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
}
