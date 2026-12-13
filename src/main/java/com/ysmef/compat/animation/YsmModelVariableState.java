package com.ysmef.compat.animation;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.access.YSMModelAccess;
import com.ysmef.compat.access.YsmModelVariableReader;
import com.ysmef.compat.ysm.YsmModelPackage;
import com.ysmef.compat.ysm.script.Molang;
import com.ysmef.compat.ysm.script.ScriptAnim;
import net.minecraft.world.entity.player.Player;

import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Client-side shadow of model variables changed by YSM's wheel and configuration UI.
 *
 * YSM's own script evaluator is not advanced while its renderer is replaced by
 * Epic Fight in battle mode. Wheel timelines and roulette controls may assign
 * both v.roaming.* and ordinary v.* values without those assignments reaching
 * YSM's animation processor. This tracker replays the assignments in order and
 * keeps one model-scoped snapshot of the assigned values per player.
 *
 * The snapshot only stands in for YSM while YSM is behind: YSM's own storage is the
 * truth, and the value its UI shows. An assignment is dropped as soon as YSM's storage
 * holds the same value, or as soon as YSM's storage changes on its own (a server echo,
 * a reset, YSM catching up with an older queued assignment). Without that, a captured
 * value could outlive YSM's: the screen would show 0, a drag "to 0" would change
 * nothing and fire nothing, and the model would keep the other outfit.
 */
public final class YsmModelVariableState {

    /**
     * Immutable snapshots only: every published value is an unmodifiable map, so
     * the render thread can iterate it while the pool publishes a replacement.
     */
    private record ModelVars(String modelId, Map<String, Float> values) {}

    private static final Map<UUID, ModelVars> PLAYER_VARS = new ConcurrentHashMap<>();
    private static final java.util.Set<String> FIRST_CAPTURE_LOGGED = ConcurrentHashMap.newKeySet();
    private static final Pattern VARIABLE_NAME = Pattern.compile(
            "\\b(?:v|variable)\\.[A-Za-z_][A-Za-z0-9_.]*", Pattern.CASE_INSENSITIVE);
    /** Bumped on world leave; in-flight tasks of the old world discard their results. */
    private static final java.util.concurrent.atomic.AtomicLong GENERATION =
            new java.util.concurrent.atomic.AtomicLong();

    /**
     * Variable evaluations run on this single-threaded daemon pool: the wheel
     * path used to load the whole model package (file read + decrypt + parse)
     * synchronously on the client tick thread, hitching the tick. The
     * single-threaded executor also serializes all per-player updates in
     * submission order, so rapid wheel clicks can no longer compute two
     * updates from the same stale base state (each task reads the snapshot
     * published by the previous task). Results are published as immutable
     * snapshots directly from the pool; readers never race a clear+putAll.
     */
    private static final java.util.concurrent.ExecutorService VARIABLE_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor(runnable -> {
                Thread thread = new Thread(runnable, "ysm-ef-variables");
                thread.setDaemon(true);
                return thread;
            });

    private YsmModelVariableState() {}

    /**
     * Apply one wheel animation's variable-timeline code for the player. Called
     * on every wheel-animation start transition, including repeated clicks of
     * the same animation (toggles flip again). The model package load and the
     * molang evaluation run on the background pool; results are published as
     * immutable snapshots, serialized in submission order.
     */
    public static void onWheelAnimationStarted(Player player, String modelId, String animationName,
                                               java.util.Set<String> modelVariables) {
        if (player == null || modelId == null || animationName == null || animationName.isEmpty()) {
            return;
        }
        UUID uuid = player.getUUID();
        String label = "wheel animation '" + animationName + "' of model '" + modelId + "'";
        // A timeline can read the previous setting (v.eye=1-v.eye): seed it from YSM.
        Map<String, Float> observed = YsmModelVariableReader.read(player, modelVariables);
        onExpressionAsync(uuid, modelId, label, observed, current -> {
            YsmModelPackage pkg = YsmModelPackage.load(modelId);
            ScriptAnim anim = pkg == null ? null : pkg.wheelAnim(animationName);
            if (anim == null) {
                return null;
            }
            Map<Integer, Double> evaluatedVars = new TreeMap<>();
            Molang.Env env = newEnv(current, evaluatedVars);
            for (ScriptAnim.Timeline timeline : anim.timelines) {
                if (timeline.code == null) {
                    continue;
                }
                for (String code : timeline.code) {
                    if (code == null || code.isEmpty()) {
                        continue;
                    }
                    Molang.compile(code).eval(env);
                }
            }
            return collectVariables(evaluatedVars, assignedIds(env));
        });
    }

