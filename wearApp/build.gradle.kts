import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Still the Phase 0 spike service (plain platform APIs), now on the shared codecs. M2 replaces it with the real
// TetherService; Compose for Wear arrives with the UI.
plugins {
    alias(libs.plugins.androidApplication)
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_11
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.wear.ongoing)
    implementation(libs.wear.complications.dataSource)
}

android {
    namespace = "app.tether.wear"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "app.tether.wear"
        minSdk = 30 // Wear OS 3
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 1
        versionName = "0.1.0-m1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
