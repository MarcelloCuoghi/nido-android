rootProject.name = "nido-android"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

// Il Core si compila dai sorgenti: i due repository stanno nella stessa cartella (README, «Build»).
includeBuild("../opennest-core")

// Un modulo entra nel build quando contiene codice.
include(":android-runtime:recovery")
include(":android-runtime:monitoring-coordinator")
include(":android-runtime:foreground-service")
include(":android-runtime:simulated-transport")
include(":android-runtime:travel-context")
include(":android-runtime:companion-association")
include(":android-runtime:ble-transport")
include(":android-runtime:notification-delivery")
include(":app")
include(":tools:test-peripheral")
include(":tools:presence-probe")
include(":tools:travel-probe")
