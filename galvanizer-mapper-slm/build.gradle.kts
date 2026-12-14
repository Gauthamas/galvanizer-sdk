// Galvanizer small-model mapper: a galvanizer-core Mapper on llama.cpp (shared base GGUF + optional per-app LoRA GGUF).
// llama.cpp is NOT in the repo: it is a checkout outside it (../GalvanizerDeps/llama.cpp, or -PllamaDir=...), pinned to
// LLAMA_COMMIT below. The build fails if the checkout is at another commit, so the runtime matches the GGUF export
// (scripts/export_gguf.sh uses the same commit).
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val llamaCommit = "ed2153e708de813c35559102aed43b3085179c27"
val llamaDir = ((project.findProperty("llamaDir") as String?)?.let(::file)
    ?: rootProject.projectDir.parentFile.resolve("GalvanizerDeps/llama.cpp"))
if (gradle.startParameter.taskNames.any { it.contains("Native", true) || it.contains("assemble", true) || it.contains("AndroidTest", true) || it.contains("install", true) || it.contains("publish", true) }) {
    val head = providers.exec { commandLine("git", "-C", llamaDir.path, "rev-parse", "HEAD"); isIgnoreExitValue = true }
        .standardOutput.asText.get().trim()
    check(head == llamaCommit) { "llama.cpp at $llamaDir is at '$head', expected pinned $llamaCommit" }
}

android {
    namespace = "in.gauthama.galvanizer.slm"
    compileSdk = 36
    ndkVersion = "29.0.13113456"
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // -Pabis=arm64-v8a,x86_64 (x86_64 for the emulator: ARM translation is ~100x slower)
        ndk { abiFilters += ((project.findProperty("abis") as String?) ?: "arm64-v8a").split(",") }
        externalNativeBuild { cmake {
            arguments += listOf("-DLLAMA_DIR=" + llamaDir.invariantSeparatorsPath, "-DCMAKE_BUILD_TYPE=Release")
            cppFlags += "-O3"
        } }
    }
    // The androidTest APK runs the native code optimised too.
    buildTypes { debug { externalNativeBuild { cmake { arguments += "-DCMAKE_BUILD_TYPE=Release" } } } }
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.31.6" } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}

dependencies {
    api(project(":galvanizer-core"))
    implementation("androidx.lifecycle:lifecycle-process:2.10.0") // release the model when the app goes to the background
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // org.json is stubbed in JVM unit tests
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
