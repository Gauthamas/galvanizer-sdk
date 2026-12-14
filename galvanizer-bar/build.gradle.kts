// Galvanizer command bar: UI only, no model, no core dependency. Plain Views so it overlays Compose or View hosts alike.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "in.gauthama.galvanizer.bar"
    compileSdk = 36
    defaultConfig { minSdk = 26 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}
dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.savedstate:savedstate:1.3.1") // rotation survival via the activity's SavedStateRegistry
    implementation("androidx.activity:activity:1.12.3")
    // Modifier.galvanizerAvoid(): compileOnly, so Views-only hosts do not pull in Compose; Compose hosts already have it.
    compileOnly(platform("androidx.compose:compose-bom:2024.09.00"))
    compileOnly("androidx.compose.ui:ui") // Back: cancel preview / collapse before the host handles it
}
