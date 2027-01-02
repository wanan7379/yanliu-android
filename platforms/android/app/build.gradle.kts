import java.util.Properties

plugins {
    id("com.android.application")
    // The Flutter Gradle Plugin must be applied after the Android and Kotlin Gradle plugins.
    id("dev.flutter.flutter-gradle-plugin")
}

// 发布签名凭据只从本地被忽略文件或环境变量读取，绝不写入仓库。
// 查找顺序：仓库根目录 keystore.properties；若直接以 platforms/android 为工程根，则回退到上两级。
val keystorePropertiesFile = listOf(
    rootProject.file("keystore.properties"),
    rootProject.file("../../keystore.properties"),
).firstOrNull { it.isFile }

val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile != null) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

fun signingValue(property: String, envVar: String): String? =
    System.getenv(envVar)?.trim()?.takeIf { it.isNotEmpty() }
        ?: keystoreProperties.getProperty(property)?.trim()?.takeIf { it.isNotEmpty() }

fun resolveStoreFile(path: String): java.io.File? {
    val direct = rootProject.file(path)
    if (direct.isFile) return direct
    return rootProject.file("../../$path").takeIf { it.isFile }
}

val releaseStoreFile = signingValue("storeFile", "YANTING_STORE_FILE")?.let(::resolveStoreFile)
val releaseStorePassword = signingValue("storePassword", "YANTING_STORE_PASSWORD")
val releaseKeyAlias = signingValue("keyAlias", "YANTING_KEY_ALIAS")
val releaseKeyPassword = signingValue("keyPassword", "YANTING_KEY_PASSWORD")

android {
    namespace = "com.yanliu.yanting"
    compileSdk = flutter.compileSdkVersion
    ndkVersion = flutter.ndkVersion

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        // 与 0.27.x 原生发布包保持一致，保证覆盖安装时通过包名 + 签名证书校验。
        applicationId = "com.yanchi.music"
        minSdk = flutter.minSdkVersion
        targetSdk = flutter.targetSdkVersion
        // Uses the version code from pubspec.yaml. When using split APKs, 1000 * ABI_VERSION
        // is added automatically by Flutter. (https://developer.android.com/studio/build/configure-apk-splits#configure-APK-versions)
        // You can force using the value of versionCode by specifying the `-P force-version-code-ignoring-abi=true`
        // flag during build.
        versionCode = flutter.versionCode
        versionName = flutter.versionName
    }

    signingConfigs {
        val storeFile = releaseStoreFile
        val storePassword = releaseStorePassword
        val keyAlias = releaseKeyAlias
        val keyPassword = releaseKeyPassword
        if (storeFile != null && storePassword != null && keyAlias != null && keyPassword != null) {
            create("release") {
                this.storeFile = storeFile
                this.storePassword = storePassword
                this.keyAlias = keyAlias
                this.keyPassword = keyPassword
            }
        }
    }

    buildTypes {
        release {
            val ready = releaseStoreFile != null &&
                releaseStorePassword != null &&
                releaseKeyAlias != null &&
                releaseKeyPassword != null
            if (!ready && gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) }) {
                throw GradleException(
                    "缺少发布签名配置：请在仓库根目录放置 keystore.properties 与 keystore/yanting-release.jks，" +
                        "或通过 YANTING_STORE_FILE / YANTING_STORE_PASSWORD / YANTING_KEY_ALIAS / YANTING_KEY_PASSWORD 注入。"
                )
            }
            signingConfig = if (ready) {
                signingConfigs.getByName("release")
            } else {
                // 仅用于本地无凭据时的调试；正式出包脚本会强制校验发布证书指纹。
                signingConfigs.getByName("debug")
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

flutter {
    source = "../.."
}
