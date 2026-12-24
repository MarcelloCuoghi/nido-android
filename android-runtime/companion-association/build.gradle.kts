plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.opennest.nido.runtime.companion"
}

dependencies {
    implementation(libs.androidx.annotation)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
