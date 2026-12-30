plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val fixedKeystore = rootProject.file("keystore/naruto-sub-timer.p12")

android {
    namespace = "com.example.narutosubtimer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.narutosubtimer"
        minSdk = 26
        targetSdk = 34
        versionCode = 19
        versionName = "2.8"
    }

    signingConfigs {
        create("fixed") {
            storeFile = fixedKeystore
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "naruto123"
            keyAlias = System.getenv("KEY_ALIAS") ?: "naruto"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "naruto123"
        }
    }

    buildTypes {
        debug {
            // 固定签名：每次构建都用仓库里的 keystore，APK 签名保持一致，安装新版本可直接覆盖
            if (fixedKeystore.exists()) {
                signingConfig = signingConfigs.getByName("fixed")
            }
        }
        release {
            isMinifyEnabled = false
            if (fixedKeystore.exists()) {
                signingConfig = signingConfigs.getByName("fixed")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // 离线中文 OCR：识别 HUD 顶部双方名字，判断我方在左还是右
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
}
