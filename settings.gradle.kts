pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
    plugins {
        // Declared here (not in the root build) so builds without the Android SDK
        // never need to resolve the Android Gradle Plugin.
        id("com.android.application") version "9.5.0"
    }
}

dependencyResolutionManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "artista"

include(":core")

val withDesktop = providers.gradleProperty("artista.desktop").orNull != "false"
val withAndroid = providers.gradleProperty("artista.android").orNull?.toBoolean()
    ?: (System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null)

if (withDesktop) include(":desktop")
if (withAndroid) include(":android")
