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
        versionCode = 67
        // REIMAGINED BRANCH ONLY (do not merge): GLASS DECK clean-sheet UI track.
        versionName = "2.20.0-reimagined"
        // REIMAGINED BRANCH ONLY (do not merge): which root the activity launches (release keeps AppRoot).
        buildConfigField("boolean", "GLASS_DECK", "false")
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
            // Installs next to the Play version
            // REIMAGINED BRANCH ONLY (do not merge): own package so it installs beside
            // the .forge, .debug and .tracker3d builds; debug launches the GLASS DECK root.
            applicationIdSuffix = ".reimagined"
            buildConfigField("boolean", "GLASS_DECK", "true")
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
        // REIMAGINED BRANCH ONLY (do not merge): BuildConfig.GLASS_DECK.
        buildConfig = true
    }

    androidResources {
        // Keep the large CSVs uncompressed-friendly; default is fine for now
        noCompress += listOf("csv", "pmtiles")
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
}
