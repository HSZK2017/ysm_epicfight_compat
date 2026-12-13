package com.ysmef.compat.model;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SkinProfileLayersTest {
    private static SkinProfile parse(int version, String settings) {
        return SkinProfile.parse(JsonParser.parseString("""
                {"version":%d,"vertices":[[0,0,{"Torso":1}]],"cloth":{
                "columns":3,"panels":["A","B","C"],"swing":0.8,
                "overlays":{"D":[[1,0,0,0]],"E":[[2,0,1,1]]}%s}}
                """.formatted(version, settings)).getAsJsonObject());
    }

    @Test
    void legacyOverlaysShareOneLayerAndExplicitLayersKeepAuthoredOrder() {
        var legacy = parse(2, "");
        assertEquals(List.of(List.of("D", "E")), legacy.layers());
        assertEquals(.002f, legacy.layerGap());
        var stack = parse(3, ",\"layers\":[[\"E\"],[\"D\"]],\"layerGap\":0.01");
        assertEquals(List.of(List.of("E"), List.of("D")), stack.layers());
        assertEquals(.01f, stack.layerGap());
    }

    @Test
    void invalidOrUnrecognizedLayerSettingsAreNeverSilentlyIgnored() {
        String order = ",\"layers\":[[\"D\"],[\"E\"]]";
        assertThrows(IllegalArgumentException.class, () -> parse(2, order));
        assertThrows(IllegalArgumentException.class, () -> parse(3, ""));
        for (String value : List.of("[]", "[[]]", "[[\"D\"]]", "[[\"D\",\"D\",\"E\"]]", "[[\"D\",\"E\",\"F\"]]")) {
            assertThrows(IllegalArgumentException.class, () -> parse(3, ",\"layers\":" + value));
        }
        for (String gap : List.of("-0.01", "0.051", "1e50")) {
            assertThrows(IllegalArgumentException.class, () -> parse(3, order + ",\"layerGap\":" + gap));
        }
    }
}
