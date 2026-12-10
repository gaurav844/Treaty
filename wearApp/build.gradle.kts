import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// M2: TetherService (always-connected link) + iPhone notifications and calls as Wear OS system notifications.
// Plain platform views for the small status and call screens.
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
    testImplementation(libs.kotlin.testJunit)
}

android {
    namespace = "app.tether.wear"
    compileSdk = libs.versions.android.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "app.tether.wear"
        minSdk = 30 // Wear OS 3
        targetSdk = libs.versions.android.targetSdk.get().toInt()
        versionCode = 2
        versionName = "0.2.0-m2"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
