plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}
android {
    namespace = "com.omnifiles.app"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.omnifiles.app"
        minSdk = 28        // androidx.pdf (read/render) supports API 28+
        targetSdk = 36     // Play requires 36 now, 37 from Aug 2027. Raise after testing on Android 17.
        versionCode = providers.environmentVariable("OMNI_VERSION_CODE").orNull?.toIntOrNull() ?: 14
        versionName = "1.0.0-rc2"
    }
    // Release signing comes from the environment (CI secrets or your shell), never from the repo.
    // Without OMNI_KEYSTORE_PATH the release build is simply left unsigned.
    signingConfigs {
        create("release") {
            val path = providers.environmentVariable("OMNI_KEYSTORE_PATH").orNull
            if (path != null) {
                storeFile = file(path)
                storePassword = providers.environmentVariable("OMNI_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("OMNI_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("OMNI_KEY_PASSWORD").orNull
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release").takeIf { it.storeFile != null }
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
    packaging {
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/INDEX.LIST", "META-INF/versions/**",
        )
    }
}
dependencies {
    implementation(project(":core:fs"))
    implementation(project(":core:jobs"))
    implementation(project(":core:net"))
    implementation(project(":core:vault"))
    implementation(project(":core:ui"))
    implementation(project(":feature:archive"))
    implementation(project(":feature:browser"))
    implementation(project(":feature:cleaner"))
    implementation(project(":feature:security"))
    implementation(project(":feature:home"))
    implementation(project(":feature:tools"))
    implementation(project(":feature:vault"))
    implementation(project(":feature:viewer"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.fragment) // BiometricPrompt needs a FragmentActivity
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.adaptive)
    implementation(libs.adaptive.layout)
    implementation(libs.adaptive.navigation3)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.work.runtime)
    implementation(libs.androidx.hilt.work)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
