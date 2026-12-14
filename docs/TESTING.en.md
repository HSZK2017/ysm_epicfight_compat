# Testing and In-Game Acceptance

English · [简体中文](TESTING.md)

## Model sync after respawn

In a disposable single-player save, join as model A and wait for the model handshake. While the death screen is open, have the server change the selection to B. Confirm that the server capability and published snapshot identify B and the client still holds A. If the client already received B before respawn, the missed-update case has not been exercised. Respawn, enter battle mode and verify the selection and rendered texture without selecting B again. Repeat with a disabled selection. See the [in-game results](releases/1.11.0-rc.3.md).

## Limits of the automated tests

After `./gradlew.bat clean build`, `./scripts/summarize-tests.ps1` lists the number of tests actually executed and the skip count for each test class, and fails when more than 25% of the run was skipped (`-MaxSkipRatio` changes that). CI also shows these numbers in the build summary. Without local models, a game installation, or fork sources, the related cases are skipped conditionally; do not add third-party models to the repository just to reduce the skip count.

The default `test` includes diagnostic and corpus-measurement cases. `@Tag("probe")` only selects the focused `./gradlew.bat testProbes` subset (summarize it with `summarize-tests.ps1 -TaskName testProbes`); it does not exclude correctness assertions from the normal gate. Missing private fixtures are reported as skips, which do not establish acceptance of that feature. The summary script also fails on test failures and executor errors.

Cache regression tests use temporary meshes, runtime files, and texture bytes, and cover manifest generation, per-entry validation, same-length corruption, missing files, and cleanup of stale files. Deferred release tests cover release when due, requeueing, and immediate release on reload. `PivotRuleCorpusSweepTest`, `NeckRuleCorpusSweepTest`, and `ShoeLegStaticAuditTest` are measurement tools for a private sample library; the candidate rule differences in their reports are not predefined pass thresholds. Geometric invariants are verified by separate assertion tests.

