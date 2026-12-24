plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.opennest.nido"

    defaultConfig {
        applicationId = "org.opennest.nido"
        targetSdk = 36 // RFC-005 §3.2
        versionCode = 1
        versionName = "0.1.0-m1"
        resValue("string", "app_version", "0.1.0-m1")
    }
    buildFeatures.compose = true
    lint.disable += "OldTargetApi" // il passaggio a 37 cambia le regole sull'audio in background: va pianificato (RFC-005 §3.2)
}

kotlin.compilerOptions.optIn.add("org.opennest.core.api.ExperimentalGattApi")

dependencies {
    implementation(project(":android-runtime:foreground-service"))
    implementation(project(":android-runtime:notification-delivery"))
    implementation(project(":android-runtime:simulated-transport"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.core)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
}
