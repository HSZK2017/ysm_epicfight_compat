package com.ysmef.compat.model;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.joml.Vector3f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;

/** Local, mesh-specific paint. Grid columns wrap. Row zero stays attached to the waist. */
public record SkinProfile(Map<Integer, Vector3f> pivots, Map<Integer, Paint> vertices,
                          int columns, List<String> panels, float swing) {
    public record Paint(int node, int[] joints, float[] weights) {}

    public int rows() {
        return columns == 0 ? 0 : panels.size() / columns + 1;
    }

    public static SkinProfile parse(JsonObject json) {
        require(integer(json.get("version")) == 1, "unknown version");
        Map<Integer, Vector3f> pivots = new HashMap<>();
        if (json.has("pivots")) {
            for (var entry : json.getAsJsonObject("pivots").entrySet()) {
                int joint = JointTable.idOf(entry.getKey());
                JsonArray a = entry.getValue().getAsJsonArray();
                require(joint >= 0 && a.size() == 3, "invalid pivot");
                Vector3f v = new Vector3f(number(a.get(0)), number(a.get(1)), number(a.get(2)));
                require(v.isFinite() && v.lengthSquared() < 256, "pivot out of bounds");
                pivots.put(joint, v);
            }
        }
        int columns = 0;
        List<String> panels = new ArrayList<>();
        float swing = 0;
        if (json.has("cloth")) {
            JsonObject grid = json.getAsJsonObject("cloth");
            columns = integer(grid.get("columns"));
            swing = number(grid.get("swing"));
            require(columns >= 3 && columns <= 64 && swing >= 0 && swing <= 1, "invalid cloth settings");
            for (JsonElement element : grid.getAsJsonArray("panels")) {
                String name = element.getAsString();
                require(!name.isBlank() && !panels.contains(name) && panels.size() < 512, "invalid panel");
                panels.add(name);
            }
            require(!panels.isEmpty() && panels.size() % columns == 0, "incomplete ring");
        }
        Map<Integer, Paint> paint = new HashMap<>();
        for (JsonElement element : json.getAsJsonArray("vertices")) {
            JsonArray vertex = element.getAsJsonArray();
            require(vertex.size() == 3 && paint.size() < 32768, "invalid vertex");
            int index = integer(vertex.get(0));
            int node = integer(vertex.get(1));
            require(index >= 0 && node >= -1 && node < panels.size() + columns, "invalid node or index");
            JsonObject values = vertex.get(2).getAsJsonObject();
            require(values.size() >= 1 && values.size() <= 4, "expected 1 to 4 influences");
            int[] joints = new int[values.size()];
            float[] weights = new float[values.size()];
            float sum = 0;
            int i = 0;
            for (var entry : values.entrySet()) {
                joints[i] = JointTable.idOf(entry.getKey());
                weights[i] = number(entry.getValue());
                require(joints[i] >= 0 && weights[i] > 0, "invalid joint or weight");
                sum += weights[i++];
            }
            require(Math.abs(1 - sum) < 0.001f, "weights do not sum to one");
            for (i = 0; i < weights.length; i++) weights[i] /= sum;
            require(paint.put(index, new Paint(node, joints, weights)) == null, "duplicate vertex");
        }
        require(!paint.isEmpty() || !pivots.isEmpty(), "empty profile");
        return new SkinProfile(Map.copyOf(pivots), Map.copyOf(paint), columns, List.copyOf(panels), swing);
    }

    private static float number(JsonElement e) {
        require(e.getAsJsonPrimitive().isNumber(), "expected a number");
        return e.getAsFloat();
    }

    private static int integer(JsonElement e) {
        require(e.getAsJsonPrimitive().isNumber(), "expected an integer");
        return e.getAsBigDecimal().intValueExact();
    }

    private static void require(boolean valid, String message) {
        if (!valid) throw new IllegalArgumentException(message);
    }
}
