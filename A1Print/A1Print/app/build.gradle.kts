plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.richie.a1print"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.richie.a1print"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    // keep wasm / js assets uncompressed so the WebView can stream them
    androidResources {
        noCompress += listOf("wasm", "js", "json")
    }
}
