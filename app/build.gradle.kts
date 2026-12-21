import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.chaquo.python")
}

android {
    namespace = "com.tgdrive.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.tgdrive.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        ndk {
            // Python itself is native. Python 3.12+ only exists for 64-bit CPUs: arm64-v8a covers practically
            // every phone from the last decade; x86_64 is for emulators.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        // A fixed key checked into the project, so every GitHub build is signed the same way and a new APK
        // installs over the old one without uninstalling. Replace it with your own key if the repo is public.
        create("shared") {
            storeFile = file("signing/tgdrive.jks")
            storePassword = "tgdrive123"
            keyAlias = "tgdrive"
            keyPassword = "tgdrive123"
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("shared")
            isMinifyEnabled = false // R8 and Chaquopy's reflection-heavy bridge don't mix; the app is small anyway
            isShrinkResources = false
        }
        debug {
            signingConfig = signingConfigs.getByName("shared")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pip {
            // Telethon's dependency "pyaes" is published only as a source archive, which Chaquopy's pip step
            // can't install. It is bundled in src/main/python/pyaes instead, so skip dependency resolution
            // and list the other two (pure-Python wheels) explicitly.
            options("--no-deps")
            install("telethon==1.42.0")
            install("rsa==4.9.1")
            install("pyasn1==0.6.5")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.0")

    implementation(platform("androidx.compose:compose-bom:2025.06.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.room:room-runtime:2.8.0")
    implementation("androidx.room:room-ktx:2.8.0")
    ksp("androidx.room:room-compiler:2.8.0")

    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}
