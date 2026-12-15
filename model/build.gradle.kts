plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** 纯数据模型：别的层都能引它，它自己不引任何层（`:core` / `:data` / `:ui` 都依赖这里）。 */
android {
    namespace = "com.yanchi.music.model"
    compileSdk = 37
    compileSdkMinor = 2

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}
