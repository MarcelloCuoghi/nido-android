plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.opennest.nido.runtime.delivery"
}

dependencies {
    api(project(":android-runtime:monitoring-coordinator"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
