package com.ysmef.compat.ysm.script;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * One Bedrock animation controller as a state machine: its initial state and, per state,
 * the animations it plays and the transitions it can take.
 *
 * <p>Models use these for switchable variants: a state plays a hold animation that
 * collapses or poses a part, and a transition condition on a model variable (for example
 * {@code v.mn==1}) moves to the other variant. Epic Fight battle mode never runs YSM's
 * controller runtime, so the compat layer settles such a controller statically (see
 * YSMRuntimeModel) and needs the conditions, not only the animation names that
 * {@link com.ysmef.compat.ysm.YsmModelPackage#animationControllers} keeps.
 */
public final class ScriptController {

    private static final Pattern MODEL_VARIABLE = Pattern.compile(
            "\\b(?:v|variable)\\.[A-Za-z_][A-Za-z0-9_.]*", Pattern.CASE_INSENSITIVE);

    /** An animation played by a state, with its blend condition (empty = always). */
    public record Played(String animation, String condition) {}

    /** A transition to {@code target} taken when {@code condition} is true. */
    public record Transition(String target, String condition) {}

    public static final class State {
        public final List<Played> animations = new ArrayList<>();
        public final List<Transition> transitions = new ArrayList<>();
        /** on_entry / on_exit scripts; read only to see which variables the model writes itself. */
        public final List<String> scripts = new ArrayList<>();
    }

    public final String name;
    public final String initialState;
    public final Map<String, State> states = new LinkedHashMap<>();

    public ScriptController(String name, String initialState) {
        this.name = name == null ? "" : name;
        this.initialState = initialState == null || initialState.isEmpty() ? "default" : initialState;
    }

    private static final Pattern ASSIGNMENT = Pattern.compile(
            "\\b((?:v|variable)\\.[A-Za-z_][A-Za-z0-9_.]*)\\s*[-+*/]?=(?!=)", Pattern.CASE_INSENSITIVE);

    /** The model variables read by the transition and animation conditions, as {@code v.name}. */
    public Set<String> readVariables() {
        Set<String> out = new HashSet<>();
        for (State state : states.values()) {
            for (Transition transition : state.transitions) {
                collect(MODEL_VARIABLE, transition.condition(), 0, out);
            }
            for (Played played : state.animations) {
                collect(MODEL_VARIABLE, played.condition(), 0, out);
            }
        }
        return out;
    }

    /** The model variables {@code script} assigns, as {@code v.name}, added to {@code out}. */
    public static void collectAssignedVariables(String script, Set<String> out) {
        collect(ASSIGNMENT, script, 1, out);
    }

    /**
     * True for a user-selectable variant: a condition reads a variable the model's own
     * scripts never assign, so only YSM's wheel and configuration controls can set it
     * (a transformation toggle). An action controller whose variables the model sets
     * from its own animations (a random attack index) is runtime state, not a variant.
     */
    public boolean isVariant(Set<String> assignedByModel) {
        for (String read : readVariables()) {
            if (!assignedByModel.contains(read)) return true;
        }
        return false;
    }

    private static final Pattern NAMESPACED = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\.[A-Za-z_][A-Za-z0-9_.]*");
    private static final Set<String> FINISHED_QUERIES = Set.of(
            "query.any_animation_finished", "query.all_animations_finished",
            "q.any_animation_finished", "q.all_animations_finished");

    /**
     * The variant as a static settle can follow it: only the transitions whose condition reads
     * nothing but user-set variables and the animation-finished queries. A transition on runtime
     * state (being attacked, a random idle index, death) is the controller's other job, and
     * following it from a frozen value would park the static form in an action pose.
     * States those transitions cannot reach from the initial state are left out.
     */
    public ScriptController staticVariant(Set<String> assignedByModel) {
        ScriptController out = new ScriptController(name, initialState);
        java.util.ArrayDeque<String> pending = new java.util.ArrayDeque<>();
        pending.add(out.initialState);
        while (!pending.isEmpty()) {
            String stateName = pending.poll();
            State source = states.get(stateName);
            if (source == null || out.states.containsKey(stateName)) continue;
            State state = new State();
            state.animations.addAll(source.animations);
            for (Transition transition : source.transitions) {
                if (readsOnlyUserState(transition.condition(), assignedByModel)) {
                    state.transitions.add(transition);
                    pending.add(transition.target());
                }
            }
            out.states.put(stateName, state);
        }
        return out;
    }

    private static boolean readsOnlyUserState(String condition, Set<String> assignedByModel) {
        if (condition == null || condition.isBlank()) return false;
        Matcher matcher = NAMESPACED.matcher(condition);
        while (matcher.find()) {
            String namespace = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
            String name = matcher.group().toLowerCase(java.util.Locale.ROOT);
            if (namespace.equals("v") || namespace.equals("variable")) {
                if (assignedByModel.contains("v" + name.substring(name.indexOf('.')))) return false;
            } else if (!namespace.equals("math") && !FINISHED_QUERIES.contains(name)) {
                return false;
            }
        }
        return true;
    }

    private static void collect(Pattern pattern, String text, int group, Set<String> out) {
        if (text == null || text.isEmpty()) return;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            String name = matcher.group(group);
            int dot = name.indexOf('.');
            out.add("v" + name.substring(dot).toLowerCase(java.util.Locale.ROOT));
        }
    }

    // ------------------------------------------------------------------
    // JSON (Bedrock source files and the runtime JSON written by the converter)
    // ------------------------------------------------------------------

    /**
     * Every controller of one Bedrock animation-controller file
     * ({@code animation_controllers -> name -> initial_state/states}).
     */
    public static List<ScriptController> fromBedrockFile(JsonObject root) {
        List<ScriptController> out = new ArrayList<>();
        if (root == null || !root.has("animation_controllers")
                || !root.get("animation_controllers").isJsonObject()) {
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : root.getAsJsonObject("animation_controllers").entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject obj = entry.getValue().getAsJsonObject();
            ScriptController controller = new ScriptController(entry.getKey(), string(obj, "initial_state"));
            JsonElement states = obj.get("states");
            if (states == null || !states.isJsonObject()) continue;
            for (Map.Entry<String, JsonElement> stateEntry : states.getAsJsonObject().entrySet()) {
                if (!stateEntry.getValue().isJsonObject()) continue;
                JsonObject stateObj = stateEntry.getValue().getAsJsonObject();
                State state = new State();
                if (stateObj.has("animations") && stateObj.get("animations").isJsonArray()) {
                    for (JsonElement played : stateObj.getAsJsonArray("animations")) {
                        if (played.isJsonPrimitive()) {
                            state.animations.add(new Played(played.getAsString(), ""));
                        } else if (played.isJsonObject()) {
                            for (Map.Entry<String, JsonElement> p : played.getAsJsonObject().entrySet()) {
                                state.animations.add(new Played(p.getKey(), primitive(p.getValue())));
                            }
                        }
                    }
                }
                for (String key : new String[]{"on_entry", "on_exit"}) {
                    if (stateObj.has(key) && stateObj.get(key).isJsonArray()) {
                        for (JsonElement script : stateObj.getAsJsonArray(key)) {
                            state.scripts.add(primitive(script));
                        }
                    }
                }
                if (stateObj.has("transitions") && stateObj.get("transitions").isJsonArray()) {
                    for (JsonElement transition : stateObj.getAsJsonArray("transitions")) {
                        if (!transition.isJsonObject()) continue;
                        for (Map.Entry<String, JsonElement> t : transition.getAsJsonObject().entrySet()) {
                            state.transitions.add(new Transition(t.getKey(), primitive(t.getValue())));
                        }
                    }
                }
                controller.states.put(stateEntry.getKey(), state);
            }
            out.add(controller);
        }
        return out;
    }

    public JsonObject toJson() {
        JsonObject obj = new JsonObject();
        obj.addProperty("name", name);
        obj.addProperty("initial", initialState);
        JsonObject statesObj = new JsonObject();
        for (Map.Entry<String, State> entry : states.entrySet()) {
            JsonObject stateObj = new JsonObject();
            JsonArray animations = new JsonArray();
            for (Played played : entry.getValue().animations) {
                JsonArray pair = new JsonArray();
                pair.add(played.animation());
                pair.add(played.condition());
                animations.add(pair);
            }
            JsonArray transitions = new JsonArray();
            for (Transition transition : entry.getValue().transitions) {
                JsonArray pair = new JsonArray();
                pair.add(transition.target());
                pair.add(transition.condition());
                transitions.add(pair);
            }
            stateObj.add("animations", animations);
            stateObj.add("transitions", transitions);
            statesObj.add(entry.getKey(), stateObj);
        }
        obj.add("states", statesObj);
        return obj;
    }

    public static ScriptController fromJson(JsonObject obj) {
        ScriptController controller = new ScriptController(string(obj, "name"), string(obj, "initial"));
        if (obj.has("states") && obj.get("states").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : obj.getAsJsonObject("states").entrySet()) {
                JsonObject stateObj = entry.getValue().getAsJsonObject();
                State state = new State();
                for (JsonElement pair : stateObj.getAsJsonArray("animations")) {
                    JsonArray p = pair.getAsJsonArray();
                    state.animations.add(new Played(p.get(0).getAsString(), p.get(1).getAsString()));
                }
                for (JsonElement pair : stateObj.getAsJsonArray("transitions")) {
                    JsonArray p = pair.getAsJsonArray();
                    state.transitions.add(new Transition(p.get(0).getAsString(), p.get(1).getAsString()));
                }
                controller.states.put(entry.getKey(), state);
            }
        }
        return controller;
    }

    private static String string(JsonObject obj, String key) {
        return obj.has(key) && obj.get(key).isJsonPrimitive() ? obj.get(key).getAsString() : "";
    }

    private static String primitive(JsonElement element) {
        return element != null && element.isJsonPrimitive() ? element.getAsString() : "";
    }
}
