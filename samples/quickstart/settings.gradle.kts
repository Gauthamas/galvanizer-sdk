// The Galvanizer quick start sample: builds on its own, from this folder (not part of the library build).
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }

// quickstart:begin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        mavenLocal() // Galvanizer, from publishToMavenLocal
    }
}
// quickstart:end

rootProject.name = "galvanizer-quickstart"
include(":app")
