// Test hosts for the command bar (emulator matrix): Compose with/without bottom nav, and a plain Views screen.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "in.gauthama.galvanizer.bardemo"
    compileSdk = 36
    defaultConfig { applicationId = "in.gauthama.galvanizer.bardemo"; minSdk = 26; targetSdk = 36; versionCode = 1; versionName = "0.1"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_11; targetCompatibility = JavaVersion.VERSION_11 }
    kotlinOptions { jvmTarget = "11" }
}
dependencies {
    implementation(project(":galvanizer-bar"))
    implementation("androidx.activity:activity-compose:1.12.3")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    androidTestImplementation("androidx.test:runner:1.7.0") // a11y action test (UiAutomation), emulator only
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
