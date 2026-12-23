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
        // Public client ID from Yoto's developer dashboard (not a secret). CI can override it with YOTO_CLIENT_ID.
        buildConfigField("String", "YOTO_CLIENT_ID", "\"" + (System.getenv("YOTO_CLIENT_ID")?.takeIf { it.isNotBlank() } ?: "tpc_ri7AtaQL7q7E3kRKWDuq4B").trim() + "\"")
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        // CI writes the private key from GitHub secrets. Without it, Gradle uses its own default debug key.
        val secretKey = file("release.keystore")
        val pw = System.getenv("SIGNING_PASSWORD")
        if (secretKey.exists() && !pw.isNullOrBlank()) {
            getByName("debug") {
                storeFile = secretKey
                storePassword = pw
                keyAlias = "spool"
                keyPassword = pw
            }
        }
    }

    // Optional smaller build. CI publishes it separately and the app never updates to it by itself.
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { compose = true; buildConfig = true }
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
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.17.4")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.17.4")
    // Offline speech recognition for the Chapter Splitter
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.47@aar")
    testImplementation("junit:junit:4.13.2")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.2")
}
