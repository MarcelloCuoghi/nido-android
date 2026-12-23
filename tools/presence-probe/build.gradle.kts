plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.tools.probe"

    defaultConfig {
        applicationId = "org.opennest.nido.tools.probe"
        minSdk = 33 // la presenza CDM di Nido parte da qui
        targetSdk = 36
        versionCode = 1
        versionName = "m2"
    }
    lint.disable += "OldTargetApi" // stesso target di Nido: le regole sull'avvio dal background devono coincidere
}

dependencies {
    implementation(project(":android-runtime:companion-association"))

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
