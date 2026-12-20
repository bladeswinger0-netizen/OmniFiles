# OmniFiles consolidated repair notes

This package is based on the uploaded `OmniFiles.zip` source tree. The following changes were applied during this repair pass:

- Pinned all 15 Android modules to compile SDK 37 minor API level 1, matching the supplied Termux SDK platform.
- Added the direct Activity Compose dependency to the Security feature.
- Added the AndroidX PDF document service artifact required by the PDF viewer implementation.
- Added the missing `fillMaxWidth` import in the Vault screen.
- Renamed the TAR stream factory to avoid Kotlin `buildList` receiver name resolution.
- Fixed 7z password probing so encrypted content methods are inspected after decoder initialization; missing and incorrect passwords are distinguished.
- Adjusted the Security score so warnings receive 25% rather than 50% credit.
- Updated the ODP reader test to assert the editable document-wide indexes that the reader/editor already implement, and corrected stale read-only documentation.

## Validation performed in this environment

- ZIP integrity checked before extraction.
- `python tools/audit.py` passed after the changes.
- `python tools/lint_kotlin.py` passed after the changes.
- `git diff --check` equivalent whitespace/conflict-marker checks are included in the packaging validation.

## Validation not available here

This execution environment has no Android SDK and no Gradle installation or project Gradle wrapper. Therefore a Gradle compile, unit-test run, Android lint, APK assembly, and device test could not be executed here. The earlier Termux JVM abort (`ProtoLogNative`, exit 134) is an environment/runtime crash, not evidence that these tests passed or failed. Run the project CI after importing this ZIP.
