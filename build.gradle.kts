import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.LibraryExtension
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinAndroidProjectExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
}

// Regole comuni ai moduli del runtime: ogni modulo dichiara solo il namespace e le dipendenze.
subprojects {
    val android = Action<AppliedPlugin> {
        extensions.configure<CommonExtension<*, *, *, *, *, *>>("android") {
            compileSdk = 36
            defaultConfig.minSdk = 31 // RFC-005 §3.2
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_21
                targetCompatibility = JavaVersion.VERSION_21
            }
            testOptions {
                unitTests.isIncludeAndroidResources = true
            }
            lint {
                warningsAsErrors = true
                // Le versioni le propone Dependabot: un rilascio esterno non deve rompere il build.
                disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
                disable += "UseTomlInstead" // i moduli di opennest-core arrivano dal composite build, senza versione
            }
        }
        // I test unitari girano sulla JVM del computer: servono le librerie native di SQLite per desktop.
        val sqlite = rootProject.libs.versions.sqlite.get()
        configurations.matching { it.name.endsWith("UnitTestRuntimeClasspath") }.configureEach {
            resolutionStrategy.dependencySubstitution {
                substitute(module("androidx.sqlite:sqlite-bundled-android"))
                    .using(module("androidx.sqlite:sqlite-bundled-jvm:$sqlite"))
            }
        }
    }
    pluginManager.withPlugin("com.android.library", android)
    pluginManager.withPlugin("com.android.library") {
        extensions.configure<LibraryExtension> { testOptions.targetSdk = 36 }
    }
    pluginManager.withPlugin("com.android.application", android)
    plugins.withId("org.jetbrains.kotlin.android") {
        extensions.configure<KotlinAndroidProjectExtension> {
            jvmToolchain(21)
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_21)
                allWarningsAsErrors.set(true)
            }
        }
    }
}
