// Plants: the Galvanizer feature tour (see README.md). The model is loaded from the app's external files dir
// (models/base100v2.gguf, pushed with adb): no model files in the APK or the repo.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "in.gauthama.galvanizer.sample"
    compileSdk = 36
    defaultConfig {
        applicationId = "in.gauthama.galvanizer.sample"; minSdk = 26; targetSdk = 36; versionCode = 1; versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // -Pabis=x86_64 for the emulator
        ndk { abiFilters += ((project.findProperty("abis") as String?) ?: "arm64-v8a").split(",") }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}
dependencies {
    implementation(project(":galvanizer-android"))
    implementation("androidx.activity:activity:1.12.3")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

// Demo APKs: -PbundleModel=<path to the .gguf> puts the model in the debug APK (uncompressed asset) and copies it on
// first start to <external files>/models/base100v2.gguf (src/bundledModel). Without the property nothing changes.
val bundleModel = (findProperty("bundleModel") as String?)?.let(::file)
if (bundleModel != null) {
    val modelAssets = layout.buildDirectory.dir("bundledModel").get().asFile // a plain folder: newer AGP refuses a Provider here
    val copyModel = tasks.register<Copy>("copyBundledModel") { from(bundleModel); into(modelAssets); rename { "base100v2.gguf" } }
    android.androidResources.noCompress += "gguf"
    android.sourceSets.getByName("debug") {
        java.srcDir("src/bundledModel/java"); manifest.srcFile("src/bundledModel/AndroidManifest.xml"); assets.srcDir(modelAssets)
    }
    tasks.named("preBuild") { dependsOn(copyModel) }
}
