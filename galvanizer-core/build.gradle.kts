// Galvanizer core: pure Kotlin (no Android). Registry DSL, Mapper interface, Validator, Executor.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    `java-library`
    `maven-publish`
}

// group and version: set for all four published modules in the root build.gradle.kts (galvanizer.version in
// gradle.properties).

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    withSourcesJar()
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_11) } }

dependencies {
    testImplementation("junit:junit:4.13.2")
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "galvanizer-core"
            from(components["java"])
        }
    }
}
