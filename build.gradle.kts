plugins {
    id("com.android.application") version "8.13.2" apply false
    id("com.android.library") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

// Release packaging (tools/release.ps1). The four library modules are published, with sources, to a Maven-layout folder
// in this build, build/release/galvanizer-repo, through a repository named "release":
//   gradlew publishAllPublicationsToReleaseRepository -Pabis=arm64-v8a,x86_64
// Gradle writes the .pom, .module and .md5/.sha1/.sha256/.sha512 files. Nothing is published to mavenLocal.
val galvanizerVersion = providers.gradleProperty("galvanizer.version").get()
val releaseRepoDir = layout.buildDirectory.dir("release/galvanizer-repo")
val publishedModules = setOf("galvanizer-core", "galvanizer-bar", "galvanizer-mapper-slm", "galvanizer-android")

subprojects {
    if (name !in publishedModules) return@subprojects
    group = "in.gauthama.galvanizer"
    version = galvanizerVersion
    apply(plugin = "maven-publish")
    extensions.configure<PublishingExtension> {
        repositories { maven { name = "release"; url = uri(releaseRepoDir) } }
    }
    // galvanizer-core (plain Kotlin) declares its own publication; the Android libraries publish their release variant.
    plugins.withId("com.android.library") {
        extensions.configure<com.android.build.api.dsl.LibraryExtension> {
            publishing { singleVariant("release") { withSourcesJar() } }
        }
        afterEvaluate {
            extensions.configure<PublishingExtension> {
                publications {
                    create<MavenPublication>("release") {
                        from(components["release"])
                        artifactId = project.name
                    }
                }
            }
        }
    }
}
