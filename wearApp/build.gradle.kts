import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Phase 0 spike: plain platform APIs (no Compose); only the Wear status-indicator libraries.
// M1 turns this into the real Wear OS app.
plugins {
    alias(libs.plugins.androidApplication)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.wear.ongoing)
    implementation(libs.wear.complications.dataSource)
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.testJunit)
}

android {
    namespace = "com.example.treaty.wear"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "com.example.treaty.wear"
        minSdk = 30 // Wear OS 3
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.0.1-spike"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
