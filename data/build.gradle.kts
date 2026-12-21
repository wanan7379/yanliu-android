plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** 数据层：各平台的源实现（B 站 / 抖音 / 网易云 / 咪咕 …）、本地缓存与解析器。依赖 `:core` 与 `:model`。 */
android {
    namespace = "com.yanchi.music.data.lib"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // 声明式源的单元测试要在 JVM 上跑真实的 okhttp 请求：android.util.Log 这类桩返回默认值即可
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":model"))
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jsoup:jsoup:1.21.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
}

/**
 * 声明式源的单元测试会打真实接口，这两条只影响测试 JVM，不改 App 行为：
 * - 宿主机只有 IPv4 出口，JVM 默认先试 AAAA，会直接 Network is unreachable 而不回退；
 * - jdk17 自带 cacerts 比系统证书库旧，xmfwav 那类站点的链在里面补不全，改用系统库。
 */
tasks.withType<Test>().configureEach {
    systemProperty("java.net.preferIPv4Stack", "true")
    val systemCacerts = file("/etc/ssl/certs/java/cacerts")
    if (systemCacerts.exists()) {
        systemProperty("javax.net.ssl.trustStore", systemCacerts.absolutePath)
    }
}
