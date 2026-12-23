plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.opennest.nido.runtime.recovery"
}

ksp {
    // Lo schema è versionato: serve a scrivere e provare le migrazioni.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    api("opennest-core:core-engine")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.sqlite.bundled)
    ksp(libs.room.compiler)

    testImplementation("opennest-core:test-fixtures")
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
