plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// مقدار را به ترتیب از: -P / gradle.properties ← متغیر محیطی ← پیش‌فرض می‌خواند
fun cfg(name: String, default: String = ""): String =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
        ?: System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: default

fun q(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "com.maedeh.call"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.maedeh.call"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"

        buildConfigField("String", "SIGNALING_URL", q(cfg("SIGNALING_URL", "wss://termface-signaling.termface.workers.dev")))
        buildConfigField("String", "ROOM_ID", q(cfg("ROOM_ID", "maedeh-and-me")))
        buildConfigField("String", "TURN_URL", q(cfg("TURN_URL")))
        buildConfigField("String", "TURN_USER", q(cfg("TURN_USER")))
        buildConfigField("String", "TURN_PASS", q(cfg("TURN_PASS")))
    }

    buildFeatures {
        buildConfig = true
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("io.github.webrtc-sdk:android:125.6422.06")   // WebRTC (Maven Central؛ همان پکیج org.webrtc)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")          // WebSocket signaling
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
