plugins { alias(libs.plugins.android.library) }
android {
    namespace = "com.omnifiles.feature.archive"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 28 }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    defaultConfig { consumerProguardFiles("consumer-rules.pro") }
}
dependencies {
    implementation(project(":core:fs"))
    implementation(libs.coroutines.android)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.junrar)
    implementation(libs.zip4j)
    testImplementation(libs.junit)
}
