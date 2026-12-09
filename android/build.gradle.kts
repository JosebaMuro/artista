plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

val artistaVersion = rootProject.version.toString()

android {
    namespace = "app.artista"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.artista"
        // Android 10+: Vulkan 1.1 is mandatory on 64-bit devices and MediaStore.RELATIVE_PATH exists.
        minSdk = 29
        targetSdk = 36
        versionName = artistaVersion
        versionCode = (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1)
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        create("release") {
            val ks = System.getenv("ARTISTA_KEYSTORE_FILE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("ARTISTA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("ARTISTA_KEY_ALIAS")
                keyPassword = System.getenv("ARTISTA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            val release = signingConfigs.getByName("release")
            signingConfig = if (release.storeFile != null) release else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { compose = true }

    sourceSets {
        getByName("main") {
            kotlin.srcDir("../ui-shared/src")
        }
    }

    packaging {
        // The engines are executables shipped as lib*.so: they must be extracted to disk to be exec()'d.
        jniLibs.useLegacyPackaging = true
    }

    androidResources {
        // The bundled prompt LLM is copied out of the APK once; keep it uncompressed for a fast copy.
        noCompress += "gguf"
    }
}

dependencies {
    implementation(project(":core"))
    val bom = platform("androidx.compose:compose-bom:2026.11.01")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
}
