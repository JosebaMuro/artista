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
