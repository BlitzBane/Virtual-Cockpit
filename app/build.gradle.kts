import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

// Optional release signing: values come from keystore.properties (local, git-ignored)
// or environment variables (CI secrets). Without them, release builds are unsigned.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(key: String, env: String): String? =
    keystoreProps.getProperty(key) ?: System.getenv(env)

android {
    namespace = "com.adityaapte.virtualcockpit"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.adityaapte.virtualcockpit"
        minSdk = 29
        targetSdk = 36
        // Play has versionCode 2 (1.1). Every upload must be higher.
        versionCode = 71
        versionName = "2.21.1"
        buildConfigField("boolean", "SIDE_BY_SIDE", "false")
    }

    signingConfigs {
        // Debug-only key committed to the repo so every CI debug build has the same
        // signature and installs over the previous one. Not used for Play releases.
        getByName("debug") {
            storeFile = rootProject.file("keystore/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
        val storeFilePath = signingValue("storeFile", "VC_KEYSTORE_FILE")
        if (storeFilePath != null) {
            create("release") {
                storeFile = rootProject.file(storeFilePath)
                storePassword = signingValue("storePassword", "VC_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "VC_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "VC_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            // 2.19 test build: installs next to 205 (.debug) and the Play version; auto-record starts OFF
            // so only one installed copy records a flight. Back to ".debug" once 2.19 replaces 205.
            applicationIdSuffix = ".next"
            buildConfigField("boolean", "SIDE_BY_SIDE", "true")
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Keep the large CSVs uncompressed-friendly; default is fine for now
        noCompress += listOf("csv", "pmtiles")
        // Scenery kit QA contact sheets (assets/kit/previews) are for people, not the app.
        ignoreAssetsPatterns += listOf("!previews")
    }

    // The CC0 scenery kit (glTF models + atlases) lives at the repo root as assets/kit and ships as kit/.
    sourceSets {
        getByName("main") { assets.srcDir("../assets") }
    }
}

kotlin {
    jvmToolchain(17)
}

ksp {
    arg("room.generateKotlin", "true")
}

dependencies {
    // FORGE: JVM tests for the procedural aircraft mesh and OBJ loader.
    testImplementation(libs.junit)
    // Real org.json for JVM tests (android.jar only has stubs): GearRig parses the aircraft manifest.
    testImplementation("org.json:json:20240303")
    implementation(project(":core:flightdata"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.play.services.location)
    implementation(libs.maplibre.android)
    implementation(libs.androidx.window)
    implementation(libs.kotlinx.coroutines.android)
    // Text of the AAI AD 2 PDFs, parsed on the phone (core:navmath Ad2Parser).
    implementation(libs.pdfbox.android)
    // On-device (bundled) barcode model for boarding passes: works offline, nothing leaves the phone.
    implementation(libs.mlkit.barcode)
    // Google Play in-app update prompt (AppUpdates.kt).
    implementation(libs.play.app.update)
}