    /**
     * Capture a config-driven expression executed by YSM's animation roulette
     * (clothing/headwear/accessory switches), evaluated off-thread.
     */
    public static void onConfigExpression(Player player, String expression) {
        if (player == null || expression == null || expression.isBlank()) {
            return;
        }
        YSMModelAccess.YSMModelRef model = YSMModelAccess.getCurrentModel(player);
        if (model == null) {
            return;
        }
        UUID uuid = player.getUUID();
        String label = "roulette config expression '" + expression + "'";
        java.util.Set<String> names = new java.util.HashSet<>();
        var matcher = VARIABLE_NAME.matcher(expression);
        while (matcher.find()) names.add(matcher.group());
        // A control can use the previous setting (for example v.hat=1-v.hat).
        // Seed the first local evaluation from YSM's actual value rather than 0.
        Map<String, Float> observed = YsmModelVariableReader.read(player, names);
        onExpressionAsync(uuid, model.modelId(), label, observed,
                current -> evaluateConfigExpression(current, expression));
    }

    /** Pure expression step shared by the UI bridge and its regression tests: the assigned values. */
    static Map<String, Float> evaluateConfigExpression(Map<String, Float> current, String expression) {
        Map<Integer, Double> evaluatedVars = new TreeMap<>();
        Molang.Env env = newEnv(current, evaluatedVars);
        for (String part : expression.split(";")) {
            if (!part.isBlank()) {
                Molang.compile(part.trim()).eval(env);
            }
        }
        return collectVariables(evaluatedVars, assignedIds(env));
    }

    /**
     * Evaluate one model-variable expression on the single-threaded background pool and
     * publish its assignments onto the latest snapshot. {@code compute} returns null
     * to skip the update entirely (e.g. no such animation), or the assigned values.
     * Because the pool is single-threaded, the next task always reads the snapshot
     * published by the previous task - no lost toggles on rapid clicks - and merging
     * onto the latest snapshot keeps an assignment the render thread retired retired.
     */
    private static void onExpressionAsync(UUID uuid, String modelId, String label,
                                                 Map<String, Float> observed,
                                                 java.util.function.Function<Map<String, Float>, Map<String, Float>> compute) {
        long generation = GENERATION.get();
        VARIABLE_POOL.execute(() -> {
            try {
                ModelVars state = PLAYER_VARS.get(uuid);
                Map<String, Float> current = new TreeMap<>(observed);
                if (state != null && state.modelId.equals(modelId)) current.putAll(state.values);
                Map<String, Float> updated = compute.apply(current);
                if (updated == null) {
                    return;
                }
                if (generation != GENERATION.get()) {
                    // world was left while the expression evaluated; drop the stale state
                    return;
                }
                if (updated.isEmpty()) {
                    // a read (YSM's screen asking for a control's value) assigns nothing
                    return;
                }
                publishVariables(uuid, modelId, updated, generation);
                if (FIRST_CAPTURE_LOGGED.add(modelId)) {
                    // One line per model: enough to tell from a user's log whether YSM's
                    // controls reach battle mode at all, without logging every click.
                    YSMEpicFightCompat.LOGGER.info(
                            "YSM-EF Compat: [customization] tracking model variables of '{}' from {}: {}",
                            modelId, label, updated);
                }
            } catch (Throwable t) {
                YSMEpicFightCompat.LOGGER.warn(
                        "YSM-EF Compat: failed to track model variables for {}", label, t);
            }
        });
    }

