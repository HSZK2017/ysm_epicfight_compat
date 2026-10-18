package com.ysmef.compat.ysm.script;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScriptControllerTest {
    private static final String FILE = """
            {"animation_controllers": {
              "player.pre_parallel_4": {"initial_state": "closed", "states": {
                "closed": {"animations": ["closed_hold"], "transitions": [{"open": "v.mn==1"}]},
                "open": {"animations": [{"open_hold": "v.mn"}], "transitions": [{"closed": "variable.mn==0"}]}
              }},
              "player.parallel_7": {"initial_state": "default", "states": {
                "default": {"transitions": [{"atk": "v.swing==1"}]},
                "atk": {"animations": ["atk_0"], "transitions": [{"default": "query.any_animation_finished"}],
                        "on_exit": ["v.swing=0;"]}
              }}
            }}
            """;

    @Test
    void readsStatesConditionsAndScriptsFromBedrockJson() {
        List<ScriptController> controllers = ScriptController.fromBedrockFile(
                JsonParser.parseString(FILE).getAsJsonObject());
        assertEquals(2, controllers.size());
        ScriptController variant = controllers.get(0);
        assertEquals("closed", variant.initialState);
        assertEquals(new ScriptController.Played("open_hold", "v.mn"),
                variant.states.get("open").animations.get(0));
        assertEquals(new ScriptController.Transition("closed", "variable.mn==0"),
                variant.states.get("open").transitions.get(0));
        assertEquals(List.of("v.swing=0;"), controllers.get(1).states.get("atk").scripts);

        ScriptController copy = ScriptController.fromJson(variant.toJson());
        assertEquals(variant.initialState, copy.initialState);
        assertEquals(variant.states.keySet(), copy.states.keySet());
        assertEquals(variant.states.get("open").transitions, copy.states.get("open").transitions);
    }

    @Test
    void onlyVariablesTheModelNeverAssignsMakeAVariant() {
        List<ScriptController> controllers = ScriptController.fromBedrockFile(
                JsonParser.parseString(FILE).getAsJsonObject());
        Set<String> assigned = new HashSet<>();
        for (ScriptController controller : controllers) {
            for (ScriptController.State state : controller.states.values()) {
                for (String script : state.scripts) {
                    ScriptController.collectAssignedVariables(script, assigned);
                }
            }
        }
        ScriptController.collectAssignedVariables("v.mn==1 ? 1 : 0; v.count += 1", assigned);
        assertEquals(Set.of("v.swing", "v.count"), assigned);
        assertEquals(Set.of("v.mn"), controllers.get(0).readVariables());
        assertTrue(controllers.get(0).isVariant(assigned));
        assertFalse(controllers.get(1).isVariant(assigned));
    }

    @Test
    void staticVariantFollowsOnlyUserStateAndReachableStates() {
        ScriptController mixed = ScriptController.fromBedrockFile(JsonParser.parseString("""
                {"animation_controllers": {"player.parallel_7": {"initial_state": "default", "states": {
                  "default": {"transitions": [{"atk": "v.swing==1"}, {"mute": "v.roaming.mute==1"},
                                              {"hurt": "ctrl.attacked"}]},
                  "atk": {"animations": ["atk_0"], "transitions": [{"default": "query.any_animation_finished"}],
                          "on_exit": ["v.swing=0;"]},
                  "hurt": {"animations": ["hurt_0"]},
                  "mute": {"transitions": [{"default": "v.roaming.mute==0"}]}
                }}}}
                """).getAsJsonObject()).get(0);
        Set<String> assigned = new HashSet<>();
        ScriptController.collectAssignedVariables("v.swing=0;", assigned);
        assertTrue(mixed.isVariant(assigned));

        ScriptController settled = mixed.staticVariant(assigned);
        assertEquals(Set.of("default", "mute"), settled.states.keySet());
        assertEquals(List.of(new ScriptController.Transition("mute", "v.roaming.mute==1")),
                settled.states.get("default").transitions);
    }
}
