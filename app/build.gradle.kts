import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// библиотеки распознавания скачиваются приложением; здесь считаются их контрольные суммы
val natives: Configuration by configurations.creating { isTransitive = false }
dependencies {
    add("natives", "net.java.dev.jna:jna:5.13.0@aar")
    add("natives", "com.alphacephei:vosk-android:0.3.47@aar")
}
fun sha256(prefix: String): String = MessageDigest.getInstance("SHA-256")
    .digest(natives.files.first { it.name.startsWith(prefix) }.readBytes())
    .joinToString("") { "%02x".format(it) }

android {
    namespace = "com.brandmauer.voxum"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.brandmauer.voxum"
        minSdk = 23
        targetSdk = 34
        versionCode = 75
        versionName = "2.54"
        buildConfigField("String", "JNA_SHA", "\"${sha256("jna")}\"")
        buildConfigField("String", "VOSK_SHA", "\"${sha256("vosk-android")}\"")
        // только архитектуры телефонов: APK заметно меньше
        ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
    }
    // v1 нужна для установки на Android 6
    signingConfigs.configureEach {
        enableV1Signing = true
        enableV2Signing = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { buildConfig = true }
    // нативные библиотеки в APK не кладутся (см. Natives.kt)
    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += listOf("**/libvosk.so", "**/libjnidispatch.so")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
}
