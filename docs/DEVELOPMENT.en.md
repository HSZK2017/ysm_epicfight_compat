# Developer guide

[Home](../README.en.md) · [简体中文](DEVELOPMENT.md)

## Build and test

GEO shares geometry, joint binding, Molang and selected rendering utilities with this mod. Run `.\gradlew.bat -p model-core build` to test the Java library and verify the exported source archive against its [versioned checksum](../model-core/versions). The [core](../model-core/README.md) uses independent `model-core/vX.Y.Z` tags. From the GEO checkout, run `.\scripts\Sync-ModelCore.ps1 -MainProject <path-to-this-checkout> -CheckOnly` to compare bundles. Omit `-CheckOnly` to upgrade the pin and run GEO tests.

### Prerequisites

The project uses a **Java 17 toolchain**. Point `JAVA_HOME` to a JDK 17 installation. Gradle selects the toolchain from that environment variable, so no machine-specific path needs to be edited in the repository.

The build reads these local compile dependencies from `libs/`. They are needed to compile from source even when maid integration is not used:

```text
libs/
├── ysm-2.6.5.jar
├── touhoulittlemaid-1.5.3.jar
└── ef_tlm-1.1.1.jar
```

Gradle obtains Epic Fight and zstd-jni. Maid integration remains optional at runtime.

### Windows with PowerShell 7

Run these commands from the repository root. Save any local audit evidence before running `clean`.

```powershell
.\gradlew.bat clean build
.\scripts\summarize-tests.ps1
.\gradlew.bat -I scripts/audit/controls.init.gradle verifyRepairControls
.\scripts\verify-release.ps1
```

The player artifact in `build/libs/` ends in `-all.jar` and includes zstd-jni. Gradle uses `mod_version` from [gradle.properties](../gradle.properties) for the filename and the packaged mod metadata. See [dependencies](DEPENDENCIES.en.md) for upstream files and hashes.

The default test suite includes diagnostic assertions. Use `testProbes` to run that subset separately. Missing private assets cause explicit skips. Keep third-party models and converted fixtures outside Git. See [testing](TESTING.en.md) for fixture paths, fork source and JAR contracts, and in-game checks. The [release checklist](RELEASING.md) covers the additional requirements before publishing.

## How it works

The code has two main stages: **model preparation** and **per frame rendering**. Decryption, conversion, and cache restoration happen during preparation; rendering uses the prepared mesh and current animation pose.

### 1. Prepare a YSM model for Epic Fight

```text
Selected player model ID
    ↓ YSMModelAccess / YSMMeshSelector: selection and mesh lookup
YSMMeshLibrary: existing mesh, valid cache, or background conversion?
    ↓ When conversion is needed
YsmModelPackage: load a directory package or binary .ysm package
    ├─ Directory → YSMGeoModel.parse
    └─ .ysm → YsmFileCrypto → YsmBinaryReader → YSMGeoModel.fromBinary
    ↓
EFMeshJsonWriter: generate Epic Fight mesh JSON and runtime JSON
    ↓
Mesh registration + TextureStore + ManifestStore cache manifest
    ↓
Ready to render; runtime bones and animation scripts precompile in the background
```

The **mesh JSON** holds vertices, texture coordinates, and joint bindings. The **runtime JSON** holds the bone hierarchy, bind matrices, and scripted animations. Cached files are checked against a fingerprint and file hashes; a damaged model is converted again independently.

### 2. Apply the current pose each frame

```text
Player rendering entry point → select the converted YSMMesh
    ↓
Epic Fight supplies the joint pose
    ↓
YSMRuntimeBridge applies part visibility and secondary motion
    ↓
Choose a rendering path based on shaders, hardware, and configuration
    ├─ Direct GPU skinning
    ├─ Iris / Oculus shader compatible compute path
    └─ Epic Fight compute, this mod's CPU path, or Epic Fight drawPosed fallback
```

These are conditional paths, not steps all executed every frame. Epic Fight drives combat animations. Part visibility also includes persistent animation wheel toggles before secondary motion is applied. Outside combat, YSM remains responsible for rendering.

## Developer entry points

Java source package root: `src/main/java/com/ysmef/compat/`.

| Area | Package / key classes | Responsibility |
|---|---|---|
| Model packages, decryption, parsing | `ysm/`: `YsmModelPackage`, `YsmFileCrypto`, `YsmBinaryReader` | Read directory or binary packages into common model data |
| Geometry, joint mapping, conversion output | `ysm/YSMGeoModel`, `model/YSMJointMapper`, `model/library/EFMeshJsonWriter` | Convert YSM geometry into Epic Fight meshes and runtime data |
| Loading, caching, textures, cleanup | `model/library/`: `YSMMeshLibrary`, `ManifestStore`; `model/`: `TextureStore` | Prepare models on demand and manage resource lifetimes |
| Visibility, scripts, secondary motion | `model/runtime/`: `YSMRuntimeBridge`, `YSMPlayerAnimator`, `YsmMeshSecondaryMotion` | Apply runtime results to model parts |
| Model selection and rendering takeover | `access/`: `YSMModelAccess`; `renderer/`: `YSMMeshSelector`, `YSMPlayerRenderer` | Decide which model is drawn and by which renderer |
| GPU, CPU, and shader paths | `gpu/`, `cpu/` | Skin and draw through the available path |
| YSM fork identification | `ysm/YsmFork`, `gpu/YsmGpuRenderEnable` | Identify the fork and determine who owns the GPU toggle |
| Multiplayer synchronization | `network/` | Read and broadcast model selections |
| Rendering conflicts and event signatures | `mixin/`, `event/` | Connect YSM, Epic Fight, and game rendering events |
| Configuration | `config/YSMCompatConfig` | Define options, defaults, and allowed ranges |

Suggested reading order: `YSMMeshSelector` → `YSMMeshLibrary` → `YsmModelPackage` → `EFMeshJsonWriter` → `YSMRuntimeBridge` → the relevant rendering path.

When changing conversion output, also check the generator fingerprint rule in `build.gradle`. It hashes Java sources under `model/` and `ysm/`; related changes outside those two directories do not automatically affect the cache fingerprint.
