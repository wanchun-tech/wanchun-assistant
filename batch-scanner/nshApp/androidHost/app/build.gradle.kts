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
    compileSdk = 35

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
        // NSH 的 libnsh.so 未 strip、体积大；压缩进 APK（安装时解压），
        // 单包 universal 才不会到 200MB 以上。
        jniLibs.useLegacyPackaging = true
    }
}

dependencies {
    implementation(files("libs/nsh.aar"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    implementation("androidx.camera:camera-core:1.4.1")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
}
