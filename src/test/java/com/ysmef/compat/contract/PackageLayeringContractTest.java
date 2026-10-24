package com.ysmef.compat.contract;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the package layering of the main sources: a package may only use packages in a lower
 * layer, so the packages cannot grow back into a cycle.
 *
 * <p>Before this test the main sources were one dependency cycle through thirteen packages: the
 * battle-mode and model-selection queries lived in {@code renderer} while the animation, runtime,
 * camera and layer code below it asked them; the package loader in {@code ysm} reached up into
 * the converter and the physics runtime; the packets and their handlers sat in two packages that
 * called each other; and the mesh draw and the runtime compile called the RealCamera bridge,
 * which reads both. {@code docs/ARCHITECTURE.md} asked for no new back edges, but nothing
 * checked it, and a refactor could not tell which of its moves actually removed a cycle.
 *
 * <p>The rule is read from source, like {@link MixinPackageContractTest}: imports and fully
 * qualified names in code count; comments and string literals do not, so a {@code {@link}} to a
 * higher layer is documentation, not a dependency. References inside one package are not edges.
 *
 * <p>Two deliberate exceptions:
 * <ul>
 *   <li>The mod entry class is the composition root: it wires config, network and model at
 *       startup, and every package may still use its {@code LOGGER} and {@code MODID}.</li>
 *   <li>{@link #KNOWN_BACK_EDGES}: the model package's remaining calls into the runtime it
 *       sits below. The list only shrinks - an entry whose edge no longer exists fails the
 *       test until it is deleted, so a fixed edge cannot quietly come back.</li>
 * </ul>
 */
class PackageLayeringContractTest {

    private static final String SOURCE_ROOT = "src/main/java";
    private static final String BASE = "com.ysmef.compat";
    private static final String ENTRY_CLASS = "YSMEpicFightCompat";

    /**
     * Lowest layer first, packages relative to {@value #BASE} ("" is the root package). A package
     * may use packages of lower layers only; two packages of one layer may not use each other.
     * A new package must be placed here - where it goes is the design decision this test exists
     * to force.
     */
    private static final List<List<String>> LAYERS = List.of(
            // the root package: the entry class's LOGGER/MODID, system flags, diagnostics switch
            List.of(""),
            // leaves: config, environment and input guards, other mods' claims, accessor mixin
            // interfaces (no logic, no project imports)
            List.of("config", "env", "input", "compat", "mixin.accessor"),
            // the YSM package format: scripts, then the container/geometry/physics declaration
            List.of("ysm.script"),
            List.of("ysm"),
            // packets and model transfer (protocol and handlers are one package)
            List.of("network"),
            // per-entity state queries: battle mode, selected model, model variables
            List.of("access"),
            List.of("animation"),
            // conversion, generated meshes and their registry
            List.of("model"),
            // compiled runtime models, animators, physics
            List.of("model.runtime"),
            // render backends and bridges that consume meshes and runtime models
            List.of("gpu", "realcamera", "renderer.layer"),
            List.of("cpu"),
            List.of("renderer", "gui"),
            List.of("eftlm"),
            // entry points into the game: events and mixins
            List.of("event", "mixin", "mixin.eftlm"));

    /**
     * Class-level edges from the model package into the runtime above it, frozen at the point
     * the rest of the package graph became acyclic. Conversion still borrows runtime rules (the
     * default-hidden bones, the shared joint pivots), the mesh draw still rebinds through the
     * runtime armature, and the mesh library still invalidates runtime caches directly. Each is
     * meant to move behind an interface or into a shared lower layer; delete its line here when
     * it does.
     */
    private static final Set<String> KNOWN_BACK_EDGES = Set.of(
            "model.EFMeshJsonWriter -> model.runtime.YSMRuntimeModel",
            "model.YSMMesh -> model.runtime.YSMRuntimeBridge",
            "model.YSMMesh -> model.runtime.YsmBindArmature",
            "model.YSMMeshLibrary -> model.runtime.YSMRuntimeModel",
            "model.YSMMeshLibrary -> model.runtime.YsmBindArmature",
            "model.YSMMeshLibrary -> model.runtime.YsmBoneOverrides",
            "model.YSMMeshLibrary -> model.runtime.YsmMeshSecondaryMotion",
            "model.YSMMeshLibrary -> model.runtime.YsmPhysicsOverrides",
            "model.YsmExtraFrameWriter -> model.runtime.YSMRuntimeModel",
            "model.YsmExtraFrameWriter -> model.runtime.YsmBindArmature");

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern IMPORT =
            Pattern.compile("^import\\s+(?:static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;", Pattern.MULTILINE);
    private static final Pattern QUALIFIED = Pattern.compile("(?<![\\w.])com\\.ysmef\\.compat(?:\\.\\w+)+");

    @Test
    void everyPackageDependsOnlyOnLowerLayers() throws IOException {
        Sources sources = Sources.read(locate(SOURCE_ROOT));
        Map<String, Integer> layerOf = layerIndex();
        List<String> problems = new ArrayList<>();

        for (String pkg : sources.packages()) {
            if (!layerOf.containsKey(pkg)) {
                problems.add("package '" + display(pkg) + "' is not placed in LAYERS");
            }
        }

        Set<String> seenKnown = new TreeSet<>();
        for (Edge edge : sources.edges()) {
            if (edge.fromClass().equals(ENTRY_CLASS) && edge.fromPackage().isEmpty()) {
                continue;
            }
            Integer from = layerOf.get(edge.fromPackage());
            Integer to = layerOf.get(edge.toPackage());
            if (from == null || to == null || to < from) {
                continue;
            }
            if (KNOWN_BACK_EDGES.contains(edge.label())) {
                seenKnown.add(edge.label());
                continue;
            }
            problems.add(edge.label() + " (" + display(edge.fromPackage()) + " is layer " + from + ", "
                    + display(edge.toPackage()) + " is layer " + to
                    + (from.equals(to) ? ": the same layer" : "") + ")");
        }

        for (String known : new TreeSet<>(KNOWN_BACK_EDGES)) {
            if (!seenKnown.contains(known)) {
                problems.add("KNOWN_BACK_EDGES lists '" + known + "', which no longer exists - delete the entry");
            }
        }

        assertTrue(problems.isEmpty(),
                "package layering broken (a package may only use lower layers, see LAYERS in this test):\n  "
                        + String.join("\n  ", problems));
    }

    /** Every package listed once, so a typo or a duplicate cannot hide a package from the rule. */
    @Test
    void layersNameEachPackageOnce() throws IOException {
        Set<String> listed = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();
        for (List<String> layer : LAYERS) {
            for (String pkg : layer) {
                if (!listed.add(pkg)) {
                    problems.add("'" + display(pkg) + "' is listed twice");
                }
            }
        }
        Set<String> existing = Sources.read(locate(SOURCE_ROOT)).packages();
        for (String pkg : listed) {
            if (!existing.contains(pkg)) {
                problems.add("'" + display(pkg) + "' is listed but has no sources");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** Guards against a wrong working directory making the rule pass by finding nothing. */
    @Test
    void theCheckActuallySeesTheSources() throws IOException {
        Sources sources = Sources.read(locate(SOURCE_ROOT));
        assertTrue(sources.classCount() > 100 && sources.edges().size() > 100,
                "expected this mod's sources under " + SOURCE_ROOT + ", found " + sources.classCount()
                        + " classes and " + sources.edges().size() + " cross-package edges");
    }

    private static Map<String, Integer> layerIndex() {
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < LAYERS.size(); i++) {
            for (String pkg : LAYERS.get(i)) {
                index.put(pkg, i);
            }
        }
        return index;
    }

    private static String display(String pkg) {
        return pkg.isEmpty() ? "(root)" : pkg;
    }

    private record Edge(String fromPackage, String fromClass, String toPackage, String toClass) {
        String label() {
            return qualified(fromPackage, fromClass) + " -> " + qualified(toPackage, toClass);
        }

        private static String qualified(String pkg, String cls) {
            return pkg.isEmpty() ? cls : pkg + "." + cls;
        }
    }

    /** The main sources as top-level classes (relative package -> class names) and their cross-package edges. */
    private record Sources(Map<String, Set<String>> classesByPackage, Set<Edge> edges) {

        static Sources read(Path root) throws IOException {
            Map<String, String> code = new TreeMap<>();
            Map<String, Set<String>> classesByPackage = new TreeMap<>();
            try (Stream<Path> files = Files.walk(root)) {
                for (Path file : (Iterable<Path>) files.filter(p -> p.toString().endsWith(".java"))::iterator) {
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    Matcher pkg = PACKAGE.matcher(text);
                    if (!pkg.find() || !(pkg.group(1).equals(BASE) || pkg.group(1).startsWith(BASE + "."))) {
                        continue;
                    }
                    String relative = relativePackage(pkg.group(1));
                    String name = file.getFileName().toString();
                    String cls = name.substring(0, name.length() - ".java".length());
                    classesByPackage.computeIfAbsent(relative, k -> new TreeSet<>()).add(cls);
                    code.put(relative + "#" + cls, stripCommentsAndStrings(text));
                }
            }

            Set<Edge> edges = new LinkedHashSet<>();
            for (Map.Entry<String, String> entry : code.entrySet()) {
                String fromPackage = entry.getKey().substring(0, entry.getKey().indexOf('#'));
                String fromClass = entry.getKey().substring(entry.getKey().indexOf('#') + 1);
                String body = entry.getValue();
                Set<String> referenced = new LinkedHashSet<>();
                Matcher imports = IMPORT.matcher(body);
                while (imports.find()) {
                    if (imports.group(2) != null) {
                        referenced.add(imports.group(1) + ".*");
                    } else {
                        referenced.add(imports.group(1));
                    }
                }
                Matcher qualified = QUALIFIED.matcher(body);
                while (qualified.find()) {
                    referenced.add(qualified.group());
                }
                for (String name : referenced) {
                    String[] target = resolve(name, classesByPackage);
                    if (target != null && !target[0].equals(fromPackage)) {
                        edges.add(new Edge(fromPackage, fromClass, target[0], target[1]));
                    }
                }
            }
            return new Sources(classesByPackage, edges);
        }

        Set<String> packages() {
            return classesByPackage.keySet();
        }

        int classCount() {
            return classesByPackage.values().stream().mapToInt(Set::size).sum();
        }

        /**
         * The longest prefix of a dotted name that is one of our top-level classes, as
         * {package, class}; a wildcard import resolves to its package ("*" as the class).
         * Null for anything outside this mod.
         */
        private static String[] resolve(String name, Map<String, Set<String>> classesByPackage) {
            if (!(name.equals(BASE) || name.startsWith(BASE + "."))) {
                return null;
            }
            if (name.endsWith(".*")) {
                String pkg = relativePackage(name.substring(0, name.length() - 2));
                return classesByPackage.containsKey(pkg) ? new String[]{pkg, "*"} : null;
            }
            String[] parts = name.split("\\.");
            for (int end = parts.length; end > 3; end--) {
                String pkg = relativePackage(String.join(".", java.util.Arrays.copyOfRange(parts, 0, end - 1)));
                String cls = parts[end - 1];
                if (classesByPackage.getOrDefault(pkg, Set.of()).contains(cls)) {
                    return new String[]{pkg, cls};
                }
            }
            return null;
        }

        private static String relativePackage(String pkg) {
            return pkg.equals(BASE) ? "" : pkg.substring(BASE.length() + 1);
        }
    }

    /**
     * The source with comments removed and string/char literals emptied, line breaks kept: a
     * name in a comment or a string is not a dependency.
     */
    static String stripCommentsAndStrings(String src) {
        StringBuilder out = new StringBuilder(src.length());
        int i = 0;
        int n = src.length();
        while (i < n) {
            char c = src.charAt(i);
            if (src.startsWith("//", i)) {
                int end = src.indexOf('\n', i);
                i = end < 0 ? n : end;
            } else if (src.startsWith("/*", i)) {
                int end = src.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                for (int k = i; k < end; k++) {
                    if (src.charAt(k) == '\n') {
                        out.append('\n');
                    }
                }
                i = end;
            } else if (src.startsWith("\"\"\"", i)) {
                int end = src.indexOf("\"\"\"", i + 3);
                end = end < 0 ? n : end + 3;
                out.append("\"\"");
                for (int k = i; k < end; k++) {
                    if (src.charAt(k) == '\n') {
                        out.append('\n');
                    }
                }
                i = end;
            } else if (c == '"' || c == '\'') {
                int k = i + 1;
                while (k < n && src.charAt(k) != c && src.charAt(k) != '\n') {
                    k += src.charAt(k) == '\\' ? 2 : 1;
                }
                out.append(c).append(c);
                i = k + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /** Resolve a path relative to the project directory, wherever the test is run from. */
    private static Path locate(String relative) {
        Path direct = Paths.get(relative);
        if (Files.isDirectory(direct)) {
            return direct;
        }
        Path here = Paths.get("").toAbsolutePath();
        for (Path candidate = here; candidate != null; candidate = candidate.getParent()) {
            Path resolved = candidate.resolve(relative);
            if (Files.isDirectory(resolved)) {
                return resolved;
            }
        }
        throw new IllegalStateException("could not locate " + relative + " from " + here);
    }
}
