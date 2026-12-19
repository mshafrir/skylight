plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "local.skylight.bridge"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "local.skylight.bridge"
        minSdk = 26
        targetSdk = 37
        versionCode = 7
        versionName = "0.5.1"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // An explicit persistent local key allows future sideload updates.
            val storePath = providers.environmentVariable("SKYLIGHT_KEYSTORE").orNull
            if (!storePath.isNullOrEmpty()) {
                signingConfig = signingConfigs.create("sideload") {
                    val password = providers.environmentVariable("SKYLIGHT_STORE_PASSWORD").get()
                    storeFile = file(storePath)
                    storePassword = password
                    keyAlias = "skylight-bridge"
                    keyPassword = password
                }
            }
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.tv:tv-material:1.1.0")
    implementation("androidx.compose.ui:ui-tooling-preview:1.13.1")
    debugImplementation("androidx.compose.ui:ui-tooling:1.13.1")
    testImplementation("junit:junit:4.13.2")
    implementation("com.github.mik3y:usb-serial-for-android:3.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}
