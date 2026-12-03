// AgentIDE — com.agentide.feature.terminal module.
// AGP 9.5.0 rule: NO `org.jetbrains.kotlin.android` plugin is applied
// anywhere in this project. AGP 9 has built-in Kotlin support; only
// the Compose plugin (version = Kotlin version) is used where needed.

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.hilt)
    alias(libs.plugins.ksp)
}

android {
    namespace = "com.agentide.feature.terminal"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        // v0.23.8: 26 — the Termux terminal-view / terminal-emulator
        // libraries declare minSdk 26, so the app must too (was 24;
        // drops Android 7.0/7.1, no impact on Ko's Android 16 phone).
        minSdk = 26
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core:common"))
    implementation(project(":core:database"))
    implementation(project(":core:security"))
    implementation(project(":core:filesystem"))
    implementation(project(":runtime:manager"))
    // Termux terminal (v0.23.8, replaces the deleted :terminal:pty
    // + the ported VT emulator + Canvas view): terminal-view and
    // terminal-emulator from termux-app v0.118.3 via JitPack,
    // Apache-2.0 — see README's License section (the shipped app
    // is effectively GPL-3.0 because of them).
    implementation("com.github.termux.termux-app:terminal-view:v0.118.3")
    implementation("com.github.termux.termux-app:terminal-emulator:v0.118.3")
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
