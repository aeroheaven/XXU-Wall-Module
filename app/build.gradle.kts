plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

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

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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

    // MMKV for persistent storage (M5+)
    implementation("com.tencent:mmkv:1.3.5")

    // Kotlin stdlib
    implementation("org.jetbrains.kotlin:kotlin-stdlib:1.9.22")
}
