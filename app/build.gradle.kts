plugins {
    id("com.android.application")
}

android {
    namespace = "com.aaknitt.liveconsole"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aaknitt.liveconsole"
        minSdk = 26
        targetSdk = 36
        versionCode = 2
        versionName = "0.2.0"
    }

    buildFeatures {
        buildConfig = true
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
