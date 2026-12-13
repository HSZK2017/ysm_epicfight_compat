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
    void overlayMustCoverExactlyTheDeclaredPartWithoutOverwritingWeights() throws Exception {
        JsonObject parts = mesh.getAsJsonObject("parts");
        for (int i = 0; i < 4; i++) {
            String name = "y/" + "ABCD".charAt(i);
            int start = i * 4;
            JsonObject part = new JsonObject();
            var indices = new com.google.gson.JsonArray();
            for (int offset : new int[]{0,1,2,2,3,0}) {
                indices.add(start + offset);
                indices.add(0);
                indices.add(0);
            }
            part.add("array", indices);
            parts.add(name, part);
        }
        var joints = new com.google.gson.JsonArray();
        for (int i = 0; i < 16; i++) { joints.add(i >= 12 ? 4 : 7); joints.add(0); }
        mesh.getAsJsonObject("vindices").add("array", joints);
        JsonObject before = mesh.deepCopy();
        String source = """
                {"version":2,"meshSha256":"%s","cloth":{"columns":3,"panels":["A","B","C"],"swing":0.5,
                "overlays":{"D":[[12,2,0,0],[13,2,1,0],[14,2,1,1],[15,2,0,1]]}},
                "vertices":[[0,0,{"Torso":1}],[1,1,{"Torso":1}],[2,4,{"Torso":1}],[3,3,{"Torso":1}],
                [4,1,{"Torso":1}],[5,2,{"Torso":1}],[6,5,{"Torso":1}],[7,4,{"Torso":1}],
                [8,2,{"Torso":1}],[9,0,{"Torso":1}],[10,3,{"Torso":1}],[11,5,{"Torso":1}]]}
                """.formatted(LocalSkinProfile.meshHash(mesh));
        for (String invalid : new String[]{source.replace("\"D\"", "\"Z\""), source.replace(",[15,2,0,1]", ""),
                source.replace("[15,2", "[16,2"), source.replace("[15,2", "[0,2"),
                source.replace("[15,2", "[15,3"), source.replace("[15,2,0,1]", "[15,2,0,1.1]")}) {
            new LocalSkinProfile("test", invalid.getBytes(StandardCharsets.UTF_8)).apply("fixture", mesh, runtime);
            assertEquals(before, mesh);
            assertFalse(runtime.has("skin"));
        }
        new LocalSkinProfile("test", source.getBytes(StandardCharsets.UTF_8)).apply("fixture", mesh, runtime);
        var skin = SkinProfile.parse(runtime.getAsJsonObject("skin"));
        assertEquals(4, skin.overlays().size());
        assertEquals(12, skin.vertices().size());
        assertEquals(4, mesh.getAsJsonObject("vindices").getAsJsonArray("array").get(30).getAsInt());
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
