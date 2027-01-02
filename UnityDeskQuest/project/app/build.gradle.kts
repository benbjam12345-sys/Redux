plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.novastudio.unitydesk"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.novastudio.unitydesk"
        minSdk = 29
        targetSdk = 32
        versionCode = 10
        versionName = "0.5.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
