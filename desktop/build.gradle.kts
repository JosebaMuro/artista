import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets["main"].kotlin.srcDir("../ui-shared/src")
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
}

compose.desktop {
    application {
        mainClass = "app.artista.desktop.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.AppImage)
            packageName = "Artista"
            // MSI/DEB need a numeric version.
            packageVersion = rootProject.version.toString().substringBefore('-')
            description = "Generador local de imágenes fotorrealistas"
            vendor = "Artista"
            // Native engines + bundled prompt LLM, laid out by CI in desktop/resources/<os>-x64 and /common.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules("java.net.http", "jdk.crypto.ec")
            windows {
                menuGroup = "Artista"
                upgradeUuid = "6f0f5f7e-3a7c-4a4b-9a55-5d1f3e2b9c11"
                dirChooser = true
                perUserInstall = true
            }
            linux { packageName = "artista" }
        }
        buildTypes.release.proguard { isEnabled.set(false) }
    }
}
