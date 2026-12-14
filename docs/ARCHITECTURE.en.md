# Architecture and Evolution Constraints

English · [简体中文](ARCHITECTURE.md)

> Target environment for 1.11.0-rc.7 includes Minecraft 1.20.1, Forge 47, Epic Fight 20.14.17 and one of official YSM 2.6.5, OpenYSM or ModernYSM. This guide covers the implementation and design constraints. Items marked “planned” are still pending. [Installation](../README.en.md) · [Settings](USAGE.en.md)

## 1. Behavior to preserve

1. Combat mode uses the converted YSM mesh with Epic Fight animations; outside combat, YSM renders on its own. YSM's built-in Steve/Alex models use the vanilla biped model.
2. When there is no model, conversion has not finished, a third-party mod takes over the appearance, or an optional rendering path is unavailable, the existing rendering path may be used as a fallback. The character must never disappear, be drawn twice, or lose its held-item layer.
3. Models load on demand. The first-frame query does no full package decryption, output hash verification, script compilation, image decoding, or large mesh construction; registration happens after the background work completes.
4. Client resources have an explicit owner. Model eviction, resource reload, and disconnect each clean up the state of their own lifecycle, and old tasks never publish results into a newer cache generation.
5. Input may come from model packages, the disk cache, or the server. Bounds checks on paths, sizes, counts, and network fields must not be bypassed for performance.

These are compatibility conditions for new features, not a claim that every current path is already fully proven by automated tests.

## 2. Current components and data flow

```mermaid
flowchart LR
    A[Local YSM directory package or .ysm package] --> B[YsmModelPackage / YsmBinaryReader]
    B --> C[YsmModelConverter / EFMeshJsonWriter]
    C --> D[Generated resource pack: mesh JSON + runtime JSON]
    C --> E[TextureStore: texture cache and upload]
    D --> F[YSMMeshLibrary: scheduling, registration, LRU]
    O[GeneratedModelCache: output validation] --> F
    Q[GeneratedCacheMaintenance: expired resources] --> D
    P[TextureDecoder: image decoding] --> E
    F --> G[EF MeshAccessor / YSMMesh]
    H[Server sync or local capability] --> I[YSMModelAccess]
    I --> J[YSMMeshSelector / YSMPlayerRenderer]
    J --> F
    J --> G
    G --> K[YSMRuntimeBridge / YSMRuntimeModel / YSMPlayerAnimator]
    G --> L[RenderBridgeRegistry]
    L --> M[GPU / CPU / Iris / EF rendering paths]
    F --> N[ManifestStore]
```

