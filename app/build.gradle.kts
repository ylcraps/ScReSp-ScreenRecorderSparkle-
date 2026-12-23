plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.ylcraps.scresp"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.ylcraps.scresp"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "1.0-ylcraps"
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.core:core-ktx:1.15.0")
}
