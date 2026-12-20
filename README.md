# OmniFiles
All-in-one Android file manager + archiver + viewers (PDF, DOCX/XLSX/PPTX, images, media, text).

## Toolchain (verified against official sources, 2026-11-11)
| | |
|---|---|
| Android Gradle Plugin | 9.3.3 (built-in Kotlin, new DSL), Gradle 9.7.1, JDK 17 |
| Kotlin / KSP / Hilt | 2.4.20 / 2.3.10 / 2.60 |
| Compose / Material 3 | 1.13.0 / 1.5.0 (stable; Material 3 Expressive motion) |
| Navigation | Navigation 3 (1.2.2) + Material 3 adaptive list-detail (1.3.0) |
| Media / PDF / Images | Media3 1.11.0, androidx.pdf 1.0.0-beta01 (Compose `PdfViewer`), Coil 3.6.1 |
| Background | WorkManager 2.11.2 |
| SDK | compileSdk 37 (Android 17), targetSdk 36, minSdk 28 |

**Status: 1.0.0-rc1.** Statically checked, not yet compiled or run on a device. Start with [`docs/FIRST_BUILD.md`](docs/FIRST_BUILD.md).

## Run
1. Android Studio (latest stable, JDK 17). Open the folder; Gradle syncs from `gradle-wrapper.properties`.
2. Run on a device, grant "All files access".

## Modules
- `:core:fs` VirtualFile / providers / registry · `:core:jobs` copy-move-zip engine (WorkManager) · `:core:ui` theme
- `:feature:archive` browse ZIP/APK/JAR/7z/RAR/TAR as folders · `:feature:browser` file manager UI
- `:feature:viewer` image (zoom), video/audio (Media3), PDF (androidx.pdf), text/code viewer + editor, "Open with…"
- `:feature:office` dependency-free engine for OOXML and OpenDocument. View: DOCX, XLSX, PPTX, ODT, ODS, ODP. Edit: Word text (edit / insert / delete paragraphs), Excel cells (values, formulas, new rows/columns), PowerPoint slide text, OpenDocument text and presentation paragraphs. Saves are verified and atomic (temp copy -> re-read -> swap); anything not understood is copied through untouched.

## Clean-up and security (what they do and don't do)
- **Clean up** never deletes directly: items go to the Recycle Bin for 30 days. Android doesn't let any app clear other apps' caches, so there is deliberately no fake "cache cleaner" or RAM booster.
- **Risk scoring** lists the reason for every point (SMS access, accessibility service, overlays, sideloading...). It is an indicator, not a malware verdict: many legitimate apps use these powers.
- **Disguised files**: magic-byte checks catch a "photo" that is really a program, double extensions like `invoice.pdf.apk`, and look-alike archives.
- **Reputation lookup** is opt-in and uses your own free keys. Only the SHA-256 hash is sent, never the file. VirusTotal's free tier is personal, non-commercial use (4/min, 500/day); MalwareBazaar needs a free abuse.ch Auth-Key.
- **Device check** covers screen lock, patch age, Android version, encryption, USB debugging, developer options, root signs, accessibility services, device admins and notification access, with a link to the right Settings screen.
- **Photo metadata remover**: select photos in the browser, More, Remove photo metadata. Saves a cleaned copy; the original is untouched.
- This is not a full antivirus. Keep Google Play Protect on.

## About and licenses
- Home, Info icon: lists every open-source component and its license. `THIRD_PARTY_NOTICES.md` is generated from the same list (`python3 tools/gen_notices.py`), and `tools/audit.py` fails if a dependency has no notice.
- junrar is under the UnRAR license: fine for extracting RAR archives (all this app does), but it may not be used to create RAR-compatible archivers.

## Private vault
- Add files from the vault screen (originals stay) or use **More, Move to vault** in the browser: each file is encrypted, proven to decrypt correctly, and only then is the original deleted.
- Files are encrypted in a stream (big videos never sit in memory) with AES-256-GCM in 1 MB segments; any tampering is detected, and a ciphertext can't be swapped under another entry. Names, types and sizes live in an encrypted index.
- The unlock prompt (fingerprint, face or screen-lock PIN) is an app lock; the encryption keys are protected by the Android Keystore. A device with no screen lock can't use the vault.
- The vault locks when the app leaves the foreground. Previews are decrypted to cache only while open and wiped on lock and on every app start.
- Honest limits: flash storage can't be securely wiped, so a deleted original may be recoverable by forensic tools until overwritten; vault files are deliberately not backed up and can't be restored on another phone (the key is tied to this device).

