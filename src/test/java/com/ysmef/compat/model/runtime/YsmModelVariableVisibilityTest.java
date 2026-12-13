package com.ysmef.compat.model.runtime;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;
import yesman.epicfight.api.utils.math.OpenMatrix4f;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YsmModelVariableVisibilityTest {
    private static final String RUNTIME = """
            {
              "bones": [
                {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                {"name":"Hat","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                {"name":"Dress","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                {"name":"Shoes","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0}
              ],
              "animations": {
                "pre_parallel_0": {"loop":1,"length":1,"bones": {
                  "Hat": {"scale":[{"t":0,"post":["v.roaming.hat","v.roaming.hat","v.roaming.hat"]}]},
                  "Dress": {"scale":[{"t":0,"post":["v.bq == 2 ? 1 : 0","v.bq == 2 ? 1 : 0","v.bq == 2 ? 1 : 0"]}]},
                  "Shoes": {"scale":[{"t":0,"post":["variable.shoe","variable.shoe","variable.shoe"]}]}
                }}
              }
            }
            """;

    @Test
    void selectedModelVariablesRevealOnlyTheChosenParts() throws Exception {
        Method compile = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        compile.setAccessible(true);
        YSMRuntimeModel model = (YSMRuntimeModel) compile.invoke(null,
                "synthetic_customization", JsonParser.parseString(RUNTIME).getAsJsonObject());
        assertEquals(Set.of("v.roaming.hat", "v.bq", "variable.shoe"), model.modelVariableNames);
        assertEquals(Set.of("Hat", "Dress", "Shoes"), model.defaultHiddenBoneNames());

        Method evaluate = YSMRuntimeModel.class.getDeclaredMethod("computeHiddenWithVariables", Map.class);
        evaluate.setAccessible(true);
        boolean[] onlyHat = (boolean[]) evaluate.invoke(model, Map.of("v.roaming.hat", 1.0f));
        assertFalse(onlyHat[1]);
        assertTrue(onlyHat[2]);
        assertTrue(onlyHat[3]);

        boolean[] allSelected = (boolean[]) evaluate.invoke(model,
                Map.of("v.roaming.hat", 1.0f, "v.bq", 2.0f, "variable.shoe", 1.0f));
        assertFalse(allSelected[1]);
        assertFalse(allSelected[2]);
        assertFalse(allSelected[3]);
    }

    @Test
    void expressionPositionMovesFaceAndChildrenWithoutMovingMappedBody() throws Exception {
        String runtime = """
                {
                  "bones": [
                    {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                    {"name":"Face","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                    {"name":"Eye","parent":"Face","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                    {"name":"MappedChild","parent":"Face","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true}
                  ],
                  "animations": {
                    "pre_parallel_0": {"loop":1,"length":1,"bones": {
                      "Body": {"position":[{"t":0,"post":[0,0,"v.bq == 2 ? 16 : 0"]}]},
                      "Face": {"position":[{"t":0,"post":[0,0,"v.bq == 2 ? 16 : 0"]}]}
                    }}
                  }
                }
                """;
        Method compile = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        compile.setAccessible(true);
        YSMRuntimeModel model = (YSMRuntimeModel) compile.invoke(null,
                "synthetic_expression_position", JsonParser.parseString(runtime).getAsJsonObject());
        YsmStaticCustomizationTransforms transforms = new YsmStaticCustomizationTransforms(model);
        OpenMatrix4f[] closed = transforms.evaluate(Map.of("v.bq", 0.0f));
        OpenMatrix4f[] selected = transforms.evaluate(Map.of("v.bq", 2.0f));
        assertEquals(null, closed[1]);
        assertEquals(null, selected[0]);
        assertEquals(1.0f, selected[1].m32, 1.0e-5f);
        assertEquals(1.0f, selected[2].m32, 1.0e-5f);
        assertEquals(null, selected[3]);
    }

    /** The shape of a transformation toggle: a controller that switches on v.mn. */
    private static final String VARIANT_CONTROLLER = """
            {
              "bones": [
                {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                {"name":"Wings","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0}
              ],
              "animations": {
                "closed_hold": {"loop":1,"length":1,"bones": {
                  "Wings": {"scale":[{"t":0,"post":[0,0,0]}]}
                }},
                "opening": {"loop":0,"length":1,"bones": {
                  "Wings": {"scale":[{"t":0,"post":[0,0,0]}]}
                }},
                "open_hold": {"loop":1,"length":3,"bones": {
                  "Wings": {"rotation":[{"t":0,"post":[0,0,90]}]}
                }}
              },
              "controllers": [
                {"name":"player.pre_parallel_4","initial":"closed","states": {
                  "closed": {"animations":[["closed_hold",""]],"transitions":[["to_open","v.mn==1"]]},
                  "to_open": {"animations":[["opening",""]],"transitions":[["open","query.any_animation_finished"]]},
                  "open": {"animations":[["open_hold",""]],"transitions":[["closed","v.mn==0"]]}
                }}
              ]
            }
            """;

    @Test
    void variantControllerSettlesInTheSelectedState() throws Exception {
        YSMRuntimeModel model = compile("synthetic_variant_controller", VARIANT_CONTROLLER);
        assertTrue(model.modelVariableNames.contains("v.mn"));
        assertEquals(Set.of("Wings"), model.defaultHiddenBoneNames());

        Method evaluate = YSMRuntimeModel.class.getDeclaredMethod("computeHiddenWithVariables", Map.class);
        evaluate.setAccessible(true);
        boolean[] open = (boolean[]) evaluate.invoke(model, Map.of("v.mn", 1.0f));
        assertFalse(open[1], "the one-shot opening state passes on to the held open state");

        OpenMatrix4f[] posed = new YsmStaticCustomizationTransforms(model).evaluate(Map.of("v.mn", 1.0f));
        assertEquals(null, posed[0]);
        // rotation of 90 degrees about z: x maps onto y
        assertEquals(1.0f, Math.abs(posed[1].m01), 1.0e-5f);
    }

    @Test
    void equipmentQueriesAndScaleChannelsReachTheStaticForm() throws Exception {
        YSMRuntimeModel model = compile("synthetic_queries", """
                {
                  "bones": [
                    {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                    {"name":"Hat","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                    {"name":"Head","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0}
                  ],
                  "animations": {
                    "pre_parallel0": {"loop":1,"length":1,"bones": {
                      "Hat": {"scale":[{"t":0,"post":["ysm.has_helmet","ysm.has_helmet","ysm.has_helmet"]}]},
                      "Head": {"scale":[{"t":0,"post":["v.tb ?? 1","v.tb ?? 1","v.tb ?? 1"]}]}
                    }}
                  }
                }
                """);
        assertEquals(Set.of("ysm.has_helmet"), model.staticQueryNames);
        assertEquals(Set.of("Hat"), model.defaultHiddenBoneNames());

        Method evaluate = YSMRuntimeModel.class.getDeclaredMethod("computeHiddenWithVariables", Map.class);
        evaluate.setAccessible(true);
        boolean[] helmet = (boolean[]) evaluate.invoke(model, Map.of("ysm.has_helmet", 1.0f));
        assertFalse(helmet[1]);

        YsmStaticCustomizationTransforms transforms = new YsmStaticCustomizationTransforms(model);
        assertEquals(null, transforms.evaluate(Map.of())[2], "an unset ?? default leaves the head alone");
        assertEquals(1.5f, transforms.evaluate(Map.of("v.tb", 1.5f))[2].m00, 1.0e-5f);
    }

    @Test
    void wheelAnimationBringsOutAndPosesItsProp() throws Exception {
        YSMRuntimeModel model = compile("synthetic_wheel_prop", """
                {
                  "bones": [
                    {"name":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                    {"name":"UpBody","parent":"Body","pivot":[0,0,0],"rot":[0,0,0],"joint":0},
                    {"name":"RightHand","parent":"UpBody","pivot":[0,0,0],"rot":[0,0,0],"joint":0,"mapped":true},
                    {"name":"Spoon","parent":"RightHand","pivot":[0,0,0],"rot":[0,0,0],"joint":0}
                  ],
                  "animations": {
                    "pre_parallel0": {"loop":1,"length":1,"bones": {
                      "Spoon": {"scale":[{"t":0,"post":[0,0,0]}]}
                    }}
                  },
                  "wheel": {
                    "extra102": {"loop":0,"length":2,"bones": {
                      "UpBody": {"rotation":[{"t":0,"post":[0,0,90]}]},
                      "Spoon": {"scale":[{"t":0,"post":[0,0,0]},{"t":0.5,"post":[1,1,1],"lerp":1}],
                                "rotation":[{"t":0,"post":[0,0,90]}]}
                    }}
                  }
                }
                """);
        assertEquals(Set.of("Spoon"), model.defaultHiddenBoneNames());
        assertTrue(model.accessoryBones[3]);
        assertFalse(model.accessoryBones[1], "UpBody holds a mapped bone");

        com.ysmef.compat.ysm.script.ScriptAnim wheel = model.wheelAnims.get("extra102");
        assertEquals(1.0f, YSMRuntimeModel.wheelTime(wheel, 1.0f), 1.0e-6f);
        assertEquals(2.0f, YSMRuntimeModel.wheelTime(wheel, 5.0f), 1.0e-6f, "a one-shot clip holds its end");

        Method evaluate = YSMRuntimeModel.class.getDeclaredMethod("computeHiddenWithVariables",
                Map.class, YSMRuntimeModel.WheelSample.class);
        evaluate.setAccessible(true);
        YSMRuntimeModel.WheelSample early = model.sampleWheel(wheel, 0.1f, Map.of());
        YSMRuntimeModel.WheelSample shown = model.sampleWheel(wheel, 1.0f, Map.of());
        assertTrue(((boolean[]) evaluate.invoke(model, Map.of(), early))[3]);
        assertFalse(((boolean[]) evaluate.invoke(model, Map.of(), shown))[3]);
        assertTrue(early.visibilityKey != shown.visibilityKey);

        OpenMatrix4f[] posed = new YsmStaticCustomizationTransforms(model).evaluate(Map.of(), shown);
        assertEquals(null, posed[1], "the clip already turns UpBody; the overlay must not turn it again");
        assertEquals(1.0f, Math.abs(posed[3].m01), 1.0e-5f);
    }

    private static YSMRuntimeModel compile(String id, String json) throws Exception {
        Method compile = YSMRuntimeModel.class.getDeclaredMethod("compile", String.class, JsonObject.class);
        compile.setAccessible(true);
        return (YSMRuntimeModel) compile.invoke(null, id, JsonParser.parseString(json).getAsJsonObject());
    }
}
