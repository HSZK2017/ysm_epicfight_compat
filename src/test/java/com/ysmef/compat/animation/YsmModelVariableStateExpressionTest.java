package com.ysmef.compat.animation;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class YsmModelVariableStateExpressionTest {
    @Test
    void rouletteAssignmentsPreserveOrdinaryAndRoamingVariables() {
        Map<String, Float> values = YsmModelVariableState.evaluateConfigExpression(Map.of(),
                "v.bq=2;v.roaming.hat=1;");
        assertEquals(2.0f, values.get("v.bq"));
        assertEquals(1.0f, values.get("v.roaming.hat"));

        values = YsmModelVariableState.evaluateConfigExpression(values, "v.bq=v.bq+1;");
        assertEquals(Map.of("v.bq", 3.0f), values, "only the assignment is reported");
    }

    @Test
    void queryingAControlAssignsNothing() {
        Map<String, Float> values = YsmModelVariableState.evaluateConfigExpression(
                Map.of("v.bq", 3.0f), "v.bq");
        assertEquals(Map.of(), values);
    }

    @Test
    void sliderMovesAreReportedIncludingZero() {
        assertEquals(Map.of("v.roaming.cloth", 2.0f),
                YsmModelVariableState.evaluateConfigExpression(Map.of(), "v.roaming.cloth=2.0"));
        assertEquals(Map.of("v.roaming.cloth", 0.0f),
                YsmModelVariableState.evaluateConfigExpression(Map.of("v.roaming.cloth", 2.0f), "v.roaming.cloth=0.0"));
    }

    @Test
    void firstToggleUsesTheObservedYsmValue() {
        Map<String, Float> values = YsmModelVariableState.evaluateConfigExpression(
                Map.of("v.roaming.hat", 1.0f), "v.roaming.hat=1-v.roaming.hat;");
        assertEquals(0.0f, values.get("v.roaming.hat"));
    }

    @Test
    void anOverrideStandsInOnlyWhileYsmIsBehind() {
        Map<String, Float> override = Map.of("v.roaming.cloth", 1.0f);

        // YSM has not applied the choice yet: the override stands.
        assertSame(override, YsmModelVariableState.reconcile(override,
                Map.of("v.roaming.cloth", 0.0f), Map.of("v.roaming.cloth", 0.0f)));
        assertSame(override, YsmModelVariableState.reconcile(override, null, Map.of()));

        // YSM caught up: its own value takes over.
        assertEquals(Map.of(), YsmModelVariableState.reconcile(override,
                Map.of("v.roaming.cloth", 0.0f), Map.of("v.roaming.cloth", 1.0f)));

        // YSM moved on by itself (server echo, reset): YSM - and what its screen shows - wins,
        // so a slider the screen shows at 0 is not stuck behind an old capture of 1.
        assertEquals(Map.of(), YsmModelVariableState.reconcile(override,
                Map.of("v.roaming.cloth", 2.0f), Map.of("v.roaming.cloth", 0.0f)));
        assertEquals(Map.of(), YsmModelVariableState.reconcile(override,
                Map.of("v.roaming.cloth", 2.0f), Map.of()));
    }
}
