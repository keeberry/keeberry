plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// The release key and its passwords stay out of this public repository: they're Gradle properties in
// ~/.gradle/gradle.properties, as the README describes. Without them, release builds are unsigned.
val releaseStore = providers.gradleProperty("keeberryStoreFile").orNull

android {
    namespace = "app.keeberry"
    compileSdk = 37
    // NDK r28 and later align native libraries to 16 KB pages by default.
    ndkVersion = libs.versions.ndk.get()

    defaultConfig {
        applicationId = "app.keeberry"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk {
            // 64-bit only: phones, and emulators on x86_64 hosts.
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = providers.gradleProperty("keeberryStorePassword").get()
                keyAlias = providers.gradleProperty("keeberryKeyAlias").get()
                // A PKCS12 keystore, which keytool makes, has one password for itself and its keys.
                keyPassword = storePassword
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }

    lint {
        // Any new warning fails the build. Update checks are left out: they need the network and
        // upgrades are done on purpose.
        warningsAsErrors = true
        abortOnError = true
        disable += setOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }

    sourceSets {
        // Device tests open the same database fixtures as the JVM tests.
        getByName("androidTest").resources.srcDir("src/test/resources")
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.layout)
    implementation(libs.compose.material3.adaptive.navigation)
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.bouncycastle)
    implementation(libs.yubikit.android)
    implementation(libs.yubikit.otp)
    implementation(libs.zxing.core)
    debugImplementation(libs.compose.ui.tooling)
    // Hosts the activity that Compose tests set content in.
    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.compose.ui.test.junit4)
}
