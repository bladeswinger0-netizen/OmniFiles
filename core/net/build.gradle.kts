plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}
android {
    namespace = "com.omnifiles.core.net"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = 28; consumerProguardFiles("consumer-rules.pro") }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation(project(":core:fs"))
    implementation(libs.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.jsch)     // SFTP: maintained JSch fork (ed25519, rsa-sha2, chacha20, OpenSSH certs)
    implementation(libs.smbj)     // SMB2/SMB3 (SMB1 is deliberately unsupported)
    implementation(libs.okhttp)   // WebDAV over HTTPS

    testImplementation(libs.junit)
    testImplementation(libs.kxml2)
}
