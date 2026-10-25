package com.ysmef.compat.model.runtime;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.access.YsmModelVariableReader;
import com.ysmef.compat.animation.YsmModelVariableState;
import com.ysmef.compat.model.GeneratedPack;
import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.ysm.YsmPhysicsBinding;
import com.ysmef.compat.ysm.script.Molang;
import com.ysmef.compat.ysm.script.ScriptAnim;
import com.ysmef.compat.ysm.script.ScriptJson;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.joml.Matrix4f;
import yesman.epicfight.api.client.model.MeshPart;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime half of a converted YSM model: the bone table (hierarchy, bind transforms,
 * Epic Fight joint binding) plus the compiled molang animations that drive YSM's
 * model-changing behavior (variant visibility, secondary-bone motion).
 *
 * Loaded lazily from the ysm_runtime JSON written next to each generated mesh
 * (see EFMeshJsonWriter). One instance per model id; per-player animation state
 * lives in {@link YSMPlayerAnimator}.
 */
public final class YSMRuntimeModel {

    // ------------------------------------------------------------------
    // Bone table
    // ------------------------------------------------------------------

    public static final class BoneRt {
        public String name;
        public int parent = -1;
        public float px, py, pz;
        public float rx, ry, rz;
        public int joint;
        public boolean mapped;
        public final Matrix4f bindWorld = new Matrix4f();
        public final Matrix4f bindLocal = new Matrix4f();
        public final Matrix4f bindLocalInv = new Matrix4f();
        public final Matrix4f bindWorldInv = new Matrix4f();
    }

    public final String modelId;
    final BoneRt[] bones;
    final Map<String, Integer> boneIndex;
    final List<CompiledAnim> parallels;
    final Map<String, CompiledAnim> states;
    final Map<String, CompiledAnim> conditionAnims;
    /**
     * Every animation as it was written, by name - the expressions, not the compiled channels.
     *
     * <p>Kept beside the compiled forms because the two answer different questions. A compiled
     * animation is for running: channels, cursor ids, keyframe times. An authored physics animation
     * has to be read as the author wrote it, expression by expression, because its whole content is
     * the expressions - compiling them would leave nothing to evaluate (see
     * {@code YsmPhysicsLayer}). Models are small, this is one reference per animation, and the
     * alternative is re-parsing the model's JSON on the render thread.
     */
    final Map<String, ScriptAnim> authoredAnims;
    /** All v.* variable paths referenced by this model's scripts. */
    final Set<String> modelVariableNames;

    /** The model variables the static visibility scripts read. */
    public Set<String> modelVariableNames() {
        return modelVariableNames;
    }
    /** Number of compiled keyframe channels; used to size per-animator cursor arrays. */
    final int channelCount;
    /**
     * The RealCamera bind target solved at conversion time (front face = the
     * plane the "Eyes" element lies in for position + forward, the adjacent
     * right side face for upward, roll 90 degrees), or null when the model has
     * no usable eyes/head geometry.
     */
    public final CameraTarget cameraTarget;
    /**
     * The bones this model's author wired to physics, recovered from the model's
     * animation controllers and the animations they play (see
     * {@link YsmPhysicsBinding}). Empty when the model carries no such evidence, in
     * which case the runtime falls back to classifying bone names.
     */
    public final List<YsmPhysicsBinding.Part> physicsParts;
    /**
     * The name of the animation the model's physics is written in, or null when it declares none.
     *
     * <p>The parts above say which bones move and how they are tuned; this says what moves them.
     * With it the runtime can evaluate the author's own expressions; without it there is a physics
     * rig and nothing driving it, which is why a model converted before this field existed simply
     * reports null and keeps whatever physics the runtime invents for it.
     */
    public final String physicsAnimation;
    /**
     * The scales the mesh's vertices were baked with ({@code width_scale} on x and z,
     * {@code height_scale} on y; see EFMeshJsonWriter). Every bind-space quantity read
     * from the mesh is already scaled, while the bone table's pivots are the raw authored
     * ones, so the physics has to bring the two into the same units to find a bone's
     * pivot. Defaults to YSM's own 0.7 for runtime JSONs written before the field existed.
     */
    public final float widthScale;
    public final float heightScale;

    /** RealCamera bind-target UVs (texture space) + roll offset + bind-space head data, from the runtime JSON. */
    public static final class CameraTarget {
        public final float posU, posV, forwardU, forwardV, upwardU, upwardV, roll;
        /** Bind-space position of the front plane (the eyes plate center). */
        public final float eyesX, eyesY, eyesZ;
        /** Bind-space normal of the front plane. */
        public final float normalX, normalY, normalZ;
        /** Bind-space normal of the upward side face. */
        public final float upX, upY, upZ;

        public CameraTarget(float posU, float posV, float forwardU, float forwardV,
                            float upwardU, float upwardV, float roll,
                            float eyesX, float eyesY, float eyesZ,
                            float normalX, float normalY, float normalZ,
                            float upX, float upY, float upZ) {
            this.posU = posU;
            this.posV = posV;
            this.forwardU = forwardU;
            this.forwardV = forwardV;
            this.upwardU = upwardU;
            this.upwardV = upwardV;
            this.roll = roll;
            this.eyesX = eyesX;
            this.eyesY = eyesY;
            this.eyesZ = eyesZ;
            this.normalX = normalX;
            this.normalY = normalY;
            this.normalZ = normalZ;
            this.upX = upX;
            this.upY = upY;
            this.upZ = upZ;
        }
    }

    private final Map<UUID, YSMPlayerAnimator> animators = new ConcurrentHashMap<>();

    /**
     * Last liveness-clock reading each animator was used at ({@link System#nanoTime}),
     * used to sweep animators of players that left the world / stopped being rendered,
     * so a big model's per-player evaluator state (hundreds of KB for large models)
     * does not accumulate for every player that ever used it (ModernYSM keeps
     * per-entity state in weak references; the sweep gives the same liveness).
     *
     * <p>The clock is deliberately monotonic and not the level's game time: a new world
     * starts at a lower game time, which made the sweep stall and left every stamp of
     * the previous world looking fresh (see {@link AnimatorClocks}). Entity tick counts
     * are not comparable across entities either.
     */
    private final Map<UUID, Long> animatorLastTick = new ConcurrentHashMap<>();

    /** Sweep cadence: scan at most every 15 s. */
    private static final long ANIMATOR_SWEEP_INTERVAL_NANOS = 15_000_000_000L;
    /** Drop animators unused for more than 60 s. */
    private static final long ANIMATOR_TTL_NANOS = 60_000_000_000L;
    private static volatile long lastSweepAtNanos = AnimatorClocks.UNSET_NANOS;
    private static final java.util.concurrent.atomic.AtomicBoolean SWEEP_IN_PROGRESS = new java.util.concurrent.atomic.AtomicBoolean(false);

    private YSMRuntimeModel(String modelId, BoneRt[] bones, Map<String, Integer> boneIndex,
                            List<CompiledAnim> parallels, Map<String, CompiledAnim> states,
                            Map<String, CompiledAnim> conditionAnims, Set<String> modelVariableNames, int channelCount,
                            CameraTarget cameraTarget, List<YsmPhysicsBinding.Part> physicsParts) {
        this(modelId, bones, boneIndex, parallels, states, conditionAnims, Map.of(), modelVariableNames, channelCount,
                cameraTarget, physicsParts, null, DEFAULT_MODEL_SCALE, DEFAULT_MODEL_SCALE);
    }

    private YSMRuntimeModel(String modelId, BoneRt[] bones, Map<String, Integer> boneIndex,
                            List<CompiledAnim> parallels, Map<String, CompiledAnim> states,
                            Map<String, CompiledAnim> conditionAnims, Map<String, ScriptAnim> authoredAnims,
                            Set<String> modelVariableNames, int channelCount,
                            CameraTarget cameraTarget, List<YsmPhysicsBinding.Part> physicsParts,
                            com.google.gson.JsonElement physicsJson, float widthScale, float heightScale) {
        this.modelId = modelId;
        this.bones = bones;
        this.boneIndex = boneIndex;
        this.parallels = parallels;
        this.states = states;
        this.conditionAnims = conditionAnims;
        this.authoredAnims = authoredAnims == null ? Map.of() : authoredAnims;
        this.modelVariableNames = modelVariableNames;
        this.channelCount = channelCount;
        this.cameraTarget = cameraTarget;
        this.physicsParts = physicsParts;
        this.physicsAnimation = physicsJson == null ? null
                : YsmPhysicsBinding.animationNameOf(physicsJson);
        this.widthScale = widthScale;
        this.heightScale = heightScale;
    }