When updating OpenYSM or ModernYSM, supply both source trees and both JARs as described in [release checks](#architecture-release-checks). Target checks for the official YSM JAR run in the default build; `everyConfiguredMixinIsCoveredBySomeContract` asserts that every mixin named in the two mixin configurations is covered by at least one check (official JAR, fork source/jar, or a class-literal target verified at compile time), so a new fork mixin that is not classified fails instead of being filtered out silently.

## In-game acceptance matrix

The items below depend on actual rendering, external mods, or private models. After every change to rendering, the model cache, animation, or physics state, run at least the rows affected by the change. Record the game version, YSM fork, Epic Fight version, mod version, and results; keep screenshots, recordings, and model packages on your own machine.

| Scenario | Steps | Expected result |
|---|---|---|
| First conversion and cache restoration | Select a model and enter combat mode for the first time; restart the game and enter it again | After conversion, mesh, textures, and animations are consistent; after the restart the model restores from the cache |
| Resource reload and eviction | With `lazyModelCacheSize=8`, load more than 8 models in turn, switch back to the first, and press `F3+T` | Evicted models reload; no lasting missing textures, vanishing meshes, or duplicate rendering |
| Afterimages of conditional forms | Trigger the dodge teleport with the Yamato from Nightfall or DevilMineCraft; choose a model with several conditional forms | The afterimage shows only the forms actually visible when it was created, not every form layered together |
| Weapon placement on small and large models | Use a small and a large YSM model in turn, switching between ordinary EF weapons and weapons from Nightfall, WeaponsOfMiracles, DevilMineCraft, epicmoonmod, and AnnoyingVillagers | Main-hand and off-hand items follow each model's palms; weapons with sheath or separate blade bones keep their overall position |
| Skirt during wide-stride running | With `wine_fox/01_taisho_maid` in EF combat mode, keep running, turn, and stop | Skirt panels stay roughly together; brief local clipping is acceptable, but the skirt should not keep splaying into strips or detach from the body |
| Continuous tails | With a model that has a segmented tail, run, stop suddenly, and turn | The tail stays continuous from tip to root; the tip never moves on its own |
| Entity and world isolation | Give two entities the same model, then switch saves or worlds and respawn an entity with the same UUID | Each entity simulates independently; the new world does not inherit the old world's swing state |
| Joining a server without this mod | On the client, first use several wheel animations in combat mode (generating `pub_*` templates), then join a dedicated server without this mod | No longer kicked with `animation_unsync` |
| Automatic model download | Both server and client have this mod; the client lacks a model, or holds a same-named model with different contents, and another player wearing it enters combat mode | The client log shows `downloading` / `received model`; the server's version is displayed afterwards; the client's `config/yes_steve_model` is unchanged; after disconnecting, singleplayer goes back to the local model |
| Models that cannot be downloaded | Have a player wear a model from the server's `auth` folder (`shareAuthModels=false`), or use a server without this mod | The client log states the reason once per missing model; the remote player falls back to the EF default model |
| YSM forks and warnings | Start with official YSM, OpenYSM, and ModernYSM in turn and enter combat mode | Rendering and input work on the compatible fork; the old YSM×EF compatibility warning no longer appears, while other warnings remain visible |

Model assets are for local acceptance only. The repository and CI do not store `.ysm` files, model textures, conversion output, or samples extracted from these assets.

## Architecture release checks

Run `./gradlew.bat clean build` for the full regression suite. Run `scripts/verify-compatibility.ps1` with `-OpenSource`, `-ModernSource`, `-OpenJar` and `-ModernJar` (or the corresponding `YSM_OPEN_SOURCE`, `YSM_MODERN_SOURCE`, `YSM_OPEN_JAR`, `YSM_MODERN_JAR` environment variables). All four inputs are required. Its separate `testForkContracts` task preserves regression reports; skipped required source/JAR checks fail. `build/compatibility-results` binds the Mixin/build inputs, the external Java source trees, both fork JARs, contract XML files and the packaged release hash. Keep these paths available for strict verification. Follow with `scripts/verify-release.ps1 -RequireForkContracts`; stale evidence fails verification.

`./gradlew.bat runClient '-Pysmef.smoke=true'` adds only the `src/smoke` harness, uses an isolated `build/architecture-smoke` game directory, loads no world or optional maid compatibility mods, checks the actual Forge/Mixin renderer dispatch scope and material-pass accessor, writes `architecture-smoke-result.json` only after at least 20 frames and five stable frames on the title or accessibility screen with no loading overlay, then exits. Require `passed: true` in the result file. For a fresh-install check, use `-Pysmef.smoke.directory=build/architecture-smoke-cold` with a previously unused directory; the harness also checks generated-pack metadata. Release verification rejects smoke classes in the artifact. This startup smoke does not replace the model/shader/camera visual matrix above.


A local repair audit supplies `YSMEF_YSM_CORPUS_ROOT`, `YSMEF_YSM_CONFIG_ROOT`, `-Dysmef.localModelFixtures=<private fixtures>` and `-Dysmef.golden.ysm=<binary v3 package>`. Legacy JSON containers are covered separately. A skipped fixture or missing historical installation log is not acceptance evidence.

Collision probes verify mesh geometry at query time separately from the published post-response geometry. Contact intentionally moves a queried point. The no-response control must coincide; the contact arm checks both instants against independent mesh transforms. Assertions still run every frame; only duplicate logs and retained history are bounded.

### Runtime effects and negative controls

With JDK 17, run `./gradlew.bat -I scripts/audit/controls.init.gradle verifyRepairControls`. The 31 controls run first. Isolated class loaders then break one implementation at a time. Only an assertion failure in the specified test counts as a detection. The audit leaves the compiled classes and the full suite's XML intact.

Test both the generated resource pack and dynamic uploads with the same bytes. Check alpha, RGB order, filename aliases, an intentionally truncated image and recovery after replacing it. Exercise same-name skins in separate folders, case differences and the declared default across reloads. Replace a valid image with a broken one and then a different valid image. Verify the stale pack file disappears on publication and compare recovered GPU pixels with the new source.

For the EKU checks, keep the same deployed JAR, manifest, mesh and log. Load `custom/EKU(1.0.ysm` and Wine Fox in battle mode long enough to capture the segment dump. The probe checks the fixture hash and segment identities against 1.10.3. `L` measures the bind pivot to the centroid. `posedL` uses the posed hinge. A separate test compares reported motion with the distance between the parent-carried and final drawn centres.

For a startup failure control, omit `pack.mcmeta` from a copy of the probe in a separate game directory. With effect checks enabled, `LoadingErrorScreen` must fail both reports and exit with a nonzero status. Repeat with the intact probe.

The fabric controls disable projected edge crossings, layer projection and publication to the renderer in separate runs. In a single-player copy, record the solved skirt, the bilinear targets and the final overlay positions for the same pose. Test inter-layer triangle crossings independently using the mesh indices. Record movements, sample counts, shared displacement error, edge strain and excluded parts. A change from the bilinear target alone does not establish separation.

For development, copy the real OpenYSM JAR to `build/smoke-dependencies/ysm-smoke-open.jar` and run `./gradlew.bat runClient '-Pysmef.smoke=true' '-Pysmef.smoke.effects=true' '-Pysmef.smoke.ysmVersion=open'`. Compilation uses official YSM and the selected fork replaces it at runtime. Production mappings need a separate check.

1. Build the standalone harness with `./gradlew.bat reobfEffectProbeJar '-Pysmef.smoke=true'`. Use a fresh Forge game directory for each fork. Install only `build/libs/effect-probe.jar`, the verified `*-all.jar`, Epic Fight, Architectury and one YSM JAR.
2. Set JVM flags `-Dysmef.smoke.effects=true` and `-Dysmef.smoke.expectedFork=OPEN_YSM`. Use `LEGACY_YSM` for official YSM or `MODERN_YSM` for ModernYSM. Keep the harness out of normal installations because it exits the client automatically.
3. Require a clean exit and fresh `architecture-smoke-result.json` and `repair-effect-result.json` files with `"passed": true`. Verify the fork, transformed targets, snapshot hook, warning filter, options, capability, linked shaders and GL flag and blend-factor restoration. Check the two-pixel PNG readback in `textureReadbackFrame` and a later `textureReleasedFrame`. Normal events drive upload and release. Only boolean true confirms the GPU shader check. An unsupported context leaves it untested.

These checks load no world. Visual afterimages, animations, cameras, shader packs, multiplayer and native-library failures on affected systems need separate validation. See the [audit report in Chinese](../review/repair-effect-audit-2026-12-12.md).
