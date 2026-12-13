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
                          int columns, List<String> panels, float swing, Map<Integer, Overlay> overlays,
                          List<List<String>> layers, float layerGap) {
    public SkinProfile(Map<Integer, Vector3f> pivots, Map<Integer, Paint> vertices, int columns,
                       List<String> panels, float swing, Map<Integer, Overlay> overlays) {
        this(pivots, vertices, columns, panels, swing, overlays,
                overlays.isEmpty() ? List.of() : List.of(overlayNames(overlays)), 0.002f);
    }

    public SkinProfile(Map<Integer, Vector3f> pivots, Map<Integer, Paint> vertices,
                       int columns, List<String> panels, float swing) {
        this(pivots, vertices, columns, panels, swing, Map.of());
    }

    /** An outer fabric layer follows a point on a grid cell, without pulling on the solver. */
    public record Overlay(String part, int cell, float u, float v) {}

    public List<String> overlayParts() {
        return overlayNames(overlays);
    }

    private static List<String> overlayNames(Map<Integer, Overlay> overlays) {
        return overlays.values().stream().map(Overlay::part).distinct().sorted().toList();
    }

    public record Paint(int node, int[] joints, float[] weights) {}

    public int rows() {
        return columns == 0 ? 0 : panels.size() / columns + 1;
    }

    public static SkinProfile parse(JsonObject json) {
        int version = integer(json.get("version"));
        require(version >= 1 && version <= 3, "unknown version");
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
        Map<Integer, Overlay> overlays = new HashMap<>();
        if (json.has("cloth") && json.getAsJsonObject("cloth").has("overlays")) {
            require(version >= 2, "cloth overlays require version 2 or later");
            var layers = json.getAsJsonObject("cloth").getAsJsonObject("overlays");
            require(layers.size() > 0 && layers.size() + panels.size() <= 512, "invalid overlay count");
            for (var layer : layers.entrySet()) {
                String name = layer.getKey();
                JsonArray bindings = layer.getValue().getAsJsonArray();
                require(!name.isBlank() && !panels.contains(name) && bindings.size() > 0, "invalid overlay part");
                for (JsonElement element : bindings) {
                    JsonArray row = element.getAsJsonArray();
                    require(row.size() == 4 && paint.size() + overlays.size() < 32768, "invalid overlay vertex");
                    int index = integer(row.get(0)), cell = integer(row.get(1));
                    float u = number(row.get(2)), v = number(row.get(3));
                    require(index >= 0 && !paint.containsKey(index) && cell >= 0 && cell < panels.size()
                            && u >= 0 && u <= 1 && v >= 0 && v <= 1, "invalid overlay binding");
                    require(overlays.put(index, new Overlay(name, cell, u, v)) == null, "duplicate overlay vertex");
                }
            }
        }
        require(version == 1 || !overlays.isEmpty(), "missing cloth overlays");
        require(!paint.isEmpty() || !pivots.isEmpty(), "empty profile");
        JsonObject grid = json.getAsJsonObject("cloth");
        if (version == 3) {
            require(grid.has("layers") && grid.get("layers").isJsonArray(), "missing layer order");
            var remaining = new java.util.HashSet<>(overlayNames(overlays));
            var order = new ArrayList<List<String>>();
            for (var group : grid.getAsJsonArray("layers")) {
                var names = new ArrayList<String>();
                for (var part : group.getAsJsonArray()) {
                    require(part.isJsonPrimitive() && part.getAsJsonPrimitive().isString()
                            && remaining.remove(part.getAsString()), "unknown or duplicate layer part");
                    names.add(part.getAsString());
                }
                require(!names.isEmpty() && order.size() < 8, "expected 1 to 8 nonempty outer layers");
                order.add(List.copyOf(names));
            }
            require(remaining.isEmpty(), "incomplete layer order");
            float gap = grid.has("layerGap") ? number(grid.get("layerGap")) : 0.002f;
            require(gap >= 0 && gap <= 0.05f, "layer gap out of range");
            return new SkinProfile(Map.copyOf(pivots), Map.copyOf(paint), columns, List.copyOf(panels), swing,
                    Map.copyOf(overlays), List.copyOf(order), gap);
        }
        require(grid == null || !(grid.has("layers") || grid.has("layerGap")), "layer settings require version 3");
        return new SkinProfile(Map.copyOf(pivots), Map.copyOf(paint), columns, List.copyOf(panels), swing, Map.copyOf(overlays));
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