| Boundary | Current entry points and responsibilities | Responsibilities that should not be added |
|---|---|---|
| Mod startup and events | [`YSMEpicFightCompat`](../src/main/java/com/ysmef/compat/YSMEpicFightCompat.java), [`YSMCompatClientEvents`](../src/main/java/com/ysmef/compat/event/YSMCompatClientEvents.java), [`YSMReloadTrigger`](../src/main/java/com/ysmef/compat/event/YSMReloadTrigger.java): register configuration, networking, resource packs, render bridges, and lifecycle events | Model parsing, GL details, persistence formats |
| Forks and external APIs | [`YsmFork`](../src/main/java/com/ysmef/compat/ysm/YsmFork.java), `YsmClasses`, `mixin`, `compat`: identify the distribution and isolate differences between YSM, EF, and other mods | Scattering fork checks across geometry conversion, animation rules, and shaders |
| Input and conversion | `ysm` parses packages and scripts and owns the geometry [`YSMGeoModel`](../src/main/java/com/ysmef/compat/ysm/YSMGeoModel.java) and the physics declaration [`YsmPhysicsBinding`](../src/main/java/com/ysmef/compat/ysm/YsmPhysicsBinding.java); [`EFMeshJsonWriter`](../src/main/java/com/ysmef/compat/model/library/EFMeshJsonWriter.java), and `YSMJointMapper` generate EF mesh and runtime JSON | Accessing client entities or network connections, creating GL objects |
| Model coordination | [`YSMMeshLibrary`](../src/main/java/com/ysmef/compat/model/library/YSMMeshLibrary.java): schedules cache restoration, registration, warm-up, LRU, and invalidation per model; [`YsmModelConverter`](../src/main/java/com/ysmef/compat/model/library/YsmModelConverter.java) converts a single model and returns the result | New parsing formats, script semantics, texture decoding algorithms; the library is still a central point and should keep shrinking |
| Resource ownership | [`ManifestStore`](../src/main/java/com/ysmef/compat/model/library/ManifestStore.java) owns the manifest; [`GeneratedModelCache`](../src/main/java/com/ysmef/compat/model/library/GeneratedModelCache.java) validates generated output; `GeneratedCacheMaintenance` maintains expired files; [`TextureStore`](../src/main/java/com/ysmef/compat/model/TextureStore.java) owns texture registration, caching, and upload; [`TextureDecoder`](../src/main/java/com/ysmef/compat/model/TextureDecoder.java) decodes on the CPU; [`MeshReleaseQueue`](../src/main/java/com/ysmef/compat/model/library/MeshReleaseQueue.java) owns deferred release of evicted meshes | Creating a "second source of truth" for the same resource in another class |
| Runtime animation | `model.runtime` compiles scripts, evaluates them per entity, and handles bones and secondary motion; [`AnimatorEvalInputs`](../src/main/java/com/ysmef/compat/model/runtime/AnimatorEvalInputs.java) captures evaluation inputs; [`YSMRuntimeBridge`](../src/main/java/com/ysmef/compat/model/runtime/YSMRuntimeBridge.java) connects to the draw context | Decrypting model packages, changing the network protocol, directly owning the texture manager |
| Drawing | [`YSMMesh`](../src/main/java/com/ysmef/compat/model/YSMMesh.java) chooses the path; `gpu` and `cpu` implement resources and drawing; [`RenderBridgeRegistry`](../src/main/java/com/ysmef/compat/model/RenderBridgeRegistry.java) and `MeshReleaser` invert the dependency | Writing back to the model cache or manifest from a rendering path |
| Model selection and sync | `network` handles the handshake and broadcasts; the `access` package answers per-entity state queries: [`YSMModelAccess`](../src/main/java/com/ysmef/compat/access/YSMModelAccess.java) resolves player selections, `YSMBattleMode` checks battle mode, and `YsmModelVariableReader` reads model variables; `renderer` decides whether to take over and keeps the previous renderer | Reading or writing GL or EF render registries directly from the network thread |

### Package layers and remaining exceptions

Packages are layered from low to high as listed below, and a package may only use packages in lower layers. [`PackageLayeringContractTest`](../src/test/java/com/ysmef/compat/contract/PackageLayeringContractTest.java) checks the rule from source: imports and fully qualified names in code count as dependencies; comments (including `{@link}`) and string literals do not. A new package must first be placed in the test's `LAYERS`.

