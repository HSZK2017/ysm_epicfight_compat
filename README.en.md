# YSM Epic Fight Compat

English · [简体中文](README.md)

Use **Yes Steve Model (YSM) character models with Epic Fight combat animations** on Minecraft 1.20.1 / Forge.

- **Combat mode:** this mod converts the selected YSM model so Epic Fight can drive attacks, movement, and other combat animations.
- **Outside combat:** YSM keeps its own rendering and animation system.
- **Multiplayer:** the selected model ID is synchronized. When the server also runs this mod, model packages a client is missing, or holds in a different version, are downloaded from the server automatically.

The supported YSM families are the official 2.6.5 release, OpenYSM, and ModernYSM. The official 2.6.5 release is obfuscated. Changes to a YSM fork or Epic Fight may require updated compatibility hooks.

### What's new in 1.10.3

- In multiplayer, YSM model packages a client lacks, or holds in a different version, are downloaded from the server automatically; copying the server's `config` folders by hand is no longer needed, and your own YSM model folder is never modified.
- Fixed being kicked from servers without this mod because Epic Fight flagged the locally generated wheel templates as an animation mismatch.
- Models that cannot be obtained are named in the log with the reason; startup now warns about untested environments such as Android launchers and GL translation layers.

### What's new in 1.10.2

- Weapons follow the selected YSM model's hands, including custom Epic Fight addon meshes and their attached bones.
- Fixed wheel animations that lost their pose or flattened the model; model-part and expression choices remain visible in combat mode.

### What's new in 1.10.1

- Secondary motion is isolated by entity and world, so instances of the same model do not inherit each other's motion state.
- Resource reload and cache validation are better covered by automated tests; CI checks the build and release artifact.

### What's new in 1.10.0

- Afterimages now preserve the model part visibility evaluated when they are created, rather than showing every conditional form.
- Better coupling between skirt panels and consistent joint binding along articulated tails reduce panel separation and detached tail sections during large movements.
- Hair pieces with substantial geometric contact across the head remain fixed to it. The rule does not depend on names such as `BaseHair`.
- When this bridge is installed, YSM's obsolete startup incompatibility warning for Epic Fight is suppressed. Other warnings remain visible.

Epic Fight's strong forward lean and long strides can still cause local skirt and leg intersections. See the [changelog](CHANGELOG.md) for details.

## Guide

