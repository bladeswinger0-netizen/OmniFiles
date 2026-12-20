# OmniFiles audit report: 2026-11-14 (updated 2026-11-25)

Scope: build toolchain, every pinned dependency, security advisories, CI, and project wiring.
Method: official release pages and registries (not memory); static checks by `tools/audit.py` (also run in CI).
Not done here: a real Gradle build, device tests and a lint run. This environment has no Android SDK, so the first sync on your machine remains the final check.

## Updated in this audit
| Item | From | To | Why |
|---|---|---|---|
| Android Gradle Plugin | 9.2.1 | **9.3.3** | 9.3.x line (Jul 2026); 9.3.1/9.3.2 fixed dex-verification, R8 determinism and a lint crash |
| Gradle | 9.4.1 | **9.7.1** | current stable; Kotlin 2.4.20 officially supports 9.7; AGP 9.3 needs 9.5+ |
| Hilt (Dagger) | 2.60 | **2.60.1** | fixes a 2.60 regression where Hilt compiler options were not applied |
| Navigation 3 | 1.2.0 | **1.2.1** | patch release (Nov 2026) |
| androidx.hilt | 1.3.0 | **1.4.0** | stable release (Jul 2026) |
| androidx.core | 1.19.0 | **1.19.1** | patch |
| Media3 | 1.11.0 | **1.11.1** | patch |
| GitHub Actions | checkout v6, upload-artifact v4 | **checkout v7, upload-artifact v7** | current majors |
| CI | | + `tools/audit.py` step | catches catalog/module wiring mistakes before Gradle does |

## Second pass (25 Nov 2026): the releases I had been waiting for shipped
| Item | From | To |
|---|---|---|
| Jetpack Compose | 1.12.1 | **1.13.0** (stable, 18 Nov) |
| Material 3 | 1.4.0 | **1.5.0** (stable, 18 Nov; Material 3 Expressive) |
| Navigation 3 | 1.2.1 | **1.2.2** |
| Lifecycle | 2.11.0 | **2.11.1** |
The app theme now uses `MaterialExpressiveTheme` with the expressive motion scheme.

## Bug found and fixed in the final pass
`androidx.compose.material:material-icons-extended` was pinned to the Compose version, but that artifact stopped at **1.7.8** and has no
1.12/1.13 release, so Gradle sync would have failed. It now has its own version entry (`composeIcons = "1.7.8"`).
Lesson recorded in `tools/audit.py` and this report: not every artifact in a group follows the group's version; check each coordinate.

## Confirmed current (no change needed)
Kotlin 2.4.20 (2.5.0 is beta only), KSP 2.3.10, Compose 1.12.1 and Material 3 1.4.0 (stable), activity 1.13.0, lifecycle 2.11.0, Material 3 adaptive 1.3.0, WorkManager 2.11.2, exifinterface 1.4.2, coroutines 1.11.0, kotlinx-serialization 1.10.0, commons-compress 1.28.0, xz 1.12, zip4j 2.11.6, jsch 2.28.6, smbj 0.15.0, OkHttp 5.4.0, Coil 3.6.1, setup-java v5, setup-gradle v6.

## Added after the audit (vault sprint), verified at the time
Tink (tink-android) 1.23.0, AndroidX Biometric 1.1.0 (stable), AndroidX Fragment 1.9.1 (BiometricPrompt needs a FragmentActivity, so MainActivity now extends it).
Tink 1.23.0 comes from the project's GitHub releases page; confirm it resolves on your first sync.

## Deliberately not adopted
- Media3 1.12.0-rc01 (stable is still 1.11.1), exifinterface 1.5.0-beta02, biometric 1.4.0-rc01 (stable is 1.1.0), activity 1.14 alpha: pre-releases.
- androidx.pdf is still 1.0.0-beta01: no stable release exists yet. Pinned to the newest available.
- actions/setup-java v6: upstream marks it as in development.
- targetSdk stays 36 (Google Play requires 36 now, 37 from Aug 2027): raise after testing on Android 17.

## Security advisories reviewed
- junrar: CVE-2026-28208 (fixed 7.5.8) and CVE-2026-41245 (fixed 7.5.10): pinned to 7.5.10, so both are closed. Extraction in this app also never joins archive paths (names go through `createFile`).
- xz 1.10/1.11 LZMA encoder bug: pinned to 1.12.
- No other open advisories found for the pinned versions in this pass. Re-run when upgrading; Dependabot (weekly) is configured for Gradle and Actions.

## Open items for you (need a machine with the Android SDK)
1. Run `gradle wrapper --gradle-version 9.7.1`, commit the wrapper, then `./gradlew testDebugUnitTest lintDebug assembleDebug`.
2. Test on a real device: SFTP, SMB (written without a live server), WebDAV, and the scanner on a handful of real APKs.
3. `QUERY_ALL_PACKAGES` and `MANAGE_EXTERNAL_STORAGE` need a Play policy declaration if you publish there.
4. Vault: test the unlock prompt and an add/preview/export round trip on a real device (the crypto is unit-tested; the Keystore and BiometricPrompt need hardware).
