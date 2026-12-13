# Configuration and troubleshooting

[Home](../README.en.md) · [简体中文](USAGE.md)

## Multiplayer and maid integration

- For model selection sync, install this mod on the dedicated server and the clients.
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
| `modelCacheMiB` | `512` | Estimated memory budget for resident models, in addition to the model count |
| `texturePipelineMiB` | `256` | Memory budget for decoding and staging textures before upload |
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
| Kicked with `animation_unsync` | Check the animation identifiers in the log. This mod filters its own generated wheel templates. Compare the client and server mod versions and report any remaining generated entries. |
| Duplicate rendering or broken part selection after a dependency update | Check the YSM fork and Mixin target signatures; a missing optional method hook may produce no log message |
| GPU rendering is unavailable | The mod selects an available fallback. Direct GPU needs desktop GL 4.3+ / GLES 3.1+; this mod's CPU path needs GL 3.3+ / GLES 3.0+ |
| Iris / Oculus shader packs | Direct GPU / CPU drawing yields to a shader compatible path. The optimized Iris path is enabled by default; use `-Dysm_ef_compat.disable_iris_compute_path=true` to fall back if it misbehaves |
| Skirt intersects legs when sprinting or falling | Bindings are rigid by default. For [local paint and connected skirts](SKINNING.md), match the profile to the model revision and check the `[skin]` and `[cloth]` logs. Physics overrides only adjust motion. |
| Hair on top of the head or tail sections detach | Version 1.10.0 adds geometric head contact and consistent joint binding along tails. A remaining model specific issue can be constrained with `physics_overrides` |
| Old YSM / Epic Fight compatibility warning appears | This mod intercepts only that Epic Fight warning in supported YSM builds; other YSM loading warnings are retained |
| Persistent black and magenta skin | Check `latest.log` for `failed to decode`, `failed to upload` or `Failed to load texture`. rc.6 bundles WebP and AVIF readers and supports BMP. See [troubleshooting](releases/1.11.0-rc.6.md#english) |
| A very large model package is rejected | Source files default to 512 MiB; the decompressed payload is bounded by the setting, the JVM heap and the source (local packages: min(512 MiB, heap/4); downloaded packages: additionally min(256 MiB, 32 × compressed size)); see the technical reference for overrides |

The Android ES path still needs testing on a device. The optimized Iris path has been tested on one machine, one shader pack, and nine models; models above the 1,000 joint capacity and outline / GUI rendering paths have not been covered.

For diagnostic logs, add `-Dysm_ef_compat.diag=true` to the JVM arguments. The [technical reference](technical-reference.en.md) lists other debug switches, cache rules, conditional variant limits, and skirt validation notes.