    /** Publish an immutable snapshot from the evaluation pool. */
    private static void publishVariables(UUID uuid, String modelId, Map<String, Float> updated, long generation) {
        if (generation != GENERATION.get()) {
            return;
        }
        ModelVars snapshot = PLAYER_VARS.compute(uuid, (key, latest) -> {
            Map<String, Float> merged = new TreeMap<>();
            if (latest != null && latest.modelId.equals(modelId)) merged.putAll(latest.values);
            merged.putAll(updated);
            return new ModelVars(modelId, Collections.unmodifiableMap(merged));
        });
        // Close the clear() race: if the world was left between the pre-check and
        // the put, remove the just-published stale snapshot.
        if (generation != GENERATION.get()) {
            PLAYER_VARS.remove(uuid, snapshot);
            return;
        }
    }

    /** YSM's storage as read on the previous frame, per player, to see YSM change on its own. */
    private record Observed(String modelId, Map<String, Float> values) {}

    private static final Map<UUID, Observed> LAST_OBSERVED = new ConcurrentHashMap<>();

    /**
     * The tracked assignments that still stand in for YSM this frame, given YSM's storage as
     * read now. Assignments YSM has caught up with, or that YSM has since changed on its own,
     * are retired here (render thread) and leave YSM's value in charge.
     *
     * <p>The fast path is the common one: this runs per drawn battle-mode player per frame,
     * but only a player who has actually changed a customization through YSM's UI has
     * anything tracked. With nothing tracked there is nothing to retire, so the previous
     * value needs no snapshot - skipping it avoids the {@code Map.copyOf}/{@code Observed}/
     * map-node allocation this method used to perform every frame for every player. The one
     * thing the skipped snapshot would have carried is "YSM changed the value in the frame
     * before the capture appeared": the first reconcile after a capture then compares against
     * no previous value and keeps the assignment for one extra frame. That frame is the click
     * that made the capture, so the assignment is the user's own action and keeping it is
     * what the mechanism is for.
     */
    public static Map<String, Float> overridesFor(Player player, String modelId, Map<String, Float> observedNow) {
        if (player == null) {
            return Collections.emptyMap();
        }
        UUID uuid = player.getUUID();
        ModelVars vars = PLAYER_VARS.get(uuid);
        if (vars == null) {
            return Collections.emptyMap();
        }
        Observed previous = LAST_OBSERVED.put(uuid, new Observed(modelId, Map.copyOf(observedNow)));
        if (!vars.modelId.equals(modelId)) {
            // YSM reinitializes its variables on model selection. Retaining a
            // previous model's shadow could resurrect that outfit on return.
            PLAYER_VARS.remove(uuid, vars);
            return Collections.emptyMap();
        }
        Map<String, Float> before = previous != null && previous.modelId.equals(modelId) ? previous.values : null;
        Map<String, Float> kept = reconcile(vars.values, before, observedNow);
        if (kept != vars.values) {
            // A capture published meanwhile wins; this frame's verdict is redone next frame.
            PLAYER_VARS.replace(uuid, vars, new ModelVars(modelId, kept));
        }
        return kept;
    }

    /**
     * The overrides that survive one comparison with YSM's storage: dropped when YSM now holds
     * the same value, or when YSM's value differs from the previous frame's (YSM wrote it).
     * Returns {@code overrides} itself when nothing is dropped.
     */
    static Map<String, Float> reconcile(Map<String, Float> overrides, Map<String, Float> before,
                                        Map<String, Float> now) {
        Map<String, Float> kept = null;
        for (Map.Entry<String, Float> entry : overrides.entrySet()) {
            Float current = now.get(entry.getKey());
            boolean caughtUp = current != null && Float.compare(current, entry.getValue()) == 0;
            boolean changedByYsm = before != null && !java.util.Objects.equals(before.get(entry.getKey()), current);
            if (caughtUp || changedByYsm) {
                if (kept == null) kept = new TreeMap<>(overrides);
                kept.remove(entry.getKey());
            }
        }
        return kept == null ? overrides : Collections.unmodifiableMap(kept);
    }

