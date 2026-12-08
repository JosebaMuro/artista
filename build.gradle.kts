// The Android Gradle Plugin must share the root classloader with the Kotlin plugins (AGP 9 built-in Kotlin),
// but builds without the Android SDK (desktop, local core tests) must not need to resolve it.
buildscript {
    val wantAndroid = gradle.startParameter.projectProperties["artista.android"]?.toBoolean()
        ?: (System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null)
    if (wantAndroid) {
        repositories {
            google()
            mavenCentral()
        }
        dependencies { classpath("com.android.tools.build:gradle:9.5.0") }
    }
}

plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    kotlin("plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.compose") version "1.13.0" apply false
}

allprojects {
    group = "app.artista"
    version = providers.gradleProperty("artista.version").getOrElse("0.1.0-beta.1")
}
