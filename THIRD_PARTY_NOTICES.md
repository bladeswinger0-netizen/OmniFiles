# Third-party notices

OmniFiles is built on the open-source projects below, each used under its own license. The same list appears in the app (Home, Info icon).

## AndroidX, Jetpack Compose, Material 3, Media3, Navigation 3, WorkManager, Biometric, PDF
- License: Apache License 2.0
- https://developer.android.com/jetpack/androidx

## Kotlin, kotlinx.coroutines, kotlinx.serialization
- License: Apache License 2.0
- https://kotlinlang.org

## Dagger and Hilt
- License: Apache License 2.0
- https://dagger.dev

## Coil
- License: Apache License 2.0
- https://coil-kt.github.io/coil

## OkHttp
- License: Apache License 2.0
- https://square.github.io/okhttp

## Google Tink
- License: Apache License 2.0
- https://github.com/tink-crypto/tink-java

## Apache Commons Compress
- License: Apache License 2.0
- https://commons.apache.org/proper/commons-compress

## zip4j
- License: Apache License 2.0
- https://github.com/srikanth-lingala/zip4j

## SMBJ (SMB2/3 client), with Bouncy Castle
- License: Apache License 2.0; Bouncy Castle: MIT
- https://github.com/hierynomus/smbj

## JSch, maintained fork (SFTP)
- License: BSD-style license
- https://github.com/mwiede/jsch

## XZ for Java
- License: Public domain / BSD Zero Clause
- https://tukaani.org/xz/java.html

## junrar (RAR extraction)
- License: UnRAR license
- https://github.com/junrar/junrar
- Based on the UnRAR source by Alexander Roshal. It may be used and distributed inside other software to read RAR archives, but it may not be used to create RAR-compatible archivers or to re-create the RAR compression algorithm. OmniFiles only extracts RAR archives; it never creates them. Full terms: https://www.rarlab.com/rar_add.htm

## Before publishing
Add the full license texts (Apache-2.0 from https://www.apache.org/licenses/LICENSE-2.0.txt, the JSch BSD text, the Bouncy Castle MIT text, and the complete UnRAR license from https://www.rarlab.com/rar_add.htm) as files under app/src/main/res/raw and link them from the About screen. License names above are as declared by each project; confirm them when you upgrade a library.
