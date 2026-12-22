plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.hrcan.downloader"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.hrcan.downloader"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "1.0.4"

        ndk {
            // Samsung Galaxy S26 Ultra and Galaxy Tab S8+ FE are both arm64-v8a
            abiFilters += listOf("arm64-v8a")
        }

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val ksPath = System.getenv("HRCAN_KEYSTORE_PATH")
                ?: "${System.getProperty("user.home")}/.hrcan-release.jks"
            val ksFile = file(ksPath)
            if (ksFile.exists()) {
                storeFile = ksFile
                storePassword = System.getenv("HRCAN_KEYSTORE_PASS") ?: "hrcan2026"
                keyAlias = System.getenv("HRCAN_KEY_ALIAS") ?: "hrcan"
                keyPassword = System.getenv("HRCAN_KEY_PASS") ?: "hrcan2026"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            val ksFile = file(
                System.getenv("HRCAN_KEYSTORE_PATH")
                    ?: "${System.getProperty("user.home")}/.hrcan-release.jks"
            )
            signingConfig = if (ksFile.exists()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required by youtubedl-android so libpython.so and libffmpeg.so are extracted and executable
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Coroutines & Networking
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Embedded yt-dlp + FFmpeg (ffmpeg 0.17.4 preserves libc++_shared.so on Android 16 / arm64-v8a)
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.17.4")

    // Thumbnail image loading
    implementation("io.coil-kt:coil-compose:2.7.0")
}
