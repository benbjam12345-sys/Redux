plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.novastudio.unitydesk"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.novastudio.unitydesk.next"
        minSdk = 29
        targetSdk = 32
        versionCode = 1
        versionName = "0.5.4"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
