import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing: CI passes the keystore through environment variables, local builds read a
// keystore.properties (path from -Pcinehome.keystoreProperties or ~/.config/cinehome-release/),
// and without any keystore the release build falls back to the debug key so it stays installable.
val releaseSigning: Properties? = run {
    val envStore = System.getenv("CINEHOME_KEYSTORE")
    if (!envStore.isNullOrBlank()) {
        Properties().apply {
            setProperty("storeFile", envStore)
            setProperty("storePassword", System.getenv("CINEHOME_KEYSTORE_PASSWORD").orEmpty())
            setProperty("keyAlias", System.getenv("CINEHOME_KEY_ALIAS").orEmpty())
            setProperty("keyPassword", System.getenv("CINEHOME_KEY_PASSWORD").orEmpty())
        }
    } else {
        val propsFile = (project.findProperty("cinehome.keystoreProperties") as String?)
            ?.let { File(it) }
            ?: File(System.getProperty("user.home"), ".config/cinehome-release/keystore.properties")
        if (propsFile.isFile) {
            Properties().apply { propsFile.inputStream().use { load(it) } }
        } else {
            null
        }
    }
}

android {
    namespace = "com.dbd.cinehome"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.dbd.cinehome"
        minSdk = 31
        targetSdk = 34
        versionCode = 100
        versionName = "1.0.0"
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                val store = File(releaseSigning.getProperty("storeFile"))
                storeFile = if (store.isAbsolute) store else rootProject.file(store)
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (releaseSigning != null) {
                signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "CineHome: no release keystore configured (CINEHOME_KEYSTORE or " +
                        "~/.config/cinehome-release/keystore.properties); signing the release " +
                        "build with the debug key. Do not distribute that APK.",
                )
                signingConfigs.getByName("debug")
            }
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
