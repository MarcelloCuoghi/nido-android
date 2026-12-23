import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

android {
    namespace = "org.opennest.nido.runtime.recovery"
    compileSdk = 36

    defaultConfig {
        minSdk = 31 // RFC-005 §3.2
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
    testOptions {
        targetSdk = 36
        unitTests.isIncludeAndroidResources = true
    }
    lint {
        warningsAsErrors = true
        // Le versioni le propone Dependabot: un rilascio esterno non deve rompere il build.
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
        disable += "UseTomlInstead" // i moduli di opennest-core arrivano dal composite build, senza versione
    }
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
        allWarningsAsErrors.set(true)
    }
}

ksp {
    // Lo schema è versionato: serve a scrivere e provare le migrazioni.
    arg("room.schemaLocation", "$projectDir/schemas")
}

// I test unitari girano sulla JVM del computer: servono le librerie native di SQLite per desktop.
configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
    resolutionStrategy.dependencySubstitution {
        substitute(module("androidx.sqlite:sqlite-bundled-android"))
            .using(module("androidx.sqlite:sqlite-bundled-jvm:${libs.versions.sqlite.get()}"))
    }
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