## Network and cloud
- **SFTP**: password or private key; the server's host key is shown once for you to confirm, then pinned. It is verified during the handshake, before any password or key is sent.
- **SMB**: SMB2/SMB3 shares (Windows, Samba, NAS). SMB1 is deliberately unsupported.
- **WebDAV**: HTTPS only (Nextcloud, ownCloud, many NAS boxes). Plain http:// is refused because the password would travel unencrypted.
- **Google Drive, OneDrive, Dropbox, SD cards, USB drives**: added through Android's system folder picker. The provider apps handle sign-in, so this app stores no cloud credentials and needs no API keys.
- Saved servers (including passwords and keys) live in one file encrypted with a non-exportable Android Keystore key.
- Archives on any of these locations open like local ones (they are staged to cache first).

## Storage tools
- **Analyzer**: scans a volume once and shows usage by type, the largest folders and files, and lets you send big files to the Recycle Bin.
- **Recycle Bin**: delete moves local files into `<volume>/.OmniFiles/trash` (an instant rename); restore, delete forever, or wait 30 days for automatic removal. Non-local items are deleted permanently after a clear warning.

## Archives
- Create ZIP or 7z; add a password for AES-256 (ZIP via zip4j, 7z via commons-compress, 7-Zip compatible).
- Open encrypted ZIP / 7z / RAR: the app asks for the password, rejects a wrong one, and remembers it in memory only for the session.
- Passwords never touch WorkManager's database: only an in-memory token travels with the job.

## Browsing
- List or grid view (image thumbnails), remembered between launches; recursive, cancellable search (also inside archives).
- Tablets, foldables and desktop windows get a two-pane layout (files + preview) automatically.

## CI / release
- `.github/workflows/ci.yml`: unit tests, lint, debug APK on every push/PR.
- `.github/workflows/release.yml`: push a tag like `v0.7.0` to build, sign and publish APK + AAB.
- Create a key once: `keytool -genkeypair -v -keystore release.jks -alias omnifiles -keyalg RSA -keysize 4096 -validity 10000`
- Add repository secrets: `OMNI_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `OMNI_KEYSTORE_PASSWORD`, `OMNI_KEY_ALIAS`, `OMNI_KEY_PASSWORD`.
- Locally, export the same `OMNI_KEYSTORE_*` variables before `gradle assembleRelease`; without them the release build stays unsigned.
- Run `gradle wrapper --gradle-version 9.7.1` once and commit the wrapper, then CI can use `./gradlew`.

## Notes
- Security: junrar is pinned to 7.5.10 (earlier versions have path-traversal CVEs); xz 1.12 fixes an encoder bug in 1.10/1.11.
- Raise `targetSdk` to 37 after testing on Android 17 (Play requires it from Aug 2027).
- Editing limits (by design, to never corrupt files): formulas are limited to + - * / ^ %, cell refs, ranges and SUM/AVERAGE/MIN/MAX/COUNT/ABS/ROUND (including references to other sheets such as `Sheet2!A1` or `'Q1 Sales'!B2:B9`; anything else is rejected before it can reach the file); shared/array formulas are read-only; Word paragraphs with links, fields, pictures or tracked changes are read-only and table paragraphs can't be deleted; PowerPoint slide text is editable (text with links or fields stays read-only); OpenDocument text and presentations: paragraph text is editable (links, fields, notes and pictures stay read-only), spreadsheets are view-only. Legacy .doc/.xls/.ppt and password-protected files open via "Open with…".

## Next
- Sprint 11: Compose 1.13 / Material 3 Expressive once stable, androidx.pdf 1.0 when it leaves beta, cross-sheet Excel formulas, PPTX/ODF editing, more cloud providers
- Re-run `docs/AUDIT.md` checks before every release
