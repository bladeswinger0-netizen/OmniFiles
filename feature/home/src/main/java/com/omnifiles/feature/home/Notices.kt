package com.omnifiles.feature.home

/**
 * Open-source components shipped in the app. `tools/audit.py` fails the build if a library in the version catalog is not
 * covered by one of the [modules] prefixes below, and `tools/gen_notices.py` turns this list into THIRD_PARTY_NOTICES.md.
 */
data class Notice(val name: String, val license: String, val url: String, val modules: List<String>, val note: String? = null)

val NOTICES = listOf(
    Notice("AndroidX, Jetpack Compose, Material 3, Media3, Navigation 3, WorkManager, Biometric, PDF", "Apache License 2.0", "https://developer.android.com/jetpack/androidx", listOf("androidx.")),
    Notice("Kotlin, kotlinx.coroutines, kotlinx.serialization", "Apache License 2.0", "https://kotlinlang.org", listOf("org.jetbrains.kotlinx:")),
    Notice("Dagger and Hilt", "Apache License 2.0", "https://dagger.dev", listOf("com.google.dagger:")),
    Notice("Coil", "Apache License 2.0", "https://coil-kt.github.io/coil", listOf("io.coil-kt.coil3:")),
    Notice("OkHttp", "Apache License 2.0", "https://square.github.io/okhttp", listOf("com.squareup.okhttp3:")),
    Notice("Google Tink", "Apache License 2.0", "https://github.com/tink-crypto/tink-java", listOf("com.google.crypto.tink:")),
    Notice("Apache Commons Compress", "Apache License 2.0", "https://commons.apache.org/proper/commons-compress", listOf("org.apache.commons:")),
    Notice("zip4j", "Apache License 2.0", "https://github.com/srikanth-lingala/zip4j", listOf("net.lingala.zip4j:")),
    Notice("SMBJ (SMB2/3 client), with Bouncy Castle", "Apache License 2.0; Bouncy Castle: MIT", "https://github.com/hierynomus/smbj", listOf("com.hierynomus:")),
    Notice("JSch, maintained fork (SFTP)", "BSD-style license", "https://github.com/mwiede/jsch", listOf("com.github.mwiede:")),
    Notice("XZ for Java", "Public domain / BSD Zero Clause", "https://tukaani.org/xz/java.html", listOf("org.tukaani:")),
    Notice(
        "junrar (RAR extraction)", "UnRAR license", "https://github.com/junrar/junrar", listOf("com.github.junrar:"),
        note = "Based on the UnRAR source by Alexander Roshal. It may be used and distributed inside other software to read RAR archives, " +
            "but it may not be used to create RAR-compatible archivers or to re-create the RAR compression algorithm. " +
            "OmniFiles only extracts RAR archives; it never creates them. Full terms: https://www.rarlab.com/rar_add.htm",
    ),
)