    /** Forget all tracked model state (world leave); stale in-flight tasks discard themselves. */
    public static void clear() {
        GENERATION.incrementAndGet();
        PLAYER_VARS.clear();
        LAST_OBSERVED.clear();
    }

    // ------------------------------------------------------------------
    // Minimal Molang environment
    // ------------------------------------------------------------------

    private static Map<String, Float> collectVariables(Map<Integer, Double> evaluatedVars,
                                                       java.util.Set<Integer> assigned) {
        Map<String, Float> updated = new TreeMap<>();
        for (Map.Entry<Integer, Double> entry : evaluatedVars.entrySet()) {
            if (!assigned.contains(entry.getKey())) {
                continue;
            }
            String name = Molang.nameOf(entry.getKey());
            if (name == null || !(name.startsWith("v.") || name.startsWith("variable."))) {
                continue;
            }
            updated.put(name, (float) (double) entry.getValue());
        }
        return updated;
    }

    private static final int Q_HEALTH = Molang.idOf("query.health");
    private static final int Q_MAX_HEALTH = Molang.idOf("query.max_health");
    private static final int Q_ON_GROUND = Molang.idOf("query.is_on_ground");
    private static final int Q_ALIVE = Molang.idOf("query.is_alive");
    private static final int Q_IDLE = Molang.idOf("ctrl.idle");
    private static final int Q_ANIM_TIME = Molang.idOf("anim_time");

    /** The variable ids {@code env} (from {@link #newEnv}) had assigned. */
    private static java.util.Set<Integer> assignedIds(Molang.Env env) {
        return ((AssigningEnv) env).assigned();
    }

    private interface AssigningEnv extends Molang.Env {
        java.util.Set<Integer> assigned();
    }

    private static Molang.Env newEnv(Map<String, Float> initial, Map<Integer, Double> outVars) {
        for (Map.Entry<String, Float> entry : initial.entrySet()) {
            outVars.put(Molang.idOf(entry.getKey()), (double) entry.getValue());
        }
        java.util.Set<Integer> assigned = new java.util.HashSet<>();
        return new AssigningEnv() {
            @Override
            public java.util.Set<Integer> assigned() {
                return assigned;
            }

            @Override
            public double getVarById(int id) {
                Double value = outVars.get(id);
                return value == null ? 0.0 : value;
            }

            @Override
            public boolean hasVarById(int id) {
                return outVars.containsKey(id);
            }

            @Override
            public void setVarById(int id, double value) {
                outVars.put(id, value);
                assigned.add(id);
            }

            @Override
            public double getQueryById(int id) {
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
                    case "math.abs":
                        return argCount < 1 ? 0.0 : Math.abs(args[0]);
                    case "math.floor":
                        return argCount < 1 ? 0.0 : Math.floor(args[0]);
                    case "math.ceil":
                        return argCount < 1 ? 0.0 : Math.ceil(args[0]);
                    case "math.round":
                        return argCount < 1 ? 0.0 : Math.round(args[0]);
                    case "math.clamp":
                        return argCount < 3 ? 0.0 : Math.max(args[1], Math.min(args[2], args[0]));
                    case "math.max":
                        return argCount < 1 ? 0.0 : argCount < 2 ? args[0] : Math.max(args[0], args[1]);
                    case "math.min":
                        return argCount < 1 ? 0.0 : argCount < 2 ? args[0] : Math.min(args[0], args[1]);
                    default:
                        return 0.0;
                }
            }

            @Override
            public double callStringFunction(String name, String[] args) {
                return 0.0;
            }
        };
    }
}
