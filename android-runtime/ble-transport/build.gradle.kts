plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.runtime.ble"
}

kotlin.compilerOptions.optIn.add("org.opennest.core.api.ExperimentalGattApi")

dependencies {
    api(project(":android-runtime:monitoring-coordinator"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation("opennest-core.adapters:simulator")
    testImplementation("opennest-core:test-fixtures")
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
