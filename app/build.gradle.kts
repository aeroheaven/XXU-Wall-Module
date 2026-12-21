plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Committed, FIXED debug key so every CI/machine build shares ONE signing
// identity (stable over-install, LSPatch module recognition, verifiable cert).
// SHA256 cert: 7A:9D:9B:72:19:A6:1A:B5:28:EA:EB:36:1B:97:6D:1E:69:F6:67:AB:53:A5:3A:BB:1D:AC:B3:A2:B8:96:D8:E8
val fixedDebugKeystore = file("debug.keystore")
val fixedDebugStorePass = "android"
val fixedDebugAlias = "androiddebugkey"
val fixedDebugKeyPass = "android"

fun secret(name: String): String? =
    providers.gradleProperty(name).orNull ?: System.getenv(name)

android {
    namespace = "me.yourschool.wall"
    compileSdk = 34

    defaultConfig {
        applicationId = "me.yourschool.wall"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "0.6.0-M6"
    }

    signingConfigs {
        // The stable identity used for debug (and for release when no maintainer key is set).
        create("fixedDebug") {
            storeFile = fixedDebugKeystore
            storePassword = fixedDebugStorePass
            keyAlias = fixedDebugAlias
            keyPassword = fixedDebugKeyPass
        }
        // Release: use maintainer key from CI secrets if present, otherwise fall
        // back to the same fixed debug key so release stays deterministic too.
        create("releaseCfg") {
            val storeFileProp = secret("WALL_RELEASE_STORE_FILE")
            if (storeFileProp != null) {
                storeFile = file(storeFileProp)
                storePassword = secret("WALL_RELEASE_STORE_PASSWORD")
                keyAlias = secret("WALL_RELEASE_KEY_ALIAS")
                keyPassword = secret("WALL_RELEASE_KEY_PASSWORD")
            } else {
                storeFile = fixedDebugKeystore
                storePassword = fixedDebugStorePass
                keyAlias = fixedDebugAlias
                keyPassword = fixedDebugKeyPass
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixedDebug")
        }
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("releaseCfg")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // Xposed API - compileOnly, never bundled
    compileOnly("de.robv.android.xposed:api:82")

    // AndroidX core for context access
    implementation("androidx.core:core-ktx:1.12.0")

    // Material Design 3 (UI toolkit + theme)
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // MMKV for persistent storage
    implementation("com.tencent:mmkv:1.3.5")

    // Kotlin stdlib
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
}
