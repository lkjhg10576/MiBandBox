import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Optional release signing. Only read when android-companion/keystore.properties exists.
// The properties file and the generated JKS are git-ignored; nothing secret is committed.
val keystorePropsFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}
val hasReleaseSigning = keystorePropsFile.exists() &&
    !keystoreProps.getProperty("storeFile").isNullOrBlank()

// Optional Xiaomi Wear SDK: the AAR is closed-source and git-ignored; present only
// after scripts/fetch-wear-sdk.sh has run. All SDK access is reflective, so the
// open-source build compiles with or without it.
val libsDir = file("libs")
val bundledLibs = fileTree(libsDir) { include("*.aar", "*.jar") }
val hasWearSdk = bundledLibs.files.any { it.name.contains("xms-wearable") }

// versionName follows the watch quick app; both versionName and versionCode can be
// overridden by scripts/package.sh via -PbandboxVersionName=... / -PbandboxVersionCode=N
// (e.g. shipping a companion-only package at an older major version).
val watchManifest = rootProject.file("../src/manifest.json")
val manifestVersionName = if (watchManifest.exists()) {
    @Suppress("UNCHECKED_CAST")
    val parsed = groovy.json.JsonSlurper().parseText(watchManifest.readText()) as Map<String, Any?>
    (parsed["versionName"] as? String) ?: "0.2.0"
} else {
    "0.2.0"
}
val watchVersionName =
    (findProperty("bandboxVersionName") as String?)?.takeIf { it.isNotBlank() } ?: manifestVersionName
// Last versionCode used by a packaged build. scripts/package.sh keeps this in
// sync (auto "max used + 1" when --version-code is omitted), so plain Gradle
// builds without -P do not fall back to a stale code.
val androidVersionCode = (findProperty("bandboxVersionCode") as String?)?.toIntOrNull() ?: 19

// Debug defaults to the mock channel; release defaults to the real Xiaomi Wear
// channel. -PbandboxTransport=mock|xiaomi overrides for special builds.
val transportOverride = findProperty("bandboxTransport") as String?

android {
    namespace = "com.lkjhg.bandbox"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.lkjhg.bandbox"
        minSdk = 26
        targetSdk = 35
        versionCode = androidVersionCode
        // Kept in sync with src/manifest.json versionName (BandBox quick app).
        versionName = watchVersionName

        // App UI and strings are Chinese-only; drop the ~80 locale translations that
        // bundled AndroidX/Compose libraries ship to keep resources.arsc small.
        resourceConfigurations += listOf("zh", "zh-rCN")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            buildConfigField(
                "String",
                "BANDBOX_TRANSPORT",
                "\"${transportOverride ?: "mock"}\""
            )
        }
        release {
            // R8 full mode (pinned in gradle.properties): shrink + obfuscate + optimize
            // the release dex and strip unused resources.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            buildConfigField(
                "String",
                "BANDBOX_TRANSPORT",
                "\"${transportOverride ?: "xiaomi"}\""
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    lint {
        // The lifecycle lint detector crashes on this Kotlin/AGP combination during
        // lintVitalAnalyzeRelease. Release correctness is enforced by tests + the
        // package script's APK checks instead.
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/*.version",
                "/META-INF/*.kotlin_module",
                "/META-INF/version-control-info.textproto",
                "/META-INF/com/android/build/gradle/app-metadata.properties",
                "/META-INF/androidx/**",
                "/META-INF/versions/**",
                "/kotlin/**",
                "/DebugProbesKt.bin",
                "/kotlin-tooling-metadata.json",
            )
        }
    }
}

tasks.configureEach {
    if (name == "preReleaseBuild") {
        doFirst {
            if (!hasWearSdk) {
                throw GradleException(
                    "release 需要小米穿戴 SDK：把 xms-wearable-lib_*.aar 放到 " +
                        "android-companion/app/libs/，或运行 scripts/fetch-wear-sdk.sh"
                )
            }
            if (!hasReleaseSigning) {
                throw GradleException(
                    "release 需要发行签名：先运行 scripts/make-keystore.sh"
                )
            }
        }
    }
}

dependencies {
    // Optional closed-source SDK: release builds bundle it when present locally;
    // debug builds deliberately stay mock-only and AAR-free.
    add("releaseImplementation", bundledLibs)

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")

    implementation("androidx.compose.ui:ui:1.9.5")
    implementation("androidx.compose.foundation:foundation:1.9.5")
    implementation("androidx.compose.material3:material3:1.4.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("com.google.code.gson:gson:2.11.0")

    testImplementation("junit:junit:4.13.2")
}
