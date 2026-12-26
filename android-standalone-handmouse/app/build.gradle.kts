plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.gcs.shimeji.handmouse"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.gcs.shimeji.handmouse"
        minSdk = 26
        targetSdk = 34
        versionCode = 6
        versionName = "1.5.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        // A stable release key is restored from the GitHub Release by CI; without it
        // the release build falls back to the debug key so local builds still work.
        create("release") {
            val keystorePath = System.getenv("HANDMOUSE_KEYSTORE") ?: ""
            if (keystorePath.isNotEmpty() && File(keystorePath).exists()) {
                storeFile = File(keystorePath)
                storePassword = System.getenv("HANDMOUSE_KEYSTORE_PASSWORD") ?: "handmouse"
                keyAlias = System.getenv("HANDMOUSE_KEY_ALIAS") ?: "handmouse"
                keyPassword = System.getenv("HANDMOUSE_KEY_PASSWORD") ?: "handmouse"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // Real signed release build (not debuggable) is what gets published to the release
            signingConfig = if (signingConfigs.getByName("release").storeFile != null) {
                signingConfigs.getByName("release")
            } else {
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

    buildFeatures {
        compose = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    androidResources {
        noCompress += "task"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-service:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")

    // CameraX for low-latency camera analysis inside the foreground service
    val cameraxVersion = "1.3.4"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // Offline on-device two-hand tracking (MediaPipe HandLandmarker, 21 pts, num_hands = 2)
    implementation("com.google.mediapipe:tasks-vision:0.10.14")

    testImplementation("junit:junit:4.13.2")
}
