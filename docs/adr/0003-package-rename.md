# 0003 — Package renamed to com.bellows.kestrel

Date: 2026-12-09

## Status

Accepted

## Context

Kestrel was originally written under the personal package `com.darksh3ep.kestrel`. The project now lives under the **bellows-studio** GitHub organization, and the package identity should match the publishing organization. The package name is the permanent Android `applicationId` and the JNI symbol namespace, so changing it later only gets harder.

## Decision

Rename the application package to `com.bellows.kestrel`:

- `app/build.gradle`: `namespace` and `applicationId`
- `app/src/main/java/com/bellows/kestrel/` replaces `com/darksh3ep/kestrel/` (all `package` statements)
- `native-build/src/kestrel_jni.cpp`: JNI exports become `Java_com_bellows_kestrel_LlamaBridge_*` (all 14 symbols; CMake target and `.so` names unchanged)
- `app/proguard-rules.pro` keep rule, and the symbol-count smoke check in `.github/workflows/build-native.yml` follow the new namespace

## Consequences

- Existing installs of `com.darksh3ep.kestrel` will not receive this as an update — it is a new app on the device (fresh data dir; chats and imported model paths do not carry over).
- JNI glue is renamed in lockstep with the Kotlin package; no behavior changes.
