plugins {
    id("com.android.application")
    // Kotlin is built into AGP 9+, so the kotlin-android plugin is no longer applied.
}

android {
    namespace = "com.example.quicktype"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.quicktype"
        minSdk = 26
        targetSdk = 35
        versionCode = 4
        versionName = "1.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// No extra libraries needed: the app uses only the Android SDK
// (InputMethodService, HttpURLConnection, org.json, SpeechRecognizer).
