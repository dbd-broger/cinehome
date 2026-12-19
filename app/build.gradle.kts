plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.dbd.cinehome"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dbd.cinehome"
        minSdk = 31
        targetSdk = 34
        versionCode = 2
        versionName = "0.2.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Debug key: this is a sideloaded, self-built app. Sign with your own key for distribution.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    androidResources {
        noCompress += "ttf"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // HTTP client for the Jellyfin server you configure. No analytics, no ads, no crash reporting.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Token at rest is encrypted with an Android Keystore key.
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
}
