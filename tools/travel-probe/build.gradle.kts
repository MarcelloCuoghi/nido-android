plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.tools.travel"

    defaultConfig {
        applicationId = "org.opennest.nido.tools.travel"
        targetSdk = 36
        versionCode = 1
        versionName = "m2"
    }
    lint.disable += "OldTargetApi" // stesso target di Nido
}

dependencies {
    implementation(project(":android-runtime:travel-context"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.play.services.location)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
