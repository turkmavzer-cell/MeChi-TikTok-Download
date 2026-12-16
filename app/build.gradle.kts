plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val ciRunNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
val customKeystorePath = System.getenv("SIGNING_KEYSTORE_PATH")
val customStorePassword = System.getenv("SIGNING_STORE_PASSWORD")
val customKeyAlias = System.getenv("SIGNING_KEY_ALIAS")
val customKeyPassword = System.getenv("SIGNING_KEY_PASSWORD")
val hasCustomSigning = !customKeystorePath.isNullOrBlank() &&
    !customStorePassword.isNullOrBlank() &&
    !customKeyAlias.isNullOrBlank() &&
    !customKeyPassword.isNullOrBlank() &&
    file(customKeystorePath).exists()

android {
    namespace = "com.mechi.tiktokdownload"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mechi.tiktokdownload"
        minSdk = 24
        targetSdk = 35
        versionCode = if (ciRunNumber != null) 10 + ciRunNumber else 13
        versionName = "2.0.3"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }
    }

    if (hasCustomSigning) {
        signingConfigs {
            getByName("debug") {
                storeFile = file(customKeystorePath!!)
                storePassword = customStorePassword
                keyAlias = customKeyAlias
                keyPassword = customKeyPassword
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

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
