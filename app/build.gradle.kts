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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        viewBinding = true
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
}
