package com.ysmef.compat.model.library;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.model.GeneratedPack;
import com.ysmef.compat.model.TextureStore;
import net.minecraft.resources.ResourceLocation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/** Incremental disk-only collection, confined to one maintenance worker. */
final class GeneratedCacheMaintenance implements AutoCloseable {
    private static final long RETENTION_MILLIS = java.util.concurrent.TimeUnit.DAYS.toMillis(7);
    private final Path root, assets, meshes, runtimes, textures, textureCache, publicAnimations, mappings;
    private final Supplier<JsonObject> manifest;
    private final Supplier<Set<String>> liveModels, liveTemplates;
    private final Predicate<String> sourceExists;
    private final List<Path> scanRoots;
    private Stream<Path> scan;
    private Iterator<Path> cursor;
    private int nextRoot;

    GeneratedCacheMaintenance(Path root, Supplier<JsonObject> manifest, Supplier<Set<String>> liveModels,
                              Supplier<Set<String>> liveTemplates, Predicate<String> sourceExists) {
        this.root = root.toAbsolutePath().normalize();
        this.manifest = manifest;
        this.liveModels = liveModels;
        this.liveTemplates = liveTemplates;
        this.sourceExists = sourceExists;
        assets = this.root.resolve("resourcepack/assets/" + YSMEpicFightCompat.MODID);
        meshes = assets.resolve("animmodels/entity");
        runtimes = assets.resolve("ysm_runtime/entity");
        textures = assets.resolve("textures");
        textureCache = this.root.resolve("texturecache/" + YSMEpicFightCompat.MODID + "/textures");
        publicAnimations = assets.resolve("animmodels/animations/public");
        mappings = this.root.resolve("extra_animation_mappings");
        scanRoots = List.of(meshes, runtimes, textures, textureCache, publicAnimations, mappings);
    }

    int runPass(long nowMillis, int visitBudget) throws IOException {
        Set<Path> referenced = references(); // invalid metadata aborts before any deletion
        int removed = 0;
        for (int visited = 0; visited < visitBudget; visited++) {
            Path file = nextFile();
            if (file == null) break;
            String name = file.getFileName().toString();
            if (!(name.endsWith(".json") || name.endsWith(".png"))) continue;
            if (GeneratedPack.deleteCacheFileIfOld(file, nowMillis - RETENTION_MILLIS,
                    () -> referenced.contains(file) || protectedByLiveOwner(file))) removed++;
        }
        return removed;
    }

    private Set<Path> references() throws IOException {
        Set<Path> keep = new HashSet<>();
        Set<String> active = liveModels.get();
        for (var model : manifest.get().entrySet()) {
            if (!active.contains(model.getKey()) && !sourceExists.test(model.getKey())) continue;
            JsonObject entry = model.getValue().getAsJsonObject();
            String mesh = entry.get("mesh").getAsString();
            addWithin(keep, meshes, mesh + ".json");
            addWithin(keep, runtimes, mesh + ".json");
            for (var texture : entry.getAsJsonObject("textures").entrySet()) {
                ResourceLocation location = ResourceLocation.tryParse(texture.getValue().getAsJsonObject().get("rl").getAsString());
                if (location == null || !location.getNamespace().equals(YSMEpicFightCompat.MODID)) continue;
                addWithin(keep, assets, location.getPath());
                addWithin(keep, root.resolve("texturecache/" + location.getNamespace()), location.getPath());
            }
        }
        Map<String, JsonObject> wheelMappings = new HashMap<>();
        readMappings(root.resolve("extra_animation_mappings.json"), wheelMappings);
        if (Files.isDirectory(mappings)) {
            try (Stream<Path> files = Files.list(mappings)) {
                for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".json"))::iterator) {
                    Map<String, JsonObject> sidecar = new HashMap<>();
                    readMappings(file, sidecar);
                    wheelMappings.putAll(sidecar); // new sidecars override legacy mappings
                    if (sidecar.keySet().stream().anyMatch(id -> active.contains(id) || sourceExists.test(id))) keep.add(file);
                }
            }
        }
        for (var model : wheelMappings.entrySet()) {
            if (!active.contains(model.getKey()) && !sourceExists.test(model.getKey())) continue;
            for (JsonElement entry : model.getValue().getAsJsonArray("entries")) {
                addWithin(keep, publicAnimations, entry.getAsJsonObject().get("templateId").getAsString() + ".json");
            }
        }
        return keep;
    }

    private static void readMappings(Path file, Map<String, JsonObject> into) throws IOException {
        if (!Files.isRegularFile(file)) return;
        JsonObject json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        if (json.has("models")) for (var entry : json.getAsJsonObject("models").entrySet()) {
            into.put(entry.getKey(), entry.getValue().getAsJsonObject());
        }
    }

    private static void addWithin(Set<Path> keep, Path parent, String relative) throws IOException {
        Path path = parent.resolve(relative).normalize();
        if (!path.startsWith(parent)) throw new IOException("Invalid generated-cache reference");
        keep.add(path);
    }

    private boolean protectedByLiveOwner(Path file) {
        for (String id : liveModels.get()) {
            String mesh = TextureStore.sanitize(id);
            if (file.equals(meshes.resolve(mesh + ".json")) || file.equals(runtimes.resolve(mesh + ".json"))
                    || file.startsWith(textures.resolve(mesh)) || file.startsWith(textureCache.resolve(mesh))
                    || file.equals(mappings.resolve(mesh + ".json"))) return true;
        }
        if (file.startsWith(publicAnimations)) {
            Set<String> templates = liveTemplates.get();
            if (templates == null) return true; // an in-flight job may reuse an existing public clip
            String name = file.getFileName().toString();
            return templates.contains(name.substring(0, name.length() - ".json".length()));
        }
        return false;
    }

    private Path nextFile() throws IOException {
        while (true) {
            if (cursor != null && cursor.hasNext()) return cursor.next();
            close();
            if (nextRoot == scanRoots.size()) { nextRoot = 0; return null; }
            Path directory = scanRoots.get(nextRoot++);
            if (Files.isDirectory(directory)) {
                scan = Files.walk(directory); // never follows symbolic links
                cursor = scan.iterator();
            }
        }
    }

    @Override
    public void close() {
        if (scan != null) scan.close();
        scan = null;
        cursor = null;
    }
}
