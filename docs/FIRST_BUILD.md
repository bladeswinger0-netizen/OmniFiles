# First build checklist (1.0.0-rc1)

This project was written and statically checked without an Android SDK, so nothing here has been compiled or run on a device yet.
94 Kotlin files in 15 modules, 73 unit tests. `tools/audit.py` and `tools/lint_kotlin.py` pass (module wiring, imports, brackets,
cross-module visibility, Compose delegate imports). A real build is the next honest check.

## Steps
1. Install Android Studio (current stable) with JDK 17 and the Android 17 (API 37) SDK platform.
2. Open the folder. If Gradle asks for a wrapper: `gradle wrapper --gradle-version 9.7.1`, commit it, then sync.
3. `./gradlew testDebugUnitTest` (the engines: archives, Office, formulas, vault crypto, cleaner, security, recycle bin, network parsing).
4. `./gradlew assembleDebug`, install, grant "All files access" when asked.

## Where a first build is most likely to need a one-line fix
These are the calls written against APIs I could not compile against. If sync or compile stops, look here first:
| Where | Why |
|---|---|
| `core/ui/.../Theme.kt` | `MaterialExpressiveTheme` / `MotionScheme.expressive()`: signature checked against the Material 3 reference. Fallback if it ever fails: plain `MaterialTheme(colorScheme = scheme, content = content)` |
| `core/net/.../SmbClient.kt` | SMBJ method names checked against its docs, but never run against a server; access masks are deliberately minimal (read data, write/append data, delete) |
| `core/net/.../SftpClient.kt` | JSch `ls()` generics and `HostKeyRepository` overrides |
| `feature/archive/.../Readers.kt` | junrar `Archive(file, password)` and `FileHeader.isEncrypted`; zip4j `lastModifiedTimeEpoch` |
| `core/vault/.../VaultStore.kt` | Tink `AndroidKeysetManager` / `RegistryConfiguration` usage; confirm `tink-android:1.23.0` resolves |
| `feature/viewer/.../PdfContent.kt` | androidx.pdf is still beta: `PdfViewer(pdfDocument, state, modifier, ...)` and its `@ExperimentalPdfApi` opt-in are checked against the reference; beta APIs can still change between releases |
| `gradle/libs.versions.toml` | any artifact that fails to resolve (the icons artifact was one: now pinned to its real 1.7.8) |

## Device tests worth doing once
- SFTP, SMB and WebDAV against a real server (host-key prompt, password and key login, browse, copy, rename, delete).
- Vault: unlock prompt, add, preview, export, lock on leaving the app.
- Scanner on a few real APKs; cleaner on a folder you don't mind losing (everything goes to the Recycle Bin).
- An Excel, Word and PowerPoint file: edit, save, reopen in the original Office app.
