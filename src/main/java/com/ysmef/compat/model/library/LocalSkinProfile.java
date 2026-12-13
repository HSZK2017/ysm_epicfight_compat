package com.ysmef.compat.model.library;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.model.SkinProfile;
import com.ysmef.compat.model.YSMMesh;
import com.ysmef.compat.ysm.YsmModelPackage;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;

/** The exact bytes used by the worker are also the bytes signed in the local cache. */
record LocalSkinProfile(String signature, byte[] bytes) {
    static final LocalSkinProfile NONE = new LocalSkinProfile("", null);
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    static LocalSkinProfile read(String id) {
        return read(YsmModelPackage.skinningDirectory(), id);
    }

    static LocalSkinProfile read(Path root, String id) {
        Path relative = YsmModelPackage.safeRelativePath(id);
        if (relative == null) return NONE;
        Path file = root.resolve(relative + ".json").normalize();
        if (!file.startsWith(root) || Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return NONE;
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !file.toRealPath().startsWith(root.toRealPath())) {
                throw new IOException("expected local regular file");
            }
            try (var stream = Files.newInputStream(file)) {
                byte[] data = stream.readNBytes(MAX_BYTES + 1);
                if (data.length > MAX_BYTES) throw new IOException("profile exceeds 4 MiB");
                return new LocalSkinProfile(GeneratedModelCache.sha256Hex(data), data);
            }
        } catch (IOException e) {
            YSMEpicFightCompat.LOGGER.warn("[skin] {} unreadable, using original bindings: {}", file, e.toString());
            return new LocalSkinProfile("unreadable", null);
        }
    }

    static String meshHash(JsonObject vertices) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var writer = new OutputStreamWriter(new DigestOutputStream(OutputStream.nullOutputStream(), digest),
                    StandardCharsets.UTF_8)) {
                new Gson().toJson(vertices, writer);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    void apply(String id, JsonObject mesh, JsonObject runtime) throws IOException {
        if (bytes == null) return;
        try {
            JsonObject json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            String expected = meshHash(mesh);
            if (!expected.equals(json.get("meshSha256").getAsString())) {
                throw new IllegalArgumentException("wrong mesh, expected " + expected);
            }
            SkinProfile skin = SkinProfile.parse(json);
            validate(mesh, skin);
            replaceWeights(mesh, skin);
            runtime.add("skin", json);
            YSMEpicFightCompat.LOGGER.info("[skin] {} applied {} vertices, {} pivots, {} panels, {} overlay vertices",
                    id, skin.vertices().size(), skin.pivots().size(), skin.panels().size(), skin.overlays().size());
        } catch (RuntimeException | StackOverflowError e) {
            YSMEpicFightCompat.LOGGER.warn("[skin] {} rejected, using original bindings: {}", id, e.toString());
        }
    }

    private static void validate(JsonObject mesh, SkinProfile skin) {
        int columns = skin.columns();
        Map<Integer, String> owner = new HashMap<>();
        Set<Integer> found = new HashSet<>();
        Set<String> layers = new HashSet<>(skin.overlayParts());
        Set<Integer> attached = new HashSet<>();
        for (var entry : mesh.getAsJsonObject("parts").entrySet()) {
            String name = entry.getKey();
            String part = name.startsWith(YSMMesh.BONE_PART_PREFIX)
                    ? name.substring(YSMMesh.BONE_PART_PREFIX.length()) : "";
            int cell = skin.panels().indexOf(part);
            boolean layer = layers.contains(part);
            JsonArray indices = entry.getValue().getAsJsonObject().getAsJsonArray("array");
            Set<Integer> corners = new HashSet<>();
            for (int i = 0; i < indices.size(); i += 3) {
                int v = indices.get(i).getAsInt();
                SkinProfile.Overlay binding = skin.overlays().get(v);
                if (layer || binding != null) {
                    if (binding == null || !binding.part().equals(part)) {
                        throw new IllegalArgumentException("incomplete or shared overlay " + name);
                    }
                    attached.add(v);
                    continue;
                }
                SkinProfile.Paint paint = skin.vertices().get(v);
                if (paint != null) {
                    String previous = owner.put(v, name);
                    if (previous != null && !previous.equals(name)) throw new IllegalArgumentException("shared vertex " + v);
                }
                int node = paint == null ? -1 : paint.node();
                if (cell < 0 && node < 0) continue;
                if (cell < 0 || node < 0) throw new IllegalArgumentException("incomplete panel " + name);
                corners.add(node);
            }
            if (cell >= 0) {
                int next = cell % columns == columns - 1 ? cell - columns + 1 : cell + 1;
                if (!corners.equals(Set.of(cell, next, cell + columns, next + columns))) {
                    throw new IllegalArgumentException("broken seam at " + name);
                }
                found.add(cell);
            }
        }
        if (attached.size() != skin.overlays().size()) throw new IllegalArgumentException("unknown overlay vertex");
        if (found.size() != skin.panels().size() || owner.size() != skin.vertices().size()) {
            throw new IllegalArgumentException("unknown panel or vertex");
        }
    }

    private static void replaceWeights(JsonObject mesh, SkinProfile skin) {
        JsonArray counts = new JsonArray();
        JsonArray pairs = new JsonArray();
        JsonArray weights = new JsonArray();
        weights.add(1.0f);
        JsonArray rigid = mesh.getAsJsonObject("vindices").getAsJsonArray("array");
        for (int i = 0; i < rigid.size() / 2; i++) {
            SkinProfile.Paint paint = skin.vertices().get(i);
            if (paint == null) {
                counts.add(1);
                pairs.add(rigid.get(i * 2));
                pairs.add(0);
            } else {
                counts.add(paint.joints().length);
                for (int j = 0; j < paint.joints().length; j++) {
                    pairs.add(paint.joints()[j]);
                    pairs.add(weights.size());
                    weights.add(paint.weights()[j]);
                }
            }
        }
        replace(mesh, "vcounts", counts, 1);
        replace(mesh, "vindices", pairs, 2);
        replace(mesh, "weights", weights, 1);
    }

    private static void replace(JsonObject mesh, String key, JsonArray array, int stride) {
        JsonObject section = new JsonObject();
        section.addProperty("stride", stride);
        section.addProperty("count", array.size() / stride);
        section.add("array", array);
        mesh.add(key, section);
    }
}
