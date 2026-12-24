# ATerminal

[![Build Release APK](https://github.com/kucingmore4-debug/ATerminal/actions/workflows/release.yml/badge.svg)](https://github.com/kucingmore4-debug/ATerminal/actions/workflows/release.yml)

Source: https://github.com/kucingmore4-debug/ATerminal

ATerminal is an Android terminal app (package `lauz.dev`, arm64-v8a,
minSdk 24, targetSdk 34) that runs Ubuntu under proot — no root needed.
It downloads an Ubuntu Base rootfs on first launch, verifies its SHA256,
and extracts it to `filesDir/rootfs/Ubuntu/filesystem`.

## Features

- Multiple proot terminal sessions with a session drawer, extra keys
  (ESC/TAB/CTRL/ALT/arrows, with key repeat), pinch-to-zoom font size,
  clipboard copy/paste, and a foreground service so sessions survive
  backgrounding.
- Ubuntu version picker (22.04 LTS through the newest snapshot) with a
  staged, safe version switch: the old rootfs is only removed after the
  new one is fully installed.
- Coding Agents: OpenCode, Claude, Codex, Kiro CLI, GitHub Copilot,
  Antigravity, and custom agents. Agents are installed inside Ubuntu
  with their official installers (not bundled in the APK), signed in
  through a terminal session, and chatted with over the Agent Client
  Protocol (ACP, JSON-RPC on the agent process stdio): streaming
  replies and thoughts, tool-call and diff cards, permission sheets,
  plans, slash commands, mode/model/effort pickers, attachments,
  workspace folders, session browse/fork/delete, custom OpenCode
  providers, and a context-usage bar.
- Toolchain card in Settings: installs the HomuHomu833
  `android-ndk-custom` and `cmake-custom` aarch64 builds into
  `/opt/toolchain` inside the rootfs.
- The rootfs is exposed to the Android Files app through a
  DocumentsProvider (`lauz.dev.documents`): copy, paste, delete,
  rename, move, create, and search, with guest symlinks resolved inside
  the rootfs.

## Project structure

```
settings.gradle.kts          modules: :app, :terminal-view, :terminal-emulator
build.gradle.kts             root plugin aliases
gradle/libs.versions.toml    version catalog (AGP, Kotlin, coroutines, JUnit)
app/
  build.gradle.kts           namespace/applicationId lauz.dev, signing, SDK levels
  src/main/AndroidManifest.xml
  src/main/kotlin/lauz/dev/
    core/json/               dependency-free JSON parser/writer
    core/markdown/           dependency-free Markdown parser
    data/acp/                ACP client and agent catalog/install scripts
    data/rootfs/             rootfs install, proot launcher, DocumentsProvider
    data/toolchain/          NDK/CMake toolchain download and install
    service/                 foreground TerminalService
    ui/                      MainActivity plus one file per screen/section
    ui/agents/               agent list, chat, composer, sheets, providers
    ui/common/               shared widgets (bottom sheet)
  src/main/res/              layouts, drawables, values
  src/main/jniLibs/arm64-v8a/  libproot.so, libloader.so
  src/test/kotlin/           JVM unit tests (JSON, Markdown, catalog, icons, providers)
terminal-view/               vendored Termux terminal-view (Java)
terminal-emulator/           vendored Termux terminal-emulator (Java, JNI PTY)
```

The app code is Kotlin. The two `terminal-*` modules are vendored
Termux libraries and remain Java; they are kept as-is so upstream fixes
stay easy to merge. Screen/section logic lives in small files as
extension functions on `MainActivity` / `AgentsController`, which hold
only shared state and lifecycle.

## Building

Requirements: JDK 17 and the Android SDK (platform 36, build-tools
36.0.0, NDK 29.0.14206865). Point Gradle at your SDK with a
`local.properties` file in the project root (not committed):

```properties
sdk.dir=/path/to/android-sdk
```

Then build the release APK:

```sh
./gradlew assembleRelease
```

The release APK is written to
`app/build/outputs/apk/release/app-release.apk`.

Packaging invariant: for targetSdk 30+, `resources.arsc` must be stored
uncompressed and 4-byte aligned, or Android rejects the install with
error -124. Never rebuild the whole APK with a generic zip writer —
that recompresses `resources.arsc`. The Gradle release build and the
GitHub Actions workflow verify the signature and alignment with
`apksigner` and `zipalign -c -p 4`.

### Signing

Release signing reads `keystore.properties` in the project root (not
committed, never put it in a source archive):

```properties
storeFile=release.keystore
storePassword=<keystore password>
keyAlias=<key alias>
keyPassword=<key password>
```

Create a release keystore once:

```sh
keytool -genkeypair -v -storetype JKS \
  -keystore release.keystore \
  -alias aterminal \
  -keyalg RSA -keysize 2048 -validity 10000
```

`storeFile` is resolved relative to the project root. Keep the keystore
and its passwords out of version control; updates must be signed with
the same key or Android will refuse to install them over an existing
install (and uninstalling deletes the rootfs).

### GitHub Actions

`.github/workflows/release.yml` builds the release APK only
(`./gradlew assembleRelease`) on pushes to `main` and on manual
`workflow_dispatch`. It verifies the APK signature/alignment and uploads
the APK as the `ATerminal-release-apk` artifact.

For speed, the workflow caches the Gradle wrapper/dependencies/build
cache via `gradle/actions/setup-gradle`, uses a 4 GB Gradle heap with 4
workers, and builds only the `arm64-v8a` native ABI. Release lint-vital
is disabled (`checkReleaseBuilds = false`) so it does not run on every
APK build; run `./gradlew lint` separately when needed.

Add these repository secrets (Settings → Secrets and variables →
Actions) so the workflow can sign the APK:

- `KEYSTORE_BASE64` — `base64 -w0 release.keystore`
- `KEYSTORE_PASSWORD` — keystore/store password
- `KEY_ALIAS` — key alias (for example `aterminal`)
- `KEY_PASSWORD` — key password

## Notes

- Only `arm64-v8a` is supported; the bundled proot and the Ubuntu
  rootfs are arm64.
- `libtermux.so` (the PTY JNI library) is built from
  `terminal-emulator/src/main/jni` by the NDK build in that module.
- Agent install/login scripts run inside the rootfs and use each
  agent's official installer; nothing agent-specific is bundled.
