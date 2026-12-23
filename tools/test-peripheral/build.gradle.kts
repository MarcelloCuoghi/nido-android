plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.tools.peripheral"

    defaultConfig {
        applicationId = "org.opennest.nido.tools.peripheral"
        minSdk = 27 // non è Nido: può girare su un secondo telefono più vecchio
        targetSdk = 36
        versionCode = 1
        versionName = "m2"
    }
    lint.disable += "OldTargetApi" // stesso target di Nido
}

dependencies {
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
