plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.muhammed.downloadipy"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.muhammed.downloadipy"
        minSdk = 26
        targetSdk = 34
        versionCode = 5
        versionName = "1.4.1"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    // A fixed debug key, committed on purpose. Every CI run used to generate its
    // own debug keystore, so every build had a different signature and Android
    // refused to install a new APK over the old one. This key is for a
    // sideloaded personal build; it is not a Play Store signing key.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("keystore/downloadipy.jks")
            storePassword = "downloadipy"
            keyAlias = "downloadipy"
            keyPassword = "downloadipy"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
    testImplementation("junit:junit:4.13.2")
}
