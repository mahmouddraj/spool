plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.spool.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.spool.app"
        minSdk = 26
        targetSdk = 35
        // CI passes the run number so every build is newer than the last
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "0.${project.findProperty("versionCode") ?: 1}"
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        // Fixed key so each build can update the previous one
        getByName("debug") {
            val secretKey = file("release.keystore") // written by CI from a private GitHub secret
            val pw = System.getenv("SIGNING_PASSWORD")
            if (secretKey.exists() && !pw.isNullOrBlank()) {
                storeFile = secretKey
                storePassword = pw
                keyAlias = "spool"
                keyPassword = pw
            } else {
                // Shared fallback key, only used when the secret isn't set up
                storeFile = file("spool-debug.keystore")
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildFeatures { compose = true }
    packaging { jniLibs { useLegacyPackaging = true } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // NewPipe Extractor needs Java 8+ APIs
        isCoreLibraryDesugaringEnabled = true
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.documentfile:documentfile:1.0.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.17.4")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.17.4")
    // Offline speech recognition for the Chapter Splitter
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")
}
