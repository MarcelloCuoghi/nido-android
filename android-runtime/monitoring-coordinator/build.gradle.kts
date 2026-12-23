plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.runtime.coordinator"
}

kotlin.compilerOptions.optIn.add("org.opennest.core.api.ExperimentalGattApi")

dependencies {
    api(project(":android-runtime:recovery"))
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(project(":android-runtime:simulated-transport"))
    testImplementation("opennest-core:test-fixtures")
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}
