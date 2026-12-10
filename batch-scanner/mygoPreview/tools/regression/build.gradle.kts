plugins {
    kotlin("jvm") version "2.4.21"
}

repositories { mavenCentral() }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    // QrFrameDecoder.kt, the scanner plugin's ZXing fallback, compiles here.
    implementation("com.google.zxing:core:3.5.4")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testImplementation("junit:junit:4.13.2")
}

kotlin.sourceSets.main {
    kotlin.srcDir("../../internal/devices/android")
    kotlin.include("BlufiProtocol.kt", "BlufiReports.kt", "ProvisionBatch.kt")
    kotlin.srcDir("../../internal/scanner/android")
    kotlin.include("QrFrameDecoder.kt")
}

val referenceTests = tasks.register<Sync>("copyReferenceTests") {
    from("reference/BlufiProtocolTest.kt")
    into(layout.buildDirectory.dir("generated/referenceTests"))
    filter { line -> line.replace("package com.piliang.batch.prov", "package dev.mygo") }
}
kotlin.sourceSets.test { kotlin.srcDir(referenceTests) }
sourceSets.test { resources.srcDir("reference/resources") }
