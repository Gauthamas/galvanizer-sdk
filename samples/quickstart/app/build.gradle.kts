plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.notes"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.example.notes"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions { jvmTarget = "11" }
}

// quickstart:begin
dependencies {
    implementation("in.gauthama.galvanizer:galvanizer-android:0.9.2")
    // For ComponentActivity: Galvanizer brings it in only at run time.
    implementation("androidx.activity:activity:1.12.3")
}
// quickstart:end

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
