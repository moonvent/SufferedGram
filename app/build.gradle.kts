import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.androidx.baselineprofile)
}

val secrets = Properties().apply {
    val contents = providers.fileContents(rootProject.layout.projectDirectory.file("secrets.properties")).asBytes
    contents.orNull?.inputStream()?.use(::load)
}

// The Play upload key (signing.properties, kept out of git). Only a bundle for Play is signed with it
// (-PplayUpload): builds for the phone keep the debug key, so they install over the app already there.
val uploadSigning = Properties().apply {
    val contents = providers.fileContents(rootProject.layout.projectDirectory.file("signing.properties")).asBytes
    contents.orNull?.inputStream()?.use(::load)
}.takeIf { it.isNotEmpty() && providers.gradleProperty("playUpload").isPresent }

// Voice calls go into every build, the Play bundle included; -Pcalls=false leaves them out.
val withCalls = providers.gradleProperty("calls").orNull?.toBooleanStrict() ?: true
val withCallAudio = withCalls && listOf(
    "src/calls/webrtcJava/org/webrtc/ContextUtils.java",
    "src/calls/jniLibs/arm64-v8a/libsuffered_call_audio.so",
    "src/calls/jniLibs/arm64-v8a/libsuffered_tgcalls.so"
).all { file(it).isFile }

android {
    namespace = "dev.tgclient"
    compileSdk = 36
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.murbenchik.sufferedgram"
        minSdk = 31
        targetSdk = 36
        versionCode = 19
        versionName = "0.2.16"
        ndk {
            abiFilters += "arm64-v8a"
        }

        val apiId = secrets.getProperty("TG_API_ID")?.trim()?.toIntOrNull() ?: 0
        val apiHash = secrets.getProperty("TG_API_HASH", "").trim()
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", "\\r")
            .replace("\n", "\\n")
        buildConfigField("int", "TG_API_ID", apiId.toString())
        buildConfigField("String", "TG_API_HASH", "\"$apiHash\"")
        buildConfigField("boolean", "CALL_AUDIO_PACKAGED", withCallAudio.toString())
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    if (!withCallAudio) {
        androidResources.ignoreAssetsPatterns.addAll(listOf("LGPL-3.0-tgcalls.txt", "Call-audio-dependencies.txt"))
    }

    sourceSets {
        getByName("main") {
            kotlin.directories.add(if (withCalls) "src/calls/java" else "src/nocalls/java")
            if (withCalls) {
                res.directories.add("src/calls/res")
            }
            if (withCallAudio) {
                jniLibs.directories.add("src/calls/jniLibs")
                java.directories.addAll(listOf("src/calls/webrtcJava", "src/callAudio/java"))
            }
        }
        if (withCalls) getByName("test").kotlin.directories.add("src/callsTest/java")
    }

    lint {
        baseline = file("lint-baseline.xml")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    if (uploadSigning != null) signingConfigs.create("upload") {
        storeFile = file(uploadSigning.getProperty("storeFile"))
        storePassword = uploadSigning.getProperty("storePassword")
        keyAlias = uploadSigning.getProperty("keyAlias")
        keyPassword = uploadSigning.getProperty("keyPassword")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName(if (uploadSigning != null) "upload" else "debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            if (withCallAudio) proguardFiles("src/callAudio/webrtc-rules.pro")
        }
    }
}

baselineProfile {
    saveInSrc = true
    automaticGenerationDuringBuild = false
    dexLayoutOptimization = true
}

composeCompiler {
    if (providers.gradleProperty("composeReports").isPresent) {
        reportsDestination = layout.buildDirectory.dir("compose-reports")
    }
}

dependencies {
    baselineProfile(project(":baselineprofile"))
    implementation(libs.androidx.profileinstaller)
    implementation(project(":tdlib"))
    if (withCalls) implementation(project(":callsmanifest"))
    implementation(libs.sqlcipher.android)
    implementation(libs.androidx.sqlite)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.collections.immutable)
    implementation(libs.coil.compose)
    implementation(libs.coil.gif)
    implementation(libs.lottie.compose)
    implementation(libs.zxing.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.ui.compose)
    testImplementation("junit:junit:4.13.2")
    // The Android stubs of org.json throw in unit tests.
    testImplementation("org.json:json:20250517")
}
