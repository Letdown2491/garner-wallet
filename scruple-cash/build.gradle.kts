// scruple-mint's Kotlin SDK for ecash, compiled from its sources. Its native library is built
// beforehand with sdk/kotlin/scripts/build-native.sh, which also writes the generated bindings.
plugins {
    id("com.android.library")
}

val sdk = rootDir.resolve(providers.gradleProperty("scrupleMint").getOrElse("../scruple-mint")).resolve("sdk/kotlin")

android {
    namespace = "money.scruple.ecash.android"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 26
        consumerProguardFiles(sdk.resolve("scruple-cash-android/consumer-rules.pro"))
    }

    lint {
        // The generated bindings use java.lang.ref.Cleaner only after checking that the phone has
        // it, and fall back to JNA's cleaner on older ones. Lint can't see that check.
        disable += "NewApi"
    }

    sourceSets {
        getByName("main") {
            kotlin.directories += listOf(
                sdk.resolve("scruple-cash-core/src/main/kotlin").path,
                sdk.resolve("scruple-cash-core/src/generated/kotlin").path,
                sdk.resolve("scruple-cash-android/src/main/kotlin").path,
            )
            jniLibs.directories += sdk.resolve("scruple-cash-android/src/main/jniLibs").path
        }
    }
}

dependencies {
    // Electuary brings the same library for Android, at a version both work with.
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    api("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
}
