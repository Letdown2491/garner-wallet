import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "xyz.electuary.garner"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "xyz.electuary.garner"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.3.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Garner's own signing key, described by a file outside the repository. Without it, release
    // builds use the debug key, which is fine for trying the app out.
    val ownKey = providers.gradleProperty("signing").orNull?.let { path ->
        val key = Properties().apply { file(path).inputStream().use(::load) }
        signingConfigs.create("garner") {
            storeFile = file(key.getProperty("storeFile"))
            storePassword = key.getProperty("password")
            keyAlias = "garner"
            keyPassword = key.getProperty("password")
        }
    }

    buildTypes {
        debug {
            // Installs beside a release build, whose key and wallet are different.
            applicationIdSuffix = ".debug"
            // Offers the devnet on a computer connected by USB. See README.md.
            buildConfigField("boolean", "TEST_CHAIN", "true")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = ownKey ?: signingConfigs.getByName("debug")
            val testChain = providers.gradleProperty("testChain").getOrElse("false")
            buildConfigField("boolean", "TEST_CHAIN", testChain)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation("xyz.electuary:electuary-android")
    implementation(project(":scruple-cash"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")

    implementation("androidx.biometric:biometric:1.4.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.google.zxing:core:3.6.0")
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("CameraX asks for a version affected by GHSA-xxph-c9ww-hj94")
        }
    }

    testImplementation("junit:junit:4.13.2")
    // Android's own org.json only works on a phone, so the tests use the original.
    testImplementation("org.json:json:20261213")
}
