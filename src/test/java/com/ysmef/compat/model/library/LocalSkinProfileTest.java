package com.ysmef.compat.model.library;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.model.SkinProfile;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LocalSkinProfileTest {
    private final JsonObject mesh = JsonParser.parseString("""
            {"parts":{"y/A":{"array":[0,0,0,1,0,0,2,0,0]}},
             "vindices":{"array":[7,0,7,0,7,0]},"vcounts":{"array":[1,1,1]},"weights":{"array":[1]}}
            """).getAsJsonObject();
    private final JsonObject runtime = new JsonObject();

    @Test
    void signatureFollowsTheBytesUsedForConversionEvenAcrossSameLengthEdits(
            @org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        Path file = Files.createDirectories(dir.resolve("group")).resolve("model.json");
        String id = "group/model";
        assertSame(LocalSkinProfile.NONE, LocalSkinProfile.read(dir, id));
        Files.writeString(file, "one");
        LocalSkinProfile first = LocalSkinProfile.read(dir, id);
        Files.writeString(file, "two");
        assertNotEquals(first.signature(), LocalSkinProfile.read(dir, id).signature());
        assertEquals("one", new String(first.bytes(), StandardCharsets.UTF_8));
        assertSame(LocalSkinProfile.NONE, LocalSkinProfile.read(dir, "../group/model"));
        Files.delete(file);
        assertSame(LocalSkinProfile.NONE, LocalSkinProfile.read(dir, id));
    }

    private void apply(String hash, String fields) throws Exception {
        String json = "{\"version\":1,\"meshSha256\":\"" + hash + "\"," + fields + "}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        new LocalSkinProfile(GeneratedModelCache.sha256Hex(bytes), bytes).apply("fixture", mesh, runtime);
    }

    @Test
    void onlyPaintedIndicesChangeAndPivotsTravelWithThem() throws Exception {
        apply(LocalSkinProfile.meshHash(mesh), """
                "vertices":[[1,-1,{"Torso":0.25,"Thigh_R":0.75}]],"pivots":{"Thigh_R":[0.15,0.8,0]}
                """);
        assertEquals("[1,2,1]", mesh.getAsJsonObject("vcounts").get("array").toString());
        assertEquals("[7,0,7,1,1,2,7,0]", mesh.getAsJsonObject("vindices").get("array").toString());
        assertEquals("[1.0,0.25,0.75]", mesh.getAsJsonObject("weights").get("array").toString());
        assertEquals(.8f, SkinProfile.parse(runtime.getAsJsonObject("skin")).pivots().get(1).y);
    }

    @Test
    void wrongMeshOrBrokenPaintNeverPartiallyRebinds() throws Exception {
        JsonObject before = mesh.deepCopy();
        String hash = LocalSkinProfile.meshHash(mesh);
        apply("stale", "\"vertices\":[[0,-1,{\"Torso\":1}]]");
        assertEquals(before, mesh);
        for (String invalid : new String[]{"[3,-1,{\"Torso\":1}]", "[1,-1,{\"Bogus\":1}]",
                "[1,-1,{\"Torso\":0.25}]", "[1,-1,{\"Torso\":2,\"Leg_R\":-1}]",
                "[1,-1,{\"Torso\":1}],[1,-1,{\"Leg_L\":1}]", "[2.5,-1,{\"Torso\":1}]"}) {
            apply(hash, "\"vertices\":[" + invalid + "],\"pivots\":{\"Thigh_R\":[0,1,0]}");
            assertEquals(before, mesh);
            assertFalse(runtime.has("skin"));
        }
    }

    @Test
    void missingClothCornerRejectsTheWholeGrid() throws Exception {
        JsonObject before = mesh.deepCopy();
        apply(LocalSkinProfile.meshHash(mesh), """
                "cloth":{"columns":3,"panels":["A","B","C"],"swing":0.5},
                "vertices":[[0,0,{"Torso":1}],[1,1,{"Torso":1}],[2,4,{"Torso":1}]]
                """);
        assertEquals(before, mesh);
        assertFalse(runtime.has("skin"));
    }
}
