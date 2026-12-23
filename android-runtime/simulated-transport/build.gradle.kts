plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "org.opennest.nido.runtime.simulated"
}

kotlin.compilerOptions.optIn.add("org.opennest.core.api.ExperimentalGattApi")

dependencies {
    api(project(":android-runtime:monitoring-coordinator"))
    api("opennest-core.adapters:simulator")
    implementation(libs.kotlinx.coroutines.android)
}
