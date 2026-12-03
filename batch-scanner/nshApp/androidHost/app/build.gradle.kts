import groovy.json.JsonSlurper

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// 版本号单点来源：embed/nsh.json 的 version / build，Gradle 直接读，不手抄。
val nshConfig = JsonSlurper().parse(file("../../embed/nsh.json")) as Map<*, *>
val ciKeystore = System.getenv("ANDROID_KEYSTORE_PATH")

android {
    namespace = "com.piliang.batch.host"
    compileSdk = 36
    // nsh.aar 里的 libnsh.so 带符号表（约 76MB）；不指定 NDK 时 AGP 的
    // stripReleaseDebugSymbols 不会处理预编译库，release 包会大 20MB 以上。
    ndkVersion = "29.0.13846066"

    defaultConfig {
        // 沿用旧包的 applicationId：新版本直接覆盖安装，手机里的表格与配网记录继续可用。
        applicationId = "com.piliang.batch"
        minSdk = 26
        targetSdk = 35
        versionCode = (nshConfig["build"] as Number).toInt()
        versionName = nshConfig["version"].toString()
    }

    // 复用 shared 模块里的协议 / xlsx / 存储实现（同一份源码，不复制）。
    sourceSets.getByName("main").java.srcDirs(
        "../../../shared/src/commonMain/kotlin",
        "../../../shared/src/androidMain/kotlin",
    )

    signingConfigs {
        if (!ciKeystore.isNullOrBlank()) {
            create("release") {
                storeFile = file(ciKeystore)
                storePassword = System.getenv("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    // 默认每条 ABI 一个 APK（模拟器只装 x86_64，安装快）；发布单包时加 -Puniversal=true。
    splits {
        abi {
            isEnable = !providers.gradleProperty("universal").isPresent
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86_64")
            isUniversalApk = false
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (ciKeystore.isNullOrBlank()) {
                signingConfigs.getByName("debug")
            } else {
                signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // libnsh.so strip 后约 51MB。默认压缩进 APK（安装时解压），arm64 包 24MB；
        // 要按 NSH 官方语义（不压缩、16KB ZIP 对齐）打包时加 -PofficialPackaging，包 56MB。
        jniLibs.useLegacyPackaging = !providers.gradleProperty("officialPackaging").isPresent
    }
}

dependencies {
    implementation(files("libs/nsh.aar"))
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.activity:activity-ktx:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("androidx.camera:camera-core:1.7.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
}