    /** YSM's own default for {@code width_scale}/{@code height_scale}. */
    public static final float DEFAULT_MODEL_SCALE = 0.7F;

    /**
     * An animation as its author wrote it, or null when this model has no animation by that name.
     *
     * <p>The compiled form is what runs an animation; this is what an authored <i>physics</i>
     * animation has to be read from, because its content is the expressions themselves and
     * compiling them leaves nothing to evaluate. A caller that only wants to play an animation
     * wants the compiled forms instead.
     */
    public ScriptAnim authoredAnimation(String name) {
        return name == null ? null : this.authoredAnims.get(name);
    }

    public YSMPlayerAnimator animatorFor(LivingEntity entity) {
        UUID uuid = entity.getUUID();
        long now = System.nanoTime();
        animatorLastTick.put(uuid, now);
        YSMPlayerAnimator animator = animators.get(uuid);
        if (animator == null) {
            animator = new YSMPlayerAnimator(this);
            animators.put(uuid, animator);
        }
        // A surviving animator can meet a restarted tick counter (respawn, dimension
        // change): it starts the next evaluation with a fresh animation time base.
        animator.observeEntityTick(entity.tickCount);
        sweepIfDue(now);
        return animator;
    }

    /** Periodically drop stale per-player animators (see {@link #ANIMATOR_TTL_NANOS}). */
    private static void sweepIfDue(long nowNanos) {
        long last = lastSweepAtNanos;
        if (!AnimatorClocks.sweepDue(last, nowNanos, ANIMATOR_SWEEP_INTERVAL_NANOS)) {
            return;
        }
        if (!SWEEP_IN_PROGRESS.compareAndSet(false, true)) {
            return;
        }
        try {
            lastSweepAtNanos = nowNanos;
            java.util.List<YSMRuntimeModel> models;
            synchronized (CACHE) {
                models = new ArrayList<>(CACHE.values());
            }
            for (YSMRuntimeModel model : models) {
                model.sweepAnimators(nowNanos);
            }
        } finally {
            SWEEP_IN_PROGRESS.set(false);
        }
    }