| Goal | Start here |
|---|---|
| Install and use the mod | [Installation and use](#installation-and-use) |
| Review this release | [What's new in 1.10.3](#whats-new-in-1103) → [Changelog](CHANGELOG.md) |
| Adjust performance or appearance | [Common settings](#common-settings) |
| Diagnose missing models, clipping, or shaders | [Known issues and limits](#known-issues-and-limits) |
| Build the project | [Build and test](#build-and-test) |
| Understand or change the code | [How it works](#how-it-works) → [Developer entry points](#developer-entry-points) |
| Look up class responsibilities and validation notes | [Technical reference](docs/technical-reference.en.md) |
| Plan extensions and module boundaries | [Architecture guide](docs/ARCHITECTURE.en.md) |
| Hand over runtime and build dependencies | [Dependency handoff](docs/DEPENDENCIES.en.md) |

## Installation and use

### Requirements

| Component | Requirement or tested baseline |
|---|---|
| Minecraft | 1.20.1 |
| Forge | Built against 47.4.16; mod metadata permits 47.x |
| Epic Fight | 20.14.17 baseline; declared range `>=20.14.17, <20.15` |
| Yes Steve Model | Official 2.6.5 baseline; declared range `>=2.6, <2.7`; OpenYSM and ModernYSM forks are also supported |
| Maid integration (optional) | Touhou Little Maid 1.5+, EpicFight_TouhouLittleMaid (`ef_tlm`) 1.1+, and Epic Fight Avalon 20.12.6.4 |

The declared ranges permit loading; they do not mean every release in those ranges has been tested. Changes to YSM event signatures or obfuscated names can break compatibility.

### Getting started

1. Install Forge, Epic Fight, one supported YSM distribution, and this mod's `-all.jar` in the same game instance. Maid integration also needs the three optional mods listed above.
2. Import a model with YSM and select it in YSM's model selection screen.
3. Enter Epic Fight combat mode and check that the character retains the YSM appearance while using combat animations.
4. Leave combat mode and check that YSM's usual rendering and animations return.

You do not need to export Epic Fight meshes manually. A model is converted in the background on first use and then loaded from a verified cache. During first conversion, the Epic Fight default player mesh may appear briefly; a missing texture may also appear briefly while textures are uploaded.

### Multiplayer and maid integration

- Install this mod on dedicated servers so they can read and broadcast players' model selections.
- **Automatic model download:** when a client lacks a model someone is wearing, or holds a version whose file contents differ from the server's, it downloads the server's package and converts it once it arrives; no rejoin or manual copying is needed. Both server and client need a build with this feature; with an older build on either side nothing is downloaded, but model selections still sync.
  - Downloads are stored in `config/ysm_epicfight_compat/server_models/<server id>/` and **never written into** the client's own `config/yes_steve_model`. They stand in for a local model of the same ID only while connected to that server.
  - Models in the server's `auth` folder are not sent by default (see `shareAuthModels` below).
  - When a model cannot be fetched (server without this mod or with an older build, auth model, over a size limit), the client log states the reason once per model; copying the model from the server's `config/yes_steve_model` still works.
- On a server without this mod, the client now leaves its locally generated wheel templates out of the animation registry it reports to Epic Fight, so it is no longer kicked with `animation_unsync`.
- Maid integration handles **YSM models used by maids**. The `ef_tlm` mod handles Touhou Little Maid's own GEO model packages.

## Common settings

Client configuration: `config/ysm_epicfight_compat-client.toml`.

| Option | Default | Purpose |
|---|---|---|
| `enableGpuRender` | `true` | Enables this mod's GPU skinning for OpenYSM and official YSM. ModernYSM uses its own linked GPU settings |
| `lazyModelCacheSize` | `64` | Models kept in memory, range 8–512. Lower values use less resident memory but may require resources to be restored when switching models |
| `scriptAsyncEval` | `true` | Evaluates animation scripts for nonlocal players in the background |
| `disableExtraPlayerInBattleMode` | `true` | Hides YSM's extra player preview in combat mode to avoid duplicate rendering |
| `enableSecondaryMotion` | `true` | Enables secondary motion for hair, tails, skirts, and similar parts |
| `secondaryMotionGravityAcceleration` | `24.0` | Downward acceleration for the active pendulum based secondary motion |
| `downloadServerModels` | `true` | Download missing or differing model packages from servers running this mod |
| `extraWeaponLayerClasses` | Weapons of Miracles' held-item layer | Additional Epic Fight weapon layer classes (fully qualified; a superclass covers its subclasses) that should follow the YSM model's hands. Layers registered for the vanilla held-item layer and subclasses of EF's held-item layer are detected without being listed |
| `maxDownloadedModelSizeMiB` | `128` | Largest model package this client accepts, in MiB |

Server-side configuration (dedicated server or LAN host): `config/ysm_epicfight_compat-common.toml`, section `[modelTransfer]`.

| Option | Default | Purpose |
|---|---|---|
| `enabled` | `true` | Send model packages to clients that lack them or hold a different version |
| `shareAuthModels` | `false` | Also send models from the `auth` folder. YSM ships these only to authorized players, encrypted; this sends the files as they are, so only enable it if you may distribute them |
| `maxModelSizeMiB` | `64` | Largest model package sent, in MiB |
| `kibPerTickPerPlayer` | `128` | Upload per receiving player per tick, in KiB (about 2.5 MiB/s) |
| `maxConcurrentTransfers` | `3` | Packages held in memory for sending at once; further downloads queue |

On ModernYSM, this mod's GPU path follows ModernYSM's `UseGpuRenderer` / `UseCompatibilityRenderer` options. This mod's `enableGpuRender` does not control that fork, and no duplicate checkbox is added.

The unused particle-cloth settings `secondaryMotionGravity`, `secondaryMotionMaxParticles`, `secondaryMotionIterations`, and `secondaryMotionBodyRadius` have been removed. Hair, tails, and skirts use the active bone-chain solver; see `config/YSMCompatConfig.java` for its settings.

If a part of a particular model is still treated as swinging when it should remain fixed, create `config/ysm_epicfight_compat/physics_overrides/<model ID>.json`, for example:

```json
{ "rigid": ["SomeBone"], "limitDeg": { "Tail5": 8 } }
```

`rigid` makes the named bone follow its original joint exactly; `limitDeg` caps a named bone's swing angle. If the model ID contains `/`, use the same nested directory structure. The automatic head contact rule needs no override, but geometric detection cannot cover every model.

## Known issues and limits

| Symptom or situation | Explanation or what to check |
|---|---|
| Default player mesh appears briefly on first use | Background conversion has not finished; later uses prefer the cache |
| Other players' models are missing in multiplayer | Check that the server has this mod; the client log names each missing model ID and why it could not be downloaded |
| Kicked on join for an animation registry mismatch (`animation_unsync`) | This mod's generated wheel templates no longer take part in that check, with or without the mod on the server; if it still happens, the animations listed in the log come from another mod |
| Duplicate rendering or broken part selection after a dependency update | Check the YSM fork and Mixin target signatures; a missing optional method hook may produce no log message |
| GPU rendering is unavailable | The mod selects an available fallback. Direct GPU needs desktop GL 4.3+ / GLES 3.1+; this mod's CPU path needs GL 3.3+ / GLES 3.0+ |
| Iris / Oculus shader packs | Direct GPU / CPU drawing yields to a shader compatible path. The optimized Iris path is enabled by default; use `-Dysm_ef_compat.disable_iris_compute_path=true` to fall back if it misbehaves |
| Skirt intersects legs during Epic Fight sprinting | Panel coupling is improved, but some models were built with legs together and have too little space for Epic Fight's forward lean and long strides. Local clipping may remain; adjust the skirt geometry or Epic Fight leg poses |
| Hair on top of the head or tail sections detach | Version 1.10.0 adds geometric head contact and consistent joint binding along tails. A remaining model specific issue can be constrained with `physics_overrides` |
| Old YSM / Epic Fight compatibility warning appears | This mod intercepts only that Epic Fight warning in supported YSM builds; other YSM loading warnings are retained |
| WebP / AVIF textures do not appear | Decoding depends on YSM's reflective support. If unavailable, the texture is skipped with a warning. PNG and JPEG are supported; BMP is not |
| A very large model package is rejected | Source files default to 512 MiB; the decompressed payload is bounded by the setting, the JVM heap and the source (local packages: min(512 MiB, heap/4); downloaded packages: additionally min(256 MiB, 32 × compressed size)); see the technical reference for overrides |

The Android ES path still needs testing on a device. The optimized Iris path has been tested on one machine, one shader pack, and nine models; models above the 1,000 joint capacity and outline / GUI rendering paths have not been covered.

For diagnostic logs, add `-Dysm_ef_compat.diag=true` to the JVM arguments. The [technical reference](docs/technical-reference.en.md) lists other debug switches, cache rules, conditional variant limits, and skirt validation notes.

## Build and test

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

### Windows commands

Run from the project root:

```powershell
.\gradlew.bat clean build
.\scripts\verify-release.ps1
```

`build` includes the regression suite. The second command checks the release JAR's version, mod metadata, Mixin files, converter fingerprint, and bundled zstd-jni. GitHub Actions runs the same checks on every push and pull request, saves the verified JAR, and retains test reports on failure. To rerun tests alone, use `.\gradlew.bat test`.

Diagnostic and corpus-measurement cases are tagged `@Tag("probe")` and are **not part of the default `test`** (they need private model corpora and write measurement tables); run them explicitly with `.\gradlew.bat testProbes`. `.\scripts\summarize-tests.ps1` fails when the regression run skips more than 25% of its tests (`-MaxSkipRatio` changes that); pass `-TaskName testProbes` to summarize the probe run.

The release artifact is `build/libs/YSM_EpicFight_Compat-1.20.1-1.10.3-all.jar`, which includes zstd-jni. Its name changes when the project version changes. See the [dependency handoff](docs/DEPENDENCIES.en.md) for upstream sources and checksums of local build JARs.

To run the optional end to end `.ysm` decryption test with a real model:

```powershell
.\gradlew.bat test "-Dysmef.golden.ysm=C:\path\to\model.ysm"
```

For tests using a game installation, set `-Dysmef.golden.ysm_config_root=C:\path\to\config\yes_steve_model`. Corpus sweeps use the `YSMEF_YSM_CORPUS_ROOT` environment variable to locate `.ysm` packages. Those tests skip when their inputs are not configured.

Third-party model artwork is for local testing only. The `ysm-model-repo` corpus, models under the game's `custom`/`built` directories, the local `run/tlm_custom_pack`, and converted mesh or bone fixtures derived from them are not covered by this project's MIT license. Do not commit these files or extracts. Some regression tests read their existing relative paths from the Git-ignored `.local-test-fixtures/` directory (for example, `golden/maid/models/main.json` and `cloth/taisho_mesh.json`). Only tests requiring missing files are skipped. Set `-Dysmef.localModelFixtures=C:\path\to\private-fixtures` to use a different private directory. CI runs without private model assets.

When updating OpenYSM or ModernYSM, check Mixin target method signatures against the corresponding source:

```powershell
.\gradlew.bat test "-Dysmef.fork=open" "-Dysmef.fork.source=C:\path\to\OpenYSM" --tests com.ysmef.compat.contract.MixinTargetSignatureTest
.\gradlew.bat test "-Dysmef.fork=modern" "-Dysmef.fork.source=C:\path\to\ModernYSM" --tests com.ysmef.compat.contract.MixinTargetSignatureTest
```

Unit tests run without launching Minecraft and cover parsing, Molang evaluation, hashes, path validation, and more. Visual rendering still needs in-game testing. See the [testing matrix](docs/TESTING.en.md) for in-game acceptance steps and the [technical reference](docs/technical-reference.en.md) for test categories.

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

## More information

- [Architecture guide and extension constraints](docs/ARCHITECTURE.en.md)
- [Technical reference: classes, Mixins, performance, debug switches, and limits](docs/technical-reference.en.md)
- [Changelog](CHANGELOG.md) (Chinese and English)
- [MIT license](LICENSE)
