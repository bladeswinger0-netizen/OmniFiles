plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "com.omnifiles.feature.office"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 28 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
}
dependencies {
    implementation(project(":core:ui"))
    implementation(libs.coroutines.android)
    implementation(libs.coil.compose)
    testImplementation(libs.junit)
    testImplementation(libs.kxml2) // JVM pull parser for unit tests; on device Android's own parser is used
}