    private void sweepAnimators(long nowNanos) {
        java.util.Iterator<Map.Entry<UUID, Long>> it = animatorLastTick.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> entry = it.next();
            if (AnimatorClocks.isStale(nowNanos, entry.getValue(), ANIMATOR_TTL_NANOS)) {
                it.remove();
                animators.remove(entry.getKey());
            }
        }
    }

    /**
     * Drop every per-player animator and its liveness stamp, for when the client leaves
     * the world (see {@code YSMReloadTrigger#onDisconnect}). The animators are keyed by
     * UUID, so without this they would survive into the next world carrying the previous
     * life's animation phases; the sweep above is a memory safety net, not a lifecycle
     * owner.
     */
    public static void clearAnimators() {
        synchronized (CACHE) {
            for (YSMRuntimeModel model : CACHE.values()) {
                model.animators.clear();
                model.animatorLastTick.clear();
            }
        }
        lastSweepAtNanos = AnimatorClocks.UNSET_NANOS;
    }

    // ------------------------------------------------------------------
    // Default visibility (battle mode)
    // ------------------------------------------------------------------

    private static final double HIDE_SCALE_EPSILON = 0.01;
    /** Runtime bone hierarchies beyond this depth are treated as corrupt (cycle defense). */
    private static final int MAX_BONE_DEPTH = 512;

    /**
     * Per-bone visibility of the model's default form, computed once from the
     * parallel scripts (pre_parallel* / parallel*) with a frozen, neutral
     * molang environment (no variables set; queries default to full health /
     * standing / idle, everything else 0, see {@link #newDefaultEnv()}).
     * YSM collapses animation-driven variant geometry (weapons, expressions,
     * attachments) to scale 0 in those scripts, so evaluating them statically
     * yields exactly the main model without any animation-related variants.
     */
    private volatile boolean[] defaultHidden;

    /**
     * Model-variable visibility cache: wheel and roulette choices can change
     * ordinary v.* values as well as v.roaming.* accessory switches.
     * Epic Fight battle mode never runs YSM's own script evaluator, so this
     * evaluates the visibility scripts statically with the current model
     * values whenever the player has any, and caches the resulting part-hidden
     * mask per variable fingerprint.
     */
    private final Map<Long, boolean[]> variableHiddenCache = new ConcurrentHashMap<>();
    private static final int VARIABLE_HIDDEN_CACHE_MAX = 32;
    private YsmStaticCustomizationTransforms customizationTransforms;

    /**
     * Battle-mode visibility honoring YSM's current model variables. Falls back
     * to the neutral default form when no selected values are available.
     */
    public void applyEntityVisibility(YSMMesh mesh, Player player) {
        applyEntityVisibility(mesh, player, 0.0f);
    }

    /**
     * As {@link #applyEntityVisibility(YSMMesh, Player)}, plus the props of the wheel
     * animation the player is playing, sampled at its current time.
     */
    public void applyEntityVisibility(YSMMesh mesh, Player player, float partialTick) {
        ensureDefaultPartMap(mesh);
        java.util.Map<String, Float> observed = YsmModelVariableReader.read(player, modelVariableNames);
        java.util.Map<String, Float> values = new java.util.TreeMap<>(observed);
        // YSM queues roulette expressions until its next animation pass. Epic
        // Fight can suppress that pass, leaving the public storage behind. A
        // captured UI choice wins until YSM's storage catches up or moves on.
        for (java.util.Map.Entry<String, Float> entry
                : YsmModelVariableState.overridesFor(player, modelId, observed).entrySet()) {
            if (modelVariableNames.contains(entry.getKey())) {
                values.put(entry.getKey(), entry.getValue());
            }
        }
        boolean variablesExposed = !values.isEmpty();
        // Queries the static scripts read and the player state can answer (a hat shown
        // only while a helmet is worn). They join the fingerprint like any variable.
        for (String query : staticQueryNames) {
            values.put(query, staticQueryValue(player, query));
        }
        WheelSample wheel = sampleWheel(player, values, partialTick);
        boolean[] hidden;
        if (!variablesExposed && VARIABLES_EMPTY_LOGGED.add(modelId) && !modelVariableNames.isEmpty()) {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: [visibility] no model variables exposed for '{}' (using default form)",
                    modelId);
        }
        if (values.isEmpty() && wheel == null) {
            hidden = defaultHidden();
        } else {
            long fingerprint = variableFingerprint(values);
            if (wheel != null) {
                fingerprint = fingerprint * 31L + wheel.visibilityKey;
            }
            hidden = variableHiddenCache.get(fingerprint);
            if (hidden == null) {
                hidden = computeHiddenWithVariables(values, wheel);
                if (variableHiddenCache.size() >= VARIABLE_HIDDEN_CACHE_MAX) {
                    variableHiddenCache.clear();
                }
                variableHiddenCache.put(fingerprint, hidden);
            }
        }
        for (int i = 0; i < defaultBoneParts.size(); i++) {
            int boneIdx = defaultPartBoneIdx[i];
            defaultBoneParts.get(i).setHidden(boneIdx >= 0 && boneIdx < hidden.length && hidden[boneIdx]);
        }
        if (customizationTransforms == null) {
            customizationTransforms = new YsmStaticCustomizationTransforms(this);
        }
        customizationTransforms.apply(mesh, values, hidden, defaultPartNames, defaultPartBoneIdx, wheel);
    }

    private static final java.util.Set<String> VARIABLES_EMPTY_LOGGED = ConcurrentHashMap.newKeySet();

    private static long variableFingerprint(java.util.Map<String, Float> values) {
        long hash = 1125899906842597L;
        for (java.util.Map.Entry<String, Float> entry : values.entrySet()) {
            hash = hash * 31L + entry.getKey().hashCode();
            hash = hash * 31L + Float.floatToIntBits(entry.getValue());
        }
        return hash;
    }

    private boolean[] computeHiddenWithVariables(java.util.Map<String, Float> values) {
        return computeHiddenWithVariables(values, null);
    }

    private boolean[] computeHiddenWithVariables(java.util.Map<String, Float> values, WheelSample wheel) {
        Map<Integer, Double> queries = new HashMap<>();
        return computeHidden(newStaticEnv(values, queries), queries,
                wheel == null ? null : wheel.visibilityScales);
    }

    /**
     * The neutral environment with the given model values: v.* names become variables, any
     * other name ({@code ysm.has_helmet}) answers as a query through {@code queries}, which the
     * caller keeps so the controller settling can add its own per-state queries.
     */
    static Molang.Env newStaticEnv(java.util.Map<String, Float> values, Map<Integer, Double> queries) {
        Molang.Env env = newDefaultEnv(queries);
        for (java.util.Map.Entry<String, Float> entry : values.entrySet()) {
            if (isVariableName(entry.getKey())) {
                env.setVar(entry.getKey(), entry.getValue());
            } else {
                queries.put(Molang.queryIdOf(entry.getKey()), (double) entry.getValue());
            }
        }
        return env;
    }

    private static boolean isVariableName(String name) {
        return name.startsWith("v.") || name.startsWith("variable.")
                || name.startsWith("t.") || name.startsWith("temp.");
    }

    /** Player state answers for the queries in {@link #STATIC_QUERIES}. */
    private static float staticQueryValue(Player player, String query) {
        net.minecraft.world.item.ItemStack chest =
                player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST);
        boolean present = switch (query) {
            case "ysm.has_helmet" -> !player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty();
            case "ysm.has_chest_plate" -> !chest.isEmpty();
            case "ysm.has_leggings" -> !player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.LEGS).isEmpty();
            case "ysm.has_boots" -> !player.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET).isEmpty();
            case "ysm.has_elytra" -> chest.is(net.minecraft.world.item.Items.ELYTRA);
            case "ysm.has_mainhand" -> !player.getMainHandItem().isEmpty();
            case "ysm.has_offhand" -> !player.getOffhandItem().isEmpty();
            default -> false;
        };
        return present ? 1.0f : 0.0f;
    }

    /**
     * Queries a battle-mode variant may depend on that are a plain function of the player's
     * equipment. Anything time- or motion-driven (blinking, walking) keeps its neutral value:
     * a static form cannot follow it, and the default form is the right resting answer.
     */
    static final Set<String> STATIC_QUERIES = Set.of(
            "ysm.has_helmet", "ysm.has_chest_plate", "ysm.has_leggings", "ysm.has_boots",
            "ysm.has_elytra", "ysm.has_mainhand", "ysm.has_offhand");

    /**
     * Apply the default-form visibility to every per-bone part of the mesh.
     * Used in Epic Fight battle mode, where no script animation may run.
     * The part -> bone-index mapping is captured once per mesh instance
     * (see ensureDefaultPartMap): this runs every frame per drawn player, and
     * the previous per-part substring + map lookup allocated a String per part
     * per frame for meshes with hundreds of bone parts.
     */
    public void applyDefaultVisibility(YSMMesh mesh) {
        ensureDefaultPartMap(mesh);
        boolean[] hidden = defaultHidden();
        for (int i = 0; i < defaultBoneParts.size(); i++) {
            int boneIdx = defaultPartBoneIdx[i];
            // -1 = the part's bone is not in the runtime bone table: keep it
            // visible (same semantics as before, only without the per-frame
            // substring/lookup work).
            defaultBoneParts.get(i).setHidden(boneIdx >= 0 && boneIdx < hidden.length && hidden[boneIdx]);
        }
    }

    private YSMMesh defaultPartMapMesh;
    private List<MeshPart> defaultBoneParts;
    private List<String> defaultPartNames;
    private int[] defaultPartBoneIdx;

    private void ensureDefaultPartMap(YSMMesh mesh) {
        if (defaultBoneParts != null && defaultPartMapMesh == mesh) {
            return;
        }
        defaultPartMapMesh = mesh;
        List<MeshPart> parts = new ArrayList<>();
        List<String> names = new ArrayList<>();
        List<Integer> idxs = new ArrayList<>();
        for (Map.Entry<String, MeshPart> entry : mesh.getPartEntrySetSafe()) {
            String partName = entry.getKey();
            if (!partName.startsWith(YSMMesh.BONE_PART_PREFIX)) {
                continue;
            }
            String boneName = partName.substring(YSMMesh.BONE_PART_PREFIX.length());
            Integer boneIdx = boneIndex.get(boneName);
            parts.add(entry.getValue());
            names.add(partName);
            idxs.add(boneIdx != null ? boneIdx : -1);
        }
        defaultBoneParts = parts;
        defaultPartNames = names;
        defaultPartBoneIdx = new int[idxs.size()];
        for (int i = 0; i < idxs.size(); i++) {
            defaultPartBoneIdx[i] = idxs.get(i);
        }
    }

    private boolean[] defaultHidden() {
        boolean[] result = defaultHidden;
        if (result == null) {
            synchronized (this) {
                result = defaultHidden;
                if (result == null) {
                    result = computeDefaultHidden();
                    defaultHidden = result;
                }
            }
        }
        return result;
    }

    private boolean[] computeDefaultHidden() {
        Map<Integer, Double> queries = new HashMap<>();
        return computeHidden(newDefaultEnv(queries), queries, null);
    }

    /**
     * The names of the bones hidden in the model's default (battle-mode) form,
     * computed at conversion time from a freshly-built runtime JSON. Used by the
     * camera target solver to exclude hidden variant geometry from its face
     * picks (a hidden variant's face is never captured by RealCamera's probe).
     *
     * The runtime JSON passed here has no "camera" section yet (the solver's
     * output), so compiling it has no RealCamera side effects; the model is
     * thrown away (the runtime one is compiled separately from the cache).
     */
    public static java.util.Set<String> computeDefaultHiddenBoneNames(com.google.gson.JsonObject runtimeJson) {
        try {
            YSMRuntimeModel model = compile("<conversion>", runtimeJson);
            if (model == null) {
                return java.util.Set.of();
            }
            boolean[] hidden = model.defaultHidden();
            java.util.Set<String> out = new java.util.HashSet<>();
            for (int i = 0; i < model.bones.length && i < hidden.length; i++) {
                if (hidden[i]) {
                    out.add(model.bones[i].name);
                }
            }
            return out;
        } catch (Throwable t) {
            return java.util.Set.of();
        }
    }

    /**
     * The names of the bones hidden in the model's default (battle-mode) form,
     * computed from the live runtime model. Used by the bind armature's pivot
     * computation to exclude hidden variant/accessory geometry (a hidden part -
     * e.g. the Yukikaze shipgirl's rigging - must not pollute the segment
     * pivots).
     */
    public java.util.Set<String> defaultHiddenBoneNames() {
        boolean[] hidden = defaultHidden();
        java.util.Set<String> out = new java.util.HashSet<>();
        for (int i = 0; i < bones.length && i < hidden.length; i++) {
            if (hidden[i]) {
                out.add(bones[i].name);
            }
        }
        return out;
    }

    /**
     * @param wheelScales scales of the playing wheel animation, or null. YSM plays it on the
     *                    main layer, between the pre_parallel and the parallel animations,
     *                    which is how a wheel animation brings out a prop the pre_parallel
     *                    scripts collapse.
     */
    private boolean[] computeHidden(Molang.Env env, Map<Integer, Double> queries, float[][] wheelScales) {
        int n = bones.length;
        // evaluate each parallel anim's t=0 scale channels; later anims override
        // earlier ones per bone, mirroring the animator's shared scratch arrays
        float[][] scales = new float[n][];
        boolean wheelApplied = wheelScales == null;
        for (CompiledAnim anim : parallels) {
            if (!wheelApplied && !anim.name.startsWith("pre_parallel")) {
                overlay(scales, wheelScales);
                wheelApplied = true;
            }
            for (CompiledTimeline timeline : anim.timelines) {
                if (timeline.time <= 0) {
                    for (Molang.Expr expr : timeline.code) {
                        expr.eval(env);
                    }
                }
            }
            for (Map.Entry<Integer, CompiledChannels> entry : anim.bones.entrySet()) {
                CompiledChannel channel = entry.getValue().scale;
                if (channel != null) {
                    scales[entry.getKey()] = evalChannelAtZero(channel, env);
                }
            }
        }
        if (!wheelApplied) {
            overlay(scales, wheelScales);
        }
        // Variant controllers come after the parallels, as the controller layer does in YSM.
        for (SettledAnim settled : settleVariantControllers(env, queries)) {
            for (Map.Entry<Integer, CompiledChannels> entry : settled.anim().bones.entrySet()) {
                CompiledChannel channel = entry.getValue().scale;
                if (channel != null) {
                    scales[entry.getKey()] = evalChannelAt(channel, settled.time(), env);
                }
            }
        }
        boolean[] hidden = new boolean[n];
        boolean[] done = new boolean[n];
        float[] eff = new float[n];
        for (int i = 0; i < n; i++) {
            hidden[i] = effectiveScale(i, scales, done, eff, 0) < HIDE_SCALE_EPSILON;
        }
        // Last word to the user: the automatic pass above is a guess about someone
        // else's model, so hidden-bones.txt / bone_overrides/<model>.json can add a
        // bone this mod did not recognise and force back one it hid by mistake.
        YsmBoneOverrides.apply(modelId, bones, hidden);
        return hidden;
    }

    private float effectiveScale(int boneIdx, float[][] scales, boolean[] done, float[] eff, int depth) {
        if (depth > MAX_BONE_DEPTH) {
            throw new IllegalStateException("cyclic or too-deep bone hierarchy in runtime model");
        }
        if (done[boneIdx]) {
            return eff[boneIdx];
        }
        float own = 1.0f;
        if (scales[boneIdx] != null) {
            own = Math.min(scales[boneIdx][0], Math.min(scales[boneIdx][1], scales[boneIdx][2]));
        }
        float parent = bones[boneIdx].parent >= 0
                ? effectiveScale(bones[boneIdx].parent, scales, done, eff, depth + 1)
                : 1.0f;
        eff[boneIdx] = parent * own;
        done[boneIdx] = true;
        return eff[boneIdx];
    }

    static float[] evalChannelAtZero(CompiledChannel channel, Molang.Env env) {
        return evalChannelAt(channel, 0.0f, env);
    }

    /** The channel's value at the last keyframe at or before {@code time} (no interpolation). */
    static float[] evalChannelAt(CompiledChannel channel, float time, Molang.Env env) {
        int idx = 0;
        for (int i = 0; i < channel.times.length; i++) {
            if (channel.times[i] <= time) {
                idx = i;
            }
        }
        Molang.Expr[] axes = channel.post[idx];
        return new float[]{
                (float) axes[0].eval(env),
                (float) axes[1].eval(env),
                (float) axes[2].eval(env)};
    }

    static Molang.Env newDefaultEnv() {
        return newDefaultEnv(Map.of());
    }

    /** The neutral environment; {@code queries} answers first for the queries it holds. */
    static Molang.Env newDefaultEnv(Map<Integer, Double> queries) {
        return new Molang.Env() {
            private final java.util.Map<Integer, Double> vars = new HashMap<>();
            private final java.util.Set<Integer> varSet = new HashSet<>();

            @Override
            public double getVarById(int id) {
                return varSet.contains(id) ? vars.getOrDefault(id, 0.0) : 0.0;
            }

            @Override
            public boolean hasVarById(int id) {
                return varSet.contains(id);
            }

            @Override
            public void setVarById(int id, double value) {
                vars.put(id, value);
                varSet.add(id);
            }

            @Override
            public double getQueryById(int id) {
                Double override = queries.get(id);
                if (override != null) {
                    return override;
                }
                // Neutral query defaults for the model's default form: full health
                // (so damage-driven variants like low-HP bodies collapse away),
                // standing on the ground, idle state, everything else unset.
                // All-zero defaults would evaluate health conditions as "dead"
                // (query.health = 0), leaving low-HP variant geometry visible in
                // the default form rendered during Epic Fight combat animations.
                if (id == Q_HEALTH || id == Q_MAX_HEALTH) {
                    return 20.0;
                }
                if (id == Q_ON_GROUND || id == Q_ALIVE || id == Q_IDLE) {
                    return 1.0;
                }
                return 0.0;
            }

            @Override
            public double callFunction(String name, double[] args, int argCount) {
                // The default-form visibility evaluation must honor math.* calls
                // in scale channels (e.g. math.clamp driving an eye plate's
                // blink scale); returning 0 for every call collapsed those bones
                // and hid the geometry (the sta model's "missing eyes").
                return evalMathFunction(name, args, argCount);
            }

            @Override
            public double callStringFunction(String name, String[] args) {
                return 0.0;
            }
        };
    }

    /**
     * The math.* function set available to the default-form visibility
     * evaluation (mirrors the per-frame animator env in YSMPlayerAnimator).
     * Unknown functions evaluate to 0.
     */
    private static double evalMathFunction(String name, double[] args, int argCount) {
        switch (name) {
            case "math.sin":
                return argCount < 1 ? 0.0 : Math.sin(Math.toRadians(args[0]));
            case "math.cos":
                return argCount < 1 ? 0.0 : Math.cos(Math.toRadians(args[0]));
            case "math.tan":
                return argCount < 1 ? 0.0 : Math.tan(Math.toRadians(args[0]));
            case "math.asin":
                return argCount < 1 ? 0.0 : Math.toDegrees(Math.asin(args[0]));
            case "math.acos":
                return argCount < 1 ? 0.0 : Math.toDegrees(Math.acos(args[0]));
            case "math.atan":
                return argCount < 1 ? 0.0 : Math.toDegrees(Math.atan(args[0]));
            case "math.atan2":
                return argCount < 2 ? 0.0 : Math.toDegrees(Math.atan2(args[0], args[1]));
            case "math.abs":
                return argCount < 1 ? 0.0 : Math.abs(args[0]);
            case "math.floor":
                return argCount < 1 ? 0.0 : Math.floor(args[0]);
            case "math.ceil":
                return argCount < 1 ? 0.0 : Math.ceil(args[0]);
            case "math.round":
                return argCount < 1 ? 0.0 : Math.round(args[0]);
            case "math.trunc":
                return argCount < 1 ? 0.0 : (long) (args[0] >= 0 ? Math.floor(args[0]) : Math.ceil(args[0]));
            case "math.sqrt":
                return argCount < 1 ? 0.0 : args[0] < 0 ? 0 : Math.sqrt(args[0]);
            case "math.pow":
                return argCount < 2 ? 0.0 : Math.pow(args[0], args[1]);
            case "math.exp":
                return argCount < 1 ? 0.0 : Math.exp(args[0]);
            case "math.ln":
            case "math.log":
                return argCount < 1 ? 0.0 : args[0] <= 0 ? 0 : Math.log(args[0]);
            case "math.lerp":
                return argCount < 3 ? 0.0 : args[0] + (args[1] - args[0]) * args[2];
            case "math.min":
                return argCount < 1 ? 0.0 : argCount < 2 ? args[0] : Math.min(args[0], args[1]);
            case "math.max":
                return argCount < 1 ? 0.0 : argCount < 2 ? args[0] : Math.max(args[0], args[1]);
            case "math.clamp":
                return argCount < 3 ? 0.0 : Math.max(args[1], Math.min(args[2], args[0]));
            case "math.mod":
                return argCount < 2 ? 0.0 : args[1] == 0 ? 0 : args[0] % args[1];
            case "math.pi":
                return Math.PI;
            case "math.sign":
                return argCount < 1 ? 0.0 : Math.signum(args[0]);
            default:
                return 0.0;
        }
    }

    private static final int Q_HEALTH = Molang.idOf("query.health");
    private static final int Q_MAX_HEALTH = Molang.idOf("query.max_health");
    private static final int Q_ON_GROUND = Molang.idOf("query.is_on_ground");
    private static final int Q_ALIVE = Molang.idOf("query.is_alive");
    private static final int Q_IDLE = Molang.idOf("ctrl.idle");

    private static void overlay(float[][] target, float[][] source) {
        for (int i = 0; i < target.length && i < source.length; i++) {
            if (source[i] != null) {
                target[i] = source[i];
            }
        }
    }

    // ------------------------------------------------------------------
    // Wheel animation props (battle mode)
    // ------------------------------------------------------------------

    /**
     * The prop channels of each wheel animation (see EFMeshJsonWriter#wheelPropSection),
     * by animation name. Set once by compile.
     */
    Map<String, ScriptAnim> wheelAnims = Map.of();
    /** Per bone: no directly mapped bone at or below it. Set once by compile. */
    boolean[] accessoryBones = new boolean[0];

    /** One frame of a playing wheel animation's props. */
    static final class WheelSample {
        /** Per bone, for the visibility pass: 0 or 1 by whether the sampled scale collapses it. */
        final float[][] visibilityScales;
        /** Per accessory bone: the sampled position (pixels), rotation (degrees), scale. */
        final float[][] positions;
        final float[][] rotations;
        final float[][] scales;
        /** Identifies {@link #visibilityScales} for the hidden-mask cache. */
        long visibilityKey;

        WheelSample(int count) {
            visibilityScales = new float[count][];
            positions = new float[count][];
            rotations = new float[count][];
            scales = new float[count][];
        }
    }

    private static final float[] SCALE_SHOWN = {1.0f, 1.0f, 1.0f};
    private static final float[] SCALE_COLLAPSED = {0.0f, 0.0f, 0.0f};
    private static final int Q_ANIM_TIME = Molang.queryIdOf("query.anim_time");
    private static final int Q_PLAYING_EXTRA = Molang.queryIdOf("ctrl.playing_extra_animation");

    private WheelSample sampleWheel(Player player, java.util.Map<String, Float> values, float partialTick) {
        if (wheelAnims.isEmpty()) {
            return null;
        }
        com.ysmef.compat.animation.YsmActiveWheels.Active active =
                com.ysmef.compat.animation.YsmActiveWheels.of(player);
        ScriptAnim anim = active == null ? null : wheelAnims.get(active.animation());
        if (anim == null) {
            return null;
        }
        float elapsed = Math.max(0.0f, (player.tickCount - active.startTick() + partialTick) / 20.0f);
        return sampleWheel(anim, wheelTime(anim, elapsed), values);
    }

    /** Where in the animation {@code elapsed} seconds of playback land. */
    static float wheelTime(ScriptAnim anim, float elapsed) {
        float length = anim.length;
        if (!(length > 0.0f) || !Float.isFinite(length)) {
            return elapsed;
        }
        return anim.loop == ScriptAnim.LOOP_REPEAT ? elapsed % length : Math.min(elapsed, length);
    }

    /** Package-visible for tests: the props of {@code anim} at time {@code t}. */
    WheelSample sampleWheel(ScriptAnim anim, float t, java.util.Map<String, Float> values) {
        Map<Integer, Double> queries = new HashMap<>();
        queries.put(Q_ANIM_TIME, (double) t);
        queries.put(Q_PLAYING_EXTRA, 1.0);
        Molang.Env env = newStaticEnv(values, queries);
        com.ysmef.compat.model.YsmWheelSampler.fireTimelines(anim, t, new int[anim.timelines.size()], env);
        WheelSample sample = new WheelSample(bones.length);
        long key = anim.name == null ? 0L : anim.name.hashCode();
        for (Map.Entry<String, ScriptAnim.BoneChannels> entry : anim.bones.entrySet()) {
            Integer index = boneIndex.get(entry.getKey());
            if (index == null) {
                continue;
            }
            ScriptAnim.BoneChannels channels = entry.getValue();
            boolean accessory = index < accessoryBones.length && accessoryBones[index];
            if (channels.scale != null) {
                float[] scale = new float[3];
                com.ysmef.compat.model.YsmWheelSampler.evalChannel(channels.scale, t, env, scale);
                boolean collapsed = Math.min(scale[0], Math.min(scale[1], scale[2])) < HIDE_SCALE_EPSILON;
                sample.visibilityScales[index] = collapsed ? SCALE_COLLAPSED : SCALE_SHOWN;
                key = key * 31L + (index * 2L + (collapsed ? 0L : 1L));
                if (accessory && !collapsed) {
                    sample.scales[index] = scale;
                }
            }
            if (accessory && channels.position != null) {
                float[] position = new float[3];
                com.ysmef.compat.model.YsmWheelSampler.evalChannel(channels.position, t, env, position);
                sample.positions[index] = position;
            }
            if (accessory && channels.rotation != null) {
                float[] rotation = new float[3];
                com.ysmef.compat.model.YsmWheelSampler.evalChannel(channels.rotation, t, env, rotation);
                sample.rotations[index] = rotation;
            }
        }
        sample.visibilityKey = key;
        return sample;
    }

    private static Map<String, ScriptAnim> compileWheelAnims(JsonObject root) {
        if (!root.has("wheel") || !root.get("wheel").isJsonObject()) {
            return Map.of();
        }
        Map<String, ScriptAnim> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("wheel").entrySet()) {
            try {
                out.put(entry.getKey(), ScriptJson.animationsFromJson(entry.getKey(), entry.getValue().getAsJsonObject()));
            } catch (Exception e) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipped broken wheel prop animation '{}': {}",
                        entry.getKey(), e.toString());
            }
        }
        return out;
    }

    private static boolean[] accessoryBonesOf(BoneRt[] bones) {
        boolean[] holdsMapped = new boolean[bones.length];
        for (int i = 0; i < bones.length; i++) {
            if (!bones[i].mapped) {
                continue;
            }
            // bones[] is not guaranteed parent-first: walk up from every mapped bone
            for (int b = i, depth = 0; b >= 0 && !holdsMapped[b] && depth <= MAX_BONE_DEPTH; b = bones[b].parent, depth++) {
                holdsMapped[b] = true;
            }
        }
        boolean[] accessory = new boolean[bones.length];
        for (int i = 0; i < bones.length; i++) {
            accessory[i] = !holdsMapped[i];
        }
        return accessory;
    }

    // ------------------------------------------------------------------
    // Variant controllers (battle mode)
    // ------------------------------------------------------------------

    /**
     * An animation controller that switches a variant on a model variable, compiled for
     * static settling. Epic Fight battle mode runs no controller, so a transformation the
     * user toggles (state "closed" collapses the wings, state "open" poses them) would
     * otherwise show neither form.
     */
    static final class VariantController {
        String name;
        String initial;
        final Map<String, VariantState> states = new LinkedHashMap<>();
    }

    static final class VariantState {
        final List<CompiledAnim> animations = new ArrayList<>();
        /** Per animation: its blend condition, or null when it always plays. */
        final List<Molang.Expr> animationConditions = new ArrayList<>();
        final List<String> targets = new ArrayList<>();
        final List<Molang.Expr> conditions = new ArrayList<>();
    }

    /** An animation of a settled controller state and the time its resting pose is read at. */
    record SettledAnim(CompiledAnim anim, float time) {}

    /** Set once by compile, before the model is published. */
    List<VariantController> variantControllers = List.of();
    /** {@link #STATIC_QUERIES} the static scripts read; set once by compile. */
    Set<String> staticQueryNames = Set.of();

    private static final int Q_ANY_FINISHED = Molang.queryIdOf("query.any_animation_finished");
    private static final int Q_ALL_FINISHED = Molang.queryIdOf("query.all_animations_finished");
    private static final int MAX_SETTLE_STEPS = 32;

    /**
     * The animations every variant controller plays once it has come to rest for the
     * current inputs. Starting at the initial state, the first true transition is taken
     * until none is; a state's one-shot animations count as finished, so a transient
     * "opening" state passes on to the held "open" one. A cycle stops at the state that
     * closes it.
     */
    List<SettledAnim> settleVariantControllers(Molang.Env env, Map<Integer, Double> queries) {
        if (variantControllers.isEmpty()) {
            return List.of();
        }
        List<SettledAnim> out = new ArrayList<>();
        for (VariantController controller : variantControllers) {
            VariantState state = settle(controller, env, queries);
            if (state == null) {
                continue;
            }
            for (int i = 0; i < state.animations.size(); i++) {
                Molang.Expr condition = state.animationConditions.get(i);
                if (condition != null && condition.eval(env) == 0.0) {
                    continue;
                }
                CompiledAnim anim = state.animations.get(i);
                float time = restingTime(anim);
                if (time >= 0.0f) {
                    out.add(new SettledAnim(anim, time));
                }
            }
        }
        queries.remove(Q_ANY_FINISHED);
        queries.remove(Q_ALL_FINISHED);
        return out;
    }

    private static VariantState settle(VariantController controller, Molang.Env env, Map<Integer, Double> queries) {
        String current = controller.states.containsKey(controller.initial) ? controller.initial
                : controller.states.keySet().stream().findFirst().orElse(null);
        Set<String> visited = new HashSet<>();
        for (int step = 0; current != null && step < MAX_SETTLE_STEPS; step++) {
            VariantState state = controller.states.get(current);
            if (!visited.add(current)) {
                return state;
            }
            boolean any = false;
            boolean all = !state.animations.isEmpty();
            for (CompiledAnim anim : state.animations) {
                boolean finishes = Float.isFinite(anim.length) && anim.length > 0.0f
                        && anim.loop != ScriptAnim.LOOP_REPEAT;
                any |= finishes;
                all &= finishes;
            }
            queries.put(Q_ANY_FINISHED, any ? 1.0 : 0.0);
            queries.put(Q_ALL_FINISHED, all ? 1.0 : 0.0);
            String next = null;
            for (int i = 0; i < state.targets.size(); i++) {
                Molang.Expr condition = state.conditions.get(i);
                if (condition != null && condition.eval(env) != 0.0
                        && controller.states.containsKey(state.targets.get(i))) {
                    next = state.targets.get(i);
                    break;
                }
            }
            if (next == null) {
                return state;
            }
            current = next;
        }
        return current == null ? null : controller.states.get(current);
    }

    /**
     * Where a settled animation rests: a looping or endless one at its first frame, a
     * held one at its last, and a one-shot animation nowhere (-1), since it has ended.
     */
    private static float restingTime(CompiledAnim anim) {
        if (!Float.isFinite(anim.length) || anim.length <= 0.0f || anim.loop == ScriptAnim.LOOP_REPEAT) {
            return 0.0f;
        }
        return anim.loop == ScriptAnim.LOOP_HOLD ? anim.length : -1.0f;
    }

    private static List<VariantController> compileVariantControllers(JsonObject root, Map<String, CompiledAnim> anims) {
        if (!root.has("controllers") || !root.get("controllers").isJsonArray()) {
            return List.of();
        }
        List<VariantController> out = new ArrayList<>();
        for (JsonElement element : root.getAsJsonArray("controllers")) {
            try {
                com.ysmef.compat.ysm.script.ScriptController source =
                        com.ysmef.compat.ysm.script.ScriptController.fromJson(element.getAsJsonObject());
                VariantController controller = new VariantController();
                controller.name = source.name;
                controller.initial = source.initialState;
                for (Map.Entry<String, com.ysmef.compat.ysm.script.ScriptController.State> entry
                        : source.states.entrySet()) {
                    VariantState state = new VariantState();
                    for (com.ysmef.compat.ysm.script.ScriptController.Played played : entry.getValue().animations) {
                        CompiledAnim anim = anims.get(played.animation());
                        if (anim != null) {
                            state.animations.add(anim);
                            state.animationConditions.add(played.condition().isBlank()
                                    ? null : Molang.compile(played.condition()));
                        }
                    }
                    for (com.ysmef.compat.ysm.script.ScriptController.Transition transition
                            : entry.getValue().transitions) {
                        state.targets.add(transition.target());
                        state.conditions.add(transition.condition().isBlank()
                                ? null : Molang.compile(transition.condition()));
                    }
                    controller.states.put(entry.getKey(), state);
                }
                out.add(controller);
            } catch (Exception e) {
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipped broken variant controller: {}", e.toString());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Loading / compilation
    // ------------------------------------------------------------------

    private static final Map<String, YSMRuntimeModel> CACHE = new HashMap<>();

    /** Model -> in-flight compile ticket; invalidation revokes the ticket. */
    private static final Map<String, Object> PRELOADING = new ConcurrentHashMap<>();

    /**
     * Models whose runtime JSON compilation failed. Failed compiles are not cached as
     * null, but retrying every frame would cause repeated disk reads and log spam on
     * the render thread; this map stores the next nanoTime at which a retry is allowed.
     */
    private static final Map<String, Long> FAILED_UNTIL = new ConcurrentHashMap<>();

    private static final long RETRY_DELAY_NANOS = 10L * 1_000_000_000L;

    /** Incremented on invalidateAll: stale background compiles drop their results. */
    private static final java.util.concurrent.atomic.AtomicInteger RELOAD_GENERATION = new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Told about every compiled model that carries a camera target (the RealCamera bridge
     * registers its bind target from it). A listener rather than a call: the realcamera package
     * reads compiled models, so this package cannot import it back. Set at client setup, before
     * any model compiles; null (nobody listening) until then.
     */
    private static volatile java.util.function.BiConsumer<String, CameraTarget> cameraTargetListener;

    public static void setCameraTargetListener(java.util.function.BiConsumer<String, CameraTarget> listener) {
        cameraTargetListener = listener;
    }

    /**
     * Get the compiled runtime model for a YSM model id, or null if unavailable.
     *
     * No per-call disk stat: staleness is handled explicitly by the caller.
     * YSMMeshLibrary calls {@link #invalidate(String)} after (re)converting a
     * model, and the reload paths call {@link #invalidateAll()}; without those
     * the compiled model is cached for the session. (Previously the file mtime
     * was re-read on every call - a disk stat per player per frame.)
     *
     * The compile normally runs on a background thread ({@link #preload(String)},
     * started when the mesh is registered); while it is in flight this returns
     * null so the render thread never blocks on the compile, and the caller
     * renders the un-evaluated fallback for a few frames instead of hitching.
     */
    public static YSMRuntimeModel get(String modelId) {
        synchronized (CACHE) {
            if (CACHE.containsKey(modelId)) {
                return CACHE.get(modelId);
            }
        }
        if (PRELOADING.containsKey(modelId)) {
            return null;
        }
        Long retryAt = FAILED_UNTIL.get(modelId);
        if (retryAt != null && System.nanoTime() < retryAt) {
            return null;
        }
        return loadAndCache(modelId);
    }

    /**
     * Background preload: compile the runtime model off the render thread.
     * Called after conversion and cache restoration,
     * so the first draw finds the compiled model instead of compiling inline.
     *
     * Deduplicated via {@link #PRELOADING}; the result is only cached when the
     * task is still the current one (reloads/re-conversions drop stale results,
     * the next {@link #get} then compiles synchronously as the fallback).
     */
    /** Mark the model as preloading before a worker is queued. */
    public static void preloadAsync(String modelId, java.util.concurrent.Executor executor) {
        PreloadJob job = beginPreload(modelId);
        if (job == null) {
            return;
        }
        try {
            executor.execute(() -> runPreload(modelId, job));
        } catch (RuntimeException e) {
            synchronized (CACHE) {
                PRELOADING.remove(modelId, job.ticket());
            }
            throw e;
        }
    }

    private record PreloadJob(Object ticket, int generation) {}

    private static PreloadJob beginPreload(String modelId) {
        Object ticket = new Object();
        synchronized (CACHE) {
            if (CACHE.containsKey(modelId) || PRELOADING.putIfAbsent(modelId, ticket) != null) {
                return null;
            }
            return new PreloadJob(ticket, RELOAD_GENERATION.get());
        }
    }

    private static void runPreload(String modelId, PreloadJob job) {
        synchronized (CACHE) {
            if (PRELOADING.get(modelId) != job.ticket()
                    || job.generation() != RELOAD_GENERATION.get()) {
                return;
            }
        }
        try {
            YSMRuntimeModel model = loadAndCompile(modelId);
            synchronized (CACHE) {
                // The same lock guards publication and invalidation: a revoked
                // ticket can never put an old model back after invalidate().
                if (PRELOADING.remove(modelId, job.ticket())
                        && job.generation() == RELOAD_GENERATION.get()) {
                    if (model != null) {
                        CACHE.put(modelId, model);
                        FAILED_UNTIL.remove(modelId);
                    } else {
                        // A later lookup may retry once the output is available.
                        FAILED_UNTIL.put(modelId, System.nanoTime() + RETRY_DELAY_NANOS);
                    }
                }
            }
        } catch (Throwable t) {
            synchronized (CACHE) {
                if (PRELOADING.remove(modelId, job.ticket())
                        && job.generation() == RELOAD_GENERATION.get()) {
                    FAILED_UNTIL.put(modelId, System.nanoTime() + RETRY_DELAY_NANOS);
                }
            }
        }
    }

    private static YSMRuntimeModel loadAndCache(String modelId) {
        synchronized (CACHE) {
            if (CACHE.containsKey(modelId)) {
                return CACHE.get(modelId);
            }
            // A preload may have been claimed after get() checked the map.
            if (PRELOADING.containsKey(modelId)) {
                return null;
            }
            YSMRuntimeModel model = loadAndCompile(modelId);
            if (model != null) {
                CACHE.put(modelId, model);
                FAILED_UNTIL.remove(modelId);
            } else {
                FAILED_UNTIL.put(modelId, System.nanoTime() + RETRY_DELAY_NANOS);
            }
            return model;
        }
    }

    private static YSMRuntimeModel loadAndCompile(String modelId) {
        Path file = GeneratedPack.runtimeFile(GeneratedPack.meshIdOf(modelId));
        try {
            String json = Files.readString(file);
            return compile(modelId, JsonParser.parseString(json).getAsJsonObject());
        } catch (Exception e) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: failed to load runtime model '{}': {}", modelId, e.toString());
            return null;
        }
    }

    /** Forget one cached runtime model (called after its mesh was (re)converted). */
    public static void invalidate(String modelId) {
        synchronized (CACHE) {
            CACHE.remove(modelId);
            PRELOADING.remove(modelId);
            FAILED_UNTIL.remove(modelId);
        }
    }

    /** Forget all cached runtime models (called when meshes are regenerated). */
    public static void invalidateAll() {
        synchronized (CACHE) {
            RELOAD_GENERATION.incrementAndGet();
            CACHE.clear();
            PRELOADING.clear();
            FAILED_UNTIL.clear();
        }
    }

    private static YSMRuntimeModel compile(String modelId, JsonObject root) {
        // bones
        JsonArray bonesArr = root.getAsJsonArray("bones");
        Map<String, BoneRt> byName = new LinkedHashMap<>();
        Map<String, String> parentNames = new HashMap<>();
        if (bonesArr != null) {
            for (JsonElement el : bonesArr) {
                JsonObject obj = el.getAsJsonObject();
                BoneRt bone = new BoneRt();
                bone.name = obj.get("name").getAsString();
                JsonArray pivot = obj.getAsJsonArray("pivot");
                bone.px = pivot.get(0).getAsFloat();
                bone.py = pivot.get(1).getAsFloat();
                bone.pz = pivot.get(2).getAsFloat();
                JsonArray rot = obj.getAsJsonArray("rot");
                bone.rx = rot.get(0).getAsFloat();
                bone.ry = rot.get(1).getAsFloat();
                bone.rz = rot.get(2).getAsFloat();
                bone.joint = obj.get("joint").getAsInt();
                bone.mapped = obj.has("mapped") && obj.get("mapped").getAsBoolean();
                parentNames.put(bone.name, obj.has("parent") ? obj.get("parent").getAsString() : "");
                byName.put(bone.name, bone);
            }
        }
        // resolve parents and compute bind transforms
        Map<String, Integer> boneIndex = new HashMap<>();
        List<BoneRt> boneList = new ArrayList<>(byName.values());
        Map<String, Integer> nameToListIdx = new HashMap<>();
        for (int i = 0; i < boneList.size(); i++) {
            nameToListIdx.put(boneList.get(i).name, i);
        }
        for (int i = 0; i < boneList.size(); i++) {
            BoneRt bone = boneList.get(i);
            String parentName = parentNames.getOrDefault(bone.name, "");
            Integer parentIdx = parentName.isEmpty() ? null : nameToListIdx.get(parentName);
            bone.parent = parentIdx != null ? parentIdx : -1;
            boneIndex.put(bone.name, i);
            computeBindLocal(bone);
        }
        BoneRt[] bones = boneList.toArray(new BoneRt[0]);
        for (int i = 0; i < bones.length; i++) {
            computeBindWorld(bones, i, 0);
            bones[i].bindWorldInv.set(bones[i].bindWorld).invert();
        }

        // animations
        List<CompiledAnim> parallels = new ArrayList<>();
        Map<String, CompiledAnim> states = new HashMap<>();
        Map<String, ScriptAnim> authoredAnims = new HashMap<>();
        Map<String, CompiledAnim> conditions = new HashMap<>();
        Set<String> brokenAnims = new HashSet<>();
        Map<String, CompiledAnim> compiledByName = new HashMap<>();
        JsonObject anims = root.has("animations") ? root.getAsJsonObject("animations") : null;
        int nextChannelId = 0;
        if (anims != null) {
            for (Map.Entry<String, JsonElement> entry : anims.entrySet()) {
                String name = entry.getKey();
                try {
                    ScriptAnim authored = ScriptJson.animationsFromJson(name, entry.getValue().getAsJsonObject());
                    CompiledAnim anim = compileAnim(authored, boneIndex);
                    // The source is kept as well as the compiled form: an authored physics animation
                    // is its expressions, and they are gone once it is compiled.
                    authoredAnims.put(name, authored);
                    compiledByName.put(name, anim);
                    if (name.startsWith("pre_parallel") || name.startsWith("parallel")) {
                        parallels.add(anim);
                    } else if (isConditionAnim(name)) {
                        conditions.put(name, anim);
                    } else {
                        states.put(name, anim);
                    }
                    nextChannelId = assignChannelIds(anim, nextChannelId);
                } catch (Exception e) {
                    // One broken molang animation must not disable variant visibility
                    // for the whole model (that would render every variant at once).
                    if (brokenAnims.add(name)) {
                        YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipped broken runtime animation '{}': {}", name, e.toString());
                    }
                }
            }
        }
        // pre_parallel* first, then parallel*, each in numeric order
        parallels.sort(Comparator.comparing((CompiledAnim a) -> a.name.startsWith("pre_parallel") ? 0 : 1)
                .thenComparing(a -> a.name));
        CameraTarget cameraTarget = parseCameraTarget(root);
        float[] scale = parseModelScale(root);
        YSMRuntimeModel model = new YSMRuntimeModel(modelId, bones, boneIndex, parallels, states, conditions, authoredAnims,
                collectModelVariableNames(root), nextChannelId, cameraTarget,
                YsmPhysicsBinding.fromJson(root.get("physics")), root.get("physics"), scale[0], scale[1]);
        model.variantControllers = compileVariantControllers(root, compiledByName);
        model.staticQueryNames = collectStaticQueryNames(root);
        model.wheelAnims = compileWheelAnims(root);
        model.accessoryBones = accessoryBonesOf(bones);
        java.util.function.BiConsumer<String, CameraTarget> listener = cameraTargetListener;
        if (cameraTarget != null && listener != null) {
            listener.accept(modelId, cameraTarget);
        }
        return model;
    }

    /**
     * The optional {@code "scale": [width, height]} section written by EFMeshJsonWriter.
     *
     * <p>Falls back to YSM's own 0.7 when absent, which is the value every runtime JSON
     * written before this field existed was produced with - so an older cache file keeps
     * working instead of silently giving the physics pivots that are 1/0.7 too large.
     */
    private static float[] parseModelScale(JsonObject root) {
        float[] fallback = {DEFAULT_MODEL_SCALE, DEFAULT_MODEL_SCALE};
        if (!root.has("scale") || !root.get("scale").isJsonArray()) {
            return fallback;
        }
        try {
            JsonArray array = root.getAsJsonArray("scale");
            if (array.size() < 2) {
                return fallback;
            }
            float width = array.get(0).getAsFloat();
            float height = array.get(1).getAsFloat();
            if (!Float.isFinite(width) || width <= 0.0F || !Float.isFinite(height) || height <= 0.0F) {
                return fallback;
            }
            return new float[]{width, height};
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** The optional "camera" section written by EFMeshJsonWriter (RealCamera bind target). */
    private static CameraTarget parseCameraTarget(JsonObject root) {        if (!root.has("camera") || !root.get("camera").isJsonObject()) {
            return null;
        }
        try {
            JsonObject camera = root.getAsJsonObject("camera");
            return new CameraTarget(
                    camera.get("posU").getAsFloat(), camera.get("posV").getAsFloat(),
                    camera.get("forwardU").getAsFloat(), camera.get("forwardV").getAsFloat(),
                    camera.get("upwardU").getAsFloat(), camera.get("upwardV").getAsFloat(),
                    camera.has("roll") ? camera.get("roll").getAsFloat() : 90.0f,
                    camera.has("eyesX") ? camera.get("eyesX").getAsFloat() : 0.0f,
                    camera.has("eyesY") ? camera.get("eyesY").getAsFloat() : 0.0f,
                    camera.has("eyesZ") ? camera.get("eyesZ").getAsFloat() : 0.0f,
                    camera.has("normalX") ? camera.get("normalX").getAsFloat() : 0.0f,
                    camera.has("normalY") ? camera.get("normalY").getAsFloat() : 0.0f,
                    camera.has("normalZ") ? camera.get("normalZ").getAsFloat() : -1.0f,
                    camera.has("upX") ? camera.get("upX").getAsFloat() : 0.0f,
                    camera.has("upY") ? camera.get("upY").getAsFloat() : 1.0f,
                    camera.has("upZ") ? camera.get("upZ").getAsFloat() : 0.0f);
        } catch (Exception e) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: skipped broken camera section of runtime model: {}", e.toString());
            return null;
        }
    }

    /** Extract variables used by the scripts evaluated for static visibility. */
    private static Set<String> collectModelVariableNames(JsonObject root) {
        return collectStaticNames(root, java.util.regex.Pattern.compile(
                "\\b(?:v|variable)\\.[A-Za-z_][A-Za-z0-9_.]*", java.util.regex.Pattern.CASE_INSENSITIVE));
    }

    /** The {@link #STATIC_QUERIES} read by the scripts evaluated for static visibility. */
    private static Set<String> collectStaticQueryNames(JsonObject root) {
        Set<String> names = collectStaticNames(root, java.util.regex.Pattern.compile("\\bysm\\.has_[a-z_]+"));
        names.retainAll(STATIC_QUERIES);
        return names;
    }

    /**
     * Every match of {@code pattern} in the static scripts: the parallels, the variant
     * controllers' conditions, and the animations those controllers play.
     */
    private static Set<String> collectStaticNames(JsonObject root, java.util.regex.Pattern pattern) {
        Set<String> names = new HashSet<>();
        java.util.ArrayDeque<JsonElement> queue = new java.util.ArrayDeque<>();
        JsonObject animations = root.has("animations") && root.get("animations").isJsonObject()
                ? root.getAsJsonObject("animations") : null;
        if (animations == null) return names;
        Set<String> controllerAnims = new HashSet<>();
        if (root.has("controllers") && root.get("controllers").isJsonArray()) {
            for (JsonElement controller : root.getAsJsonArray("controllers")) {
                queue.add(controller);
                try {
                    for (com.ysmef.compat.ysm.script.ScriptController.State state
                            : com.ysmef.compat.ysm.script.ScriptController.fromJson(controller.getAsJsonObject()).states.values()) {
                        for (com.ysmef.compat.ysm.script.ScriptController.Played played : state.animations) {
                            controllerAnims.add(played.animation());
                        }
                    }
                } catch (RuntimeException ignored) {
                    // compileVariantControllers reports the broken controller
                }
            }
        }
        for (Map.Entry<String, JsonElement> entry : animations.entrySet()) {
            if (entry.getKey().startsWith("pre_parallel") || entry.getKey().startsWith("parallel")
                    || controllerAnims.contains(entry.getKey())) {
                queue.add(entry.getValue());
            }
        }
        while (!queue.isEmpty()) {
            JsonElement element = queue.poll();
            if (element.isJsonObject()) {
                for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                    queue.add(entry.getValue());
                }
            } else if (element.isJsonArray()) {
                for (JsonElement child : element.getAsJsonArray()) {
                    queue.add(child);
                }
            } else if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                java.util.regex.Matcher matcher = pattern.matcher(element.getAsString());
                while (matcher.find()) {
                    names.add(matcher.group());
                }
            }
        }
        return names;
    }

    /**
     * Assign sequential channel ids to every keyframe channel of an animation
     * (rot/pos/scale per animated bone). Ids are unique per model and index the
     * per-animator incremental keyframe cursors (see YSMPlayerAnimator).
     */
    private static int assignChannelIds(CompiledAnim anim, int nextId) {
        for (CompiledChannels channels : anim.bones.values()) {
            if (channels.rot != null) {
                channels.rot.channelId = nextId++;
            }
            if (channels.pos != null) {
                channels.pos.channelId = nextId++;
            }
            if (channels.scale != null) {
                channels.scale.channelId = nextId++;
            }
        }
        return nextId;
    }

    private static boolean isConditionAnim(String name) {
        return name.startsWith("hold_mainhand:") || name.startsWith("hold_offhand:")
                || name.startsWith("use_mainhand:") || name.startsWith("use_offhand:")
                || name.startsWith("vehicle$");
    }

    private static void computeBindLocal(BoneRt bone) {
        bone.bindLocal.translation(bone.px, bone.py, bone.pz)
                .rotateZ(bone.rz).rotateY(bone.ry).rotateX(bone.rx)
                .translate(-bone.px, -bone.py, -bone.pz);
        bone.bindLocalInv.set(bone.bindLocal).invert();
    }

    private static void computeBindWorld(BoneRt[] bones, int i, int depth) {
        if (depth > MAX_BONE_DEPTH) {
            throw new IllegalStateException("cyclic or too-deep bone hierarchy in runtime model");
        }
        BoneRt bone = bones[i];
        if (bone.parent >= 0) {
            computeBindWorld(bones, bone.parent, depth + 1);
            bone.bindWorld.set(bones[bone.parent].bindWorld).mul(bone.bindLocal);
        } else {
            bone.bindWorld.set(bone.bindLocal);
        }
    }

    // ------------------------------------------------------------------
    // Animation compilation
    // ------------------------------------------------------------------

    public static final class CompiledAnim {
        public String name;
        public int loop;
        public float length;
        public Map<Integer, CompiledChannels> bones = new HashMap<>();
        public CompiledTimeline[] timelines = new CompiledTimeline[0];
    }

    public static final class CompiledChannels {
        public CompiledChannel rot, pos, scale;
    }

    public static final class CompiledChannel {
        public int channelId;
        public float[] times;
        public int[] lerps;
        public Molang.Expr[][] post;   // [key][axis]
        public Molang.Expr[][] pre;    // [key][axis], nullable per key
    }

    public static final class CompiledTimeline {
        public float time;
        public Molang.Expr[] code;
    }

    private static CompiledAnim compileAnim(ScriptAnim src, Map<String, Integer> boneIndex) {
        CompiledAnim anim = new CompiledAnim();
        anim.name = src.name;
        anim.loop = src.loop;
        anim.length = src.length;
        for (Map.Entry<String, ScriptAnim.BoneChannels> entry : src.bones.entrySet()) {
            Integer idx = boneIndex.get(entry.getKey());
            if (idx == null) {
                continue;
            }
            CompiledChannels ch = new CompiledChannels();
            ch.rot = compileChannel(entry.getValue().rotation);
            ch.pos = compileChannel(entry.getValue().position);
            ch.scale = compileChannel(entry.getValue().scale);
            anim.bones.put(idx, ch);
        }
        if (!src.timelines.isEmpty()) {
            anim.timelines = new CompiledTimeline[src.timelines.size()];
            for (int i = 0; i < src.timelines.size(); i++) {
                ScriptAnim.Timeline tl = src.timelines.get(i);
                CompiledTimeline ct = new CompiledTimeline();
                ct.time = tl.time;
                ct.code = new Molang.Expr[tl.code.length];
                for (int j = 0; j < tl.code.length; j++) {
                    ct.code[j] = Molang.compile(tl.code[j]);
                }
                anim.timelines[i] = ct;
            }
        }
        return anim;
    }

    private static CompiledChannel compileChannel(ScriptAnim.Channel src) {
        if (src == null || src.keys.isEmpty()) {
            return null;
        }
        CompiledChannel ch = new CompiledChannel();
        int n = src.keys.size();
        ch.times = new float[n];
        ch.lerps = new int[n];
        ch.post = new Molang.Expr[n][];
        ch.pre = new Molang.Expr[n][];
        for (int i = 0; i < n; i++) {
            ScriptAnim.Key key = src.keys.get(i);
            ch.times[i] = key.time;
            ch.lerps[i] = key.lerp;
            ch.post[i] = compileValue(key.post);
            ch.pre[i] = key.pre != null ? compileValue(key.pre) : null;
        }
        return ch;
    }

    private static Molang.Expr[] compileValue(ScriptAnim.Value value) {
        Molang.Expr[] axes = new Molang.Expr[3];
        for (int i = 0; i < 3; i++) {
            if (value.expr[i] != null) {
                axes[i] = Molang.compile(value.expr[i]);
            } else {
                double n = value.num[i];
                axes[i] = env -> n;
            }
        }
        return axes;
    }
}