| Layer | Packages |
|---|---|
| 0 | Root package (the entry class's `LOGGER`/`MODID`, `SystemFlags`, `YsmDiag`) |
| 1 | `config`, `env`, `input`, `compat`, `util`, `mixin.accessor` |
| 2–3 | `ysm.script` → `ysm` |
| 4 | `network` (packets and their handlers share one package) |
| 5 | `access` (per-entity state queries: battle mode, model selection, model variables) |
| 6 | `animation` |
| 7–8 | `model` → `model.runtime` |
| 9 | `model.library` (conversion pipeline and mesh library: convert, cache, register, evict) |
| 10–11 | `gpu`, `realcamera`, `renderer.layer` → `cpu` |
| 12–13 | `renderer`, `gui` → `eftlm` |
| 14 | `event`, `mixin`, `mixin.eftlm` |

One deliberate exception:

- The entry class `YSMEpicFightCompat` is the composition root and may wire any package at startup; other packages may still use its `LOGGER` and `MODID`.

When a lower layer has to notify a higher one, the call goes through an interface the lower layer owns and the higher one registers at client setup: `RenderBridgeRegistry`/`MeshReleaser` separate `model` from `gpu` and `cpu`, and `RenderBridgeRegistry.MeshRuntime` separates `YSMMesh` from `model.runtime`. There is no frozen allowlist of back edges in the test - `model.library` sits above `model.runtime`, so the conversion pipeline's dependency on the runtime is a downward one; a new upward edge fails `PackageLayeringContractTest` immediately.

A new cross-package dependency should first establish who owns the data and the interface, and the interface belongs on the side being depended on. When a lower layer has to notify a higher one, reuse the existing inversions: `RenderBridgeRegistry`/`MeshReleaser` separate `model` from `gpu` and `cpu`; RealCamera's vertex-capture check and camera-target registration go through `RenderBridgeRegistry.registerCameraCapture` and `YSMRuntimeModel.setCameraTargetListener`, registered by `YsmRealCameraBridge.registerModelHooks` at client setup. When splitting packages, move the stable data types first, then the callers, keeping every step compilable.

## 3. Model state machine and cache contract

The diagram describes the loading workflow. `ModelLoadRegistry` owns each model entry (LOADING, REGISTERING, READY, FAILED), its accessor, replacement mark and prewarm flag. `YSMMeshLibrary` coordinates scheduling and publication.

```mermaid
stateDiagram-v2
    [*] --> NotQueried
    NotQueried --> ValidatingCache: manifest has an entry
    NotQueried --> BackgroundConversion: no valid entry
    ValidatingCache --> PendingRegistration: fingerprint and output checks pass
    ValidatingCache --> BackgroundConversion: cache invalid and source package exists
    BackgroundConversion --> PendingRegistration: output complete
    PendingRegistration --> Available: render thread creates EF accessor
    Available --> Evicted: LRU
    Evicted --> ValidatingCache: queried again
    ValidatingCache --> Failed: source package unavailable
    BackgroundConversion --> Failed: parse or write failure
    Failed --> NotQueried: retry after resource invalidation
```

- `ensureModel` only queries or submits a task; it returns `false` while the model is not ready, and the renderer uses the fallback mesh. `ModelLoadRegistry` keeps an entry pending until the render thread finishes accessor registration, preventing duplicate submissions.
- Background threads may read, validate, decrypt, parse, and write **model-local output**. Epic Fight's `Meshes.ACCESSORS` is a non-thread-safe table; `MeshAccessor.create` must run on the render thread in `drainPendingMeshRegistrations`.
- A cache hit requires the source model fingerprint, generator key, mesh/runtime JSON, and texture cache to all validate. `ManifestStore.CACHE_KEY` is built from `MANUAL_VERSION` and a content fingerprint of the `model/` and `ysm/` source trees (the latter holds the geometry parser and physics declaration, which decide generated output). If code **outside** those two trees changes the format or meaning of generated output, `MANUAL_VERSION` must be bumped and the reason explained.
- Lazy manifest updates merge entries on disk that this session has not touched; only `replaceAll` is an explicit full rebuild. Do not let a single model's conversion overwrite the whole manifest.
- Resource reload discards old conversion and registration tasks through `LOAD_GENERATION`. Runtime preloading has its own task tickets and generation; texture decoding/upload has a per-texture token. A new asynchronous stage must carry a verifiable generation or identity, not rely solely on `Future.cancel()`.
- `ModelLoadRegistry.Phase.FAILED` marks failures within the current invalidation cycle. Any automatic retry must define backoff, a limit, user-visible logging, and reset behavior after reload.

## 4. Threads, locks, and data handoff

| Where it runs | May do | Must not do |
|---|---|---|
| Client render/main thread | EF accessor registration, mesh warm-up, texture upload/release, GL object creation and destruction, mesh selection, reading live entity state | Hashing large files, decrypting packages, decoding images, compiling scripts in bulk; do not repeat expensive work for the same model every frame |
| Background pools such as `LAZY_POOL` | Input and output file I/O, validation, conversion, texture decoding, precompilation; submitting immutable results or task tickets | Calling `MeshAccessor.create`, touching GL/TextureManager, directly accessing a live `LivingEntity` or render state |
| `ManifestStore` background single writer | Merging and writing manifest snapshots for lazy updates; maintenance tools may explicitly replace a snapshot through `replaceAll` under the same snapshot lock | Performing render work, or depending on a render-thread lock that must wait for this writer |
| Network handler thread | Validating direction, connection version, and packet bounds; handing off to the appropriate main thread with `context.enqueueWork` | Modifying the client world or render registries directly; accepting model selections before the handshake |

Rules:

1. Background work passes a `ModelResult`, an immutable input snapshot, or a resource with explicit ownership; shared objects must state who publishes them, who closes them, and when they expire. `AnimatorEvalInputs` is the input boundary for asynchronous evaluation; when adding a Molang query, capture its value on the render thread first.
2. The `YSMMeshLibrary` class lock guards state transitions; do not add large file I/O or waits on background tasks inside it. If new code touches the library lock, the runtime model cache lock, or texture state together, draw the lock order first; reverse calls must not be able to deadlock.
3. Context must be pushed and popped in pairs. `RenderEngineEntityScopeMixin` wraps the complete renderer dispatch in `withEntity`; the player renderer also protects direct calls. Selection and individual mesh draws do not own the entity scope. Cancellation, multiple draws, failures and nested renders share the same outer lifetime.
4. Performance budgets follow the current bounded processing: about 8 ms per tick for mesh warm-up and about 10 ms per drain for texture upload. A budget is a scheduling boundary, not a guarantee that any single GL call can be interrupted; new tasks should be batchable and cancellable or discardable.

## 5. Resource lifecycles and single owners

| Resource | Created/held by | Released or reset when |
|---|---|---|
| EF mesh accessors and the pending registration queue | `YSMMeshLibrary` | LRU eviction or `invalidateAll`; old-generation tasks must not register, and registration and GL release stay on the render thread |
| Model usage order and instantiated-mesh markers | `YsmModelResidency` | Selects the least recently used eviction candidate that is not pending or failed; `invalidateAll` clears it without releasing resources |
| Evicted `YSMMesh` that this frame may still reference | `MeshReleaseQueue` | Deferred release on client tick; cleared and destroyed immediately on full invalidation |
| VBOs, SSBOs, and shader-associated caches of the GPU/CPU/Iris paths | Each rendering path, registered with `MeshReleaser` | Single-mesh eviction or full invalidation, called on the render thread; each path implementation releases idempotently |
| Raw texture bytes, `NativeImage` being decoded, the upload queue, `DynamicTexture` | `TextureStore` | Model eviction, replacement, or full invalidation; once a decode result is queued the queue/uploader takes ownership, and stale tokens must close the image |
| Compiled runtime models, preload tasks | `YSMRuntimeModel` | Single-model replacement, eviction, or full invalidation; old tickets must not republish |
| Per-player animation state | `RuntimeEntityStates`, keyed by UUID with weak entity/world identity checks | Long unused, model invalidated, or player leaves the world |
| Model geometry and topology for secondary motion | `YsmMeshSecondaryMotion.PreparedModel`, cached with the mesh as a weak key | Collectible after mesh eviction; cleared on resource reload |
| Per-entity secondary motion state | `YsmEntityMotionStates`, weakly keyed by entity object identity and checked against world object identity | Collectible after the entity leaves; recreated on world change; cleared on disconnect or resource reload |
| Manifest entry format | `YsmModelManifestEntry` | Lazy conversion and full generation share the same encoding; field changes should cause the generated cache to revalidate |
| Manifest file and in-memory mirror | `ManifestStore` | The file persists across sessions; background writes must merge versions and must not delete persistent entries because of model LRU eviction |
| Network-synced player selections | `ModelSyncClient` | Cleared on disconnect; **not cleared on F3+T**, because the server does not necessarily resend unchanged selections |

**Invalidation scopes must stay distinct:** model LRU eviction releases only that model's memory and GL state; F3+T and `/ysm model reload` make the model cache revalidate; disconnect clears connection and per-player state. Do not merge the three into a single "clear every static field" method. Resource release must be repeatable, and GL/TextureManager operations stay on the render thread.

## 6. Rendering and compatibility strategy

- The player render slot keeps a single provider. `YSMPlayerRenderer` stores the provider it replaced and delegates to it for players it does not handle; `handles` is a side-effect-free probe, and the actual mesh selection happens in `getMeshProvider`. New appearance conditions go through `LookOwners` first to avoid drawing on top of other mods.
- `YSMRenderHook` suppresses YSM's own player rendering takeover in combat mode so EF uses the vanilla player renderer with its held-item layers. Before changing event priority or cancellation, confirm "who actually draws" and "who only cancels the event".
- `YSMMesh.draw` first handles Real Camera's capture buffer (which requires writing vertices into that buffer); in general it tries the direct GPU path, then chooses the Iris/EF compute path or the CPU fallback based on capability, shader packs, model size, and similar conditions. The return value of a drawing path's `tryRender` means **whether it has already drawn**; when it returns `false` it must not leave partial GL state, a consumed buffer, or an unrestored pose/context behind.
- Only `YsmFork`/`YsmClasses` provide evidence and results for fork identification. The OpenYSM source currently provided uses Forge event handler entry points; the ModernYSM source uses helpers returning `boolean` plus Forge wrapper hooks. `OpenYsm*Mixin` accommodates both signatures, `YsmUnobf*` handles readable targets shared by both forks, and the official obfuscated release uses its own Mixins. Do not guess the fork from a version number, and do not register another set of duplicate Mixins for the same target and signature.
- `require=0` lets an optional target signature be absent, but method drift can also fail silently. When changing an external mod entry point, update [`MixinTargetSignatureTest`](../src/test/java/com/ysmef/compat/contract/MixinTargetSignatureTest.java), prove the signature against the corresponding source or released jar, and verify the event behavior in game. The source test verifies declarations and the jar test verifies bytecode; neither replaces runtime rendering verification.

### Responsibility boundaries for secondary motion

- `YsmPhysicsParts` builds parts from model bones and meshes; `YsmHeadContactConstraint` decides whether geometry touching the head stays rigid, with the contact measurements supplied by the separate `YsmContactGeometry`, which must not depend back on `YsmPhysicsParts` or the per-frame solver; `YsmPhysicsTopology` only computes chain size and neighboring panels; `YsmPhysicsMotionLimits` provides the whole-chain budget and drag limits by part type. Rules are based on geometry and type, not branches on individual model IDs.
- The same `YSMMesh` is drawn by many entities. Model geometry, chain topology, and the bind shape of colliders can be shared; integrator state, frame time, current collider positions, and output matrices must belong to each entity. Physics caches must not be keyed by mesh or UUID alone: the same UUID can appear in different saves, and even if an entity reuses its object, its state must be rebuilt when the world object changes.
- [Local skinning](SKINNING.md) validates paint against the generated mesh hash. Conversion supplies weights and pivots. The physics worker prepares a closed lattice shared across per-entity simulations. Each pass submits the solved panels to its triangle buffer, restores visibility and leaves other parts on the selected backend.
- `ClothLayers` prepares welded positions and groups nearby parts by their bind directions on the physics worker. Per entity, `LayerContact` checks triangle overlap against visible lower layers after the body solve. Both contained vertices and projected edge crossings contribute. The contact field moves the waist and free fabric separately. Only identical root, solved grid and visibility can reuse the result. A new publish clears the prior overlay output, including when collision is disabled.
- `YsmDynamicBoneSolver` integrates a single pendulum and handles the center of mass and body collisions; `YsmPhysicsCoupling` propagates swing between neighboring panels relative to each panel's rest pose, not by averaging absolute orientations, which would erase the skirt's original flare; `YsmMeshSecondaryMotion` orchestrates EF poses, collisions, coupling, limits, and the final mesh transforms. After coupling or limits change a direction, the solver state, logged angles, and drawn quaternions must all point to the same result; body collisions must be rechecked after coupling.
- A garment chain must not simply add up per-joint maximum angles, or a three-segment short skirt chain could fold to 120°. A leg capsule must not be skipped entirely just because the skirt root lies inside the leg; only collisions that cannot be satisfied, because the rest center of mass is already inside the capsule, are skipped. New physics rules must verify at least these two invariants with real models and running input.

## 7. Extension rules: where to change, and what must change with it

| Change | Entry point | Side effects to check |
|---|---|---|
| New YSM package format, encryption, or resource type | `ysm` parsing layer | Input size/path guards; directory and binary package samples; error fallback; whether generated output changes as a result |
| New geometry or joint mapping | `YSMGeoModel`, `EFMeshJsonWriter`, `YSMJointMapper`, `JointTable` | Mesh/runtime JSON, bind pose invariants, EF joint count limit, cache key, real-model golden tests |
| New animation query, state, or physics rule | `YSMRuntimeModel`, `YSMPlayerAnimator`, the relevant `YsmPhysics*` | Asynchronous `AnimatorEvalInputs` snapshot, per-player state release, combat/non-combat semantics, deterministic tests and real-model samples |
| New rendering path | `RenderBridgeRegistry` implementation, `MeshReleaser`, client setup registration | `tryRender` return semantics, GL state restoration, release on eviction/reload, Real Camera and shader/outline fallback |
| New YSM/EF fork or Mixin | `YsmFork`, `mixin`, any necessary reflection adapter | Unique fork evidence, source and released jar signatures, silent failure risk of `require=0`, rendering matrix across the three forks |
| New network message or field | `network` and `message` | Protocol version, rejection before handshake, length/count limits, direction, main-thread handoff, disconnect cleanup |
| New cache or static map | The owning component | Single owner, key and memory limit, invalidation triggers, cross-world cleanup, notes on concurrent reads and writes |

**Code review gate:** new state must answer "who owns it, which thread reads and writes it, when it expires, and what it falls back to on failure"; a new cross-package call must answer "why the interface belongs on the depended-upon side"; new reflection or a new Mixin must include target evidence and compatible versions. An implementation that does not answer these questions needs a design note first; "we'll clean it up later" is not a reason to merge it.

Commit messages must at least state: the data flow and owners involved, thread handoff and cancellation, cache key/invalidation impact, failure fallback, automated test results, and in-game combinations not yet covered. New paths must not use an empty `catch` that silences failures; degrading is fine, but it should produce rate-limited diagnostics with model or fork context.

## 8. Verification and pre-release checks

### Automated checks

1. For routine changes, run `./gradlew test`. For converter or parser changes, add real-model/golden samples so the tests do not only exercise your own implementation details.
2. Run the default official YSM JAR checks and the independent source/JAR matrix for OpenYSM and ModernYSM. See [testing](TESTING.en.md).
3. When changing the generated format, check the `CACHE_KEY` change and how old manifests are rebuilt; when changing asynchronous or release logic, test "invalidated/replaced before the task completes" and double release.

### Minimum in-game matrix

Automated tests cannot simulate real GL, EF event ordering, or composition with third-party Mixins. Changes involving rendering, resources, or forks must cover at least:

| Dimension | Required scenarios |
|---|---|
| Forks | Official YSM, OpenYSM, ModernYSM; safe fallback for unknown forks, Forge rejects missing required dependencies |
| Models | No model, built-in Steve/Alex, custom directory package, encrypted `.ysm`; first load, cache hit, switching models |
| Rendering | Combat/non-combat, third/first person, held-item and armor layers, GPU toggle, shader pack/CPU fallback, Real Camera capture |
| Lifecycle | Rejoining after LRU eviction, F3+T, `/ysm model reload`, rapid consecutive switching, disconnecting and joining another world |
| Optional compatibility | EFTLM maids; delegation and restoration when another mod takes over the appearance |
| Multiplayer | Servers with and without this mod, handshake version mismatch, remote players changing models and reconnecting |

When recording results, also save the YSM fork detection, registered rendering paths, model IDs, and fallback reasons from the log. **A passing test only proves the combinations tested; forks and GL paths that were not run must be named in the release notes.**

## 9. Planned decomposition order

These are goals for lowering the cost of future changes, **not a requirement for an immediate large-scale rewrite**:

1. **Fix the contracts first, then split classes.** Establish small, stable data contracts for model load results, cache entries, and render resource handles; keep the external `YSMMeshLibrary` entry points so all callers do not have to change at once.
2. **Keep shrinking `YSMMeshLibrary`.** Output validation has moved to `GeneratedModelCache`, expired-file maintenance to `GeneratedCacheMaintenance`, and single-model conversion to `YsmModelConverter`; LRU data and eviction selection now belong to `YsmModelResidency`, and lazy conversion and cache restoration share the `YsmModelManifestEntry` encoding. The unused synchronous full-generation entry point has been removed. The library keeps the load state machine, render-thread registration, and actual resource release; it can be split further into background cache restoration and render-thread merge stages.
3. **Keep separating the disk and GL stages of `TextureStore`.** Image decoding has moved to `TextureDecoder`; file layout/caching and TextureManager registration remain in `TextureStore`. Further splits must preserve the token, `NativeImage` handoff, and deferred release semantics.
4. **Tighten runtime dependencies.** Input capture for `YSMPlayerAnimator` has moved to `AnimatorEvalInputs`; next, pure evaluation should become explicit inputs. The `model` → `model.runtime` back edges are gone with the `model/library` split and the `RenderBridgeRegistry.MeshRuntime` inversion, so the test no longer needs a frozen list. Physics rules should first be divided between data and solver, not accumulate exceptions by model name.
5. **Leave replaceable entry points in the compatibility layer.** Keep fork detection, Mixin targets, reflection APIs, and their tests in the same change; for a new fork, establish evidence and a failure fallback first, then connect it to the core paths.

Each step is complete when callers no longer need to know about the extracted internal state, cache invalidation and release order are unchanged, and all three kinds of tests (unit, signature contract, the necessary in-game matrix) have results. Do not move every class at once just to tidy up the directory structure.

## 10. Architecture repair boundaries (2026-12-04)

- `ModelLoadRegistry` owns each model's LOADING/REGISTERING/READY/FAILED phase, replacement marker, accessor and prewarm work. The unused synchronous full-library conversion API was removed. `RuntimeEntityStates` owns mutable session data and checks entity/world identity; `RuntimePartBinding` owns the mesh binding. Compiled collections are read-only.
- `getIfReady` performs only a cache query. The library schedules background preloads and retries after the existing ten-second backoff. `RuntimeBoundaryContractTest` traverses project bytecode to reject I/O, parsing, compilation or executor access from the query, and mutable entity, ItemStack or Forge-registry reads from asynchronous evaluation. Pose enum values remain valid immutable snapshot inputs.
- A complete renderer call owns `RenderScope`. Clearing it revokes older scopes. `PhysicsFrameGate` uses the display-frame ID; script evaluation also starts at most once per entity/frame. `DrawPass`, owned by model, carries the requested material and pass type so custom materials, outline and camera capture keep their shader/buffer semantics. Backend capability checks and the existing over-capacity last resort remain separate.
- Texture decoding queues only location/token identities and reserves encoded-input plus decoded-image bytes before allocation; at most 128 image reservations can be live. Ownership of the reservation follows the decoded image through upload or disposal. Uploaded state is token-qualified. Pending/rejected generated textures use the missing-texture placeholder, preventing EF from synchronously decoding the same file through its fallback. `texturePipelineMiB` defaults to 256 MiB.
- Model residency checks both count and estimated bytes (`modelCacheMiB`, default 512 MiB). One oversize active model may remain. These are estimates of mesh/runtime/texture storage, not driver VRAM measurements. `ChunkReceiveWindow` validates connection, model, total and offsets before enqueueing, with at most 16 MiB of retained slice payload and 512 queued/in-flight chunks.
- The integrated client reads immutable selections published by the server thread and checks the active integrated-server identity. Scan and module class discovery feed the same capability probe; failed discovery is not evidence of Legacy YSM. `YsmAnimatableAccess` serves both feature readers, which cache their own methods per concrete class.
- `GeneratedCacheMaintenance` runs on a separate worker, visiting at most 512 entries per minute. It retains valid untouched models, live jobs, wheel references and files younger than seven days. Invalid metadata aborts deletion. Publication and age-checked deletion share the file publication lock. Wheel reuse also checks file existence under that lock, so it cannot reuse a clip already being deleted. Under that lock, maintenance reads only in-memory live references and never calls the model-library, runtime-cache or wheel class lock. Session-owner snapshots release the global weak-set lock before entering individual session containers.

Verification covers `RenderScopeTest`, `RenderScopeTargetContractTest`, `PhysicsFrameGateTest`, `RenderPathPolicyTest`, `RuntimeLookupTest`, `RuntimeBoundaryContractTest`, `TextureUploadAdmissionTest`, `TextureDimensionsTest`, `ByteBudgetTest`, `ChunkReceiveWindowTest`, `ModelTransferBackpressureTest`, `ModelLoadRegistryTest`, `RuntimeEntityStatesTest`, `GeneratedCacheMaintenanceTest`, cache/publication tests and the package/Mixin contracts.

Before release, run `scripts/verify-compatibility.ps1` with both forks' sources and JARs, then `scripts/verify-release.ps1 -RequireForkContracts`. Missing inputs or skipped required checks fail. The report binds independent Mixin input hashes and the actual release JAR SHA-256; a conversion cache version is not used as compatibility evidence. Real GL, shader packs, third-party Mixin composition and camera output still need the in-game matrix above.
