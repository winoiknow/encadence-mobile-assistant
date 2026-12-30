import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// Secrets are read from local.properties (git-ignored) with an env-var fallback for CI.
// Keys: s2s.host / s2s.model / s2s.token  ->  env S2S_HOST / S2S_MODEL / S2S_TOKEN.
// Never commit real values (see DECISIONS.md and local.properties.example).
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}
fun secret(key: String, default: String = ""): String =
    localProps.getProperty(key)
        ?: System.getenv(key.replace('.', '_').uppercase())
        ?: default

android {
    namespace = "com.homelab.voiceassistant"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.homelab.voiceassistant"
        minSdk = 33          // Pixels on current GrapheneOS are 33+; 34/35 fine
        targetSdk = 35
        versionCode = 12
        versionName = "0.11.0"

        // Target is exclusively arm64 Pixels on GrapheneOS, so ship only that ABI.
        // onnxruntime-android otherwise bundles 4 ABIs; this roughly halves the APK.
        ndk {
            abiFilters += "arm64-v8a"
        }

        // speech2speech endpoint, injected at build time — see DECISIONS.md.
        buildConfigField("String", "S2S_HOST", "\"${secret("s2s.host")}\"")
        buildConfigField("String", "S2S_MODEL", "\"${secret("s2s.model")}\"")
        buildConfigField("String", "S2S_TOKEN", "\"${secret("s2s.token")}\"")
    }

    signingConfigs {
        // Release signing reads from git-ignored local.properties (release.storeFile /
        // release.storePassword / release.keyAlias / release.keyPassword), with an env-var fallback
        // for CI (RELEASE_STOREFILE, RELEASE_STOREPASSWORD, …). No keystore present (fresh clone /
        // CI without secrets) → the release build stays unsigned rather than failing configuration.
        val storePath = secret("release.storeFile")
        if (storePath.isNotEmpty()) {
            create("release") {
                storeFile = file(storePath)
                storePassword = secret("release.storePassword")
                keyAlias = secret("release.keyAlias")
                keyPassword = secret("release.keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // Release APKs are distributed, so never bake in the developer's own server details;
            // users enter theirs on-device. Only debug builds get the local.properties defaults.
            buildConfigField("String", "S2S_HOST", "\"\"")
            buildConfigField("String", "S2S_MODEL", "\"\"")
            buildConfigField("String", "S2S_TOKEN", "\"\"")
            // null when no keystore is configured → unsigned release (see signingConfigs above).
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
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
    testOptions {
        unitTests.isReturnDefaultValues = true // android.util.Log does nothing in unit tests
    }
    buildFeatures {
        buildConfig = true
    }
    androidResources {
        // Keep .wav uncompressed so SoundPool can open it via AssetFileDescriptor.
        noCompress += "wav"
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)

    // Wired now so the dependency graph resolves; first used in later phases.
    implementation(libs.okhttp)                       // Phase 2 — Realtime socket
    implementation(libs.kotlinx.serialization.json)   // Phase 2 — event protocol
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.onnxruntime.android)          // Phase 3 — openWakeWord
    implementation(libs.nanohttpd)                     // Phase 4 — device-tools webhook server
    implementation(libs.zxing.embedded)               // scans the tools server's pairing QR code

    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.tls)
}
