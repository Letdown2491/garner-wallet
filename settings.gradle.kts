pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "garner-wallet"

// The library isn't on Maven Central yet, so it's built from a copy of Electuary's repository,
// which takes the place of xyz.electuary:electuary-android.
includeBuild(providers.gradleProperty("electuary").getOrElse("../electuary") + "/kotlin")

include(":app")
