// Glue: the command bar driven by galvanizer-core and a Mapper (the SLM mapper on device). Five-line integration:
// GalvanizerBar.attach(activity, registry, mapper) { currentScreenId }.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "in.gauthama.galvanizer.android"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}
dependencies {
    api(project(":galvanizer-core"))
    api(project(":galvanizer-bar"))
    api(project(":galvanizer-mapper-slm"))
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity:1.12.3") // already used by galvanizer-bar (mic permission request) // already used by galvanizer-bar (ViewCompat state descriptions)
    // handlerSuspend / inverseSuspend only (galvanizer-core has no coroutines); 1.46 MB jar.
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation("junit:junit:4.13.2")
}
