package com.ysmef.compat.contract;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.NewArrayTree;
import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.util.JavacTask;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaCompiler;
import javax.tools.SimpleJavaFileObject;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Checks the actual class/method descriptors behind optional mixin injections.
 * A require=0 injection with a stale descriptor otherwise compiles and fails
 * silently at runtime. Alternate Open/Modern entry points are checked against
 * their matching jar when one is supplied to the test run.
 */
class MixinTargetSignatureTest {
    private static final Path MIXINS = Path.of("src/main/java/com/ysmef/compat/mixin");
    private static final Path MIXIN_CONFIG = Path.of("src/main/resources/ysm_epicfight_compat.mixins.json");
    private static final Path EFTLM_MIXIN_CONFIG =
            Path.of("src/main/resources/ysm_epicfight_compat.eftlm.mixins.json");
    private static final Pattern CLASS_TARGET = Pattern.compile(
            "@Mixin\\((?:value\\s*=\\s*)?([\\w.]+)\\.class|@Mixin\\(targets\\s*=\\s*\"([^\"]+)\"");
    /** Each group is one required feature; only explicit Mixin @Group annotations join alternatives. */
    static List<List<String>> methodTargetGroups(String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "signature contract requires a JDK");
        JavaFileObject input = new SimpleJavaFileObject(URI.create("string:///ContractInput.java"), JavaFileObject.Kind.SOURCE) {
            @Override public CharSequence getCharContent(boolean ignored) { return source; }
        };
        Map<String, List<String>> groups = new LinkedHashMap<>();
        try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            JavacTask parser = (JavacTask) compiler.getTask(new StringWriter(), files, null,
                    List.of("-proc:none"), null, List.of(input));
            for (CompilationUnitTree unit : parser.parse()) {
                for (Tree declaration : unit.getTypeDecls()) {
                    if (!(declaration instanceof ClassTree type)) continue;
                    for (Tree member : type.getMembers()) {
                        if (!(member instanceof MethodTree method)) continue;
                        String group = method.getName().toString();
                        List<String> targets = new ArrayList<>();
                        for (var annotation : method.getModifiers().getAnnotations()) {
                            for (var argument : annotation.getArguments()) {
                                if (!(argument instanceof AssignmentTree assignment)) continue;
                                if (annotation.getAnnotationType().toString().equals("Group")
                                        && assignment.getVariable().toString().equals("name")) {
                                    group = "group:" + ((LiteralTree) assignment.getExpression()).getValue();
                                } else if (assignment.getVariable().toString().equals("method")) {
                                    var expression = assignment.getExpression();
                                    if (expression instanceof LiteralTree literal) targets.add((String) literal.getValue());
                                    else if (expression instanceof NewArrayTree array) for (var value : array.getInitializers()) {
                                        targets.add((String) ((LiteralTree) value).getValue());
                                    }
                                } else if (assignment.getVariable().toString().equals("target")) {
                                    var expression = assignment.getExpression();
                                    if (expression instanceof AnnotationTree descriptor) targets.add(readDescriptor(descriptor));
                                    else if (expression instanceof NewArrayTree array) for (var value : array.getInitializers()) {
                                        targets.add(readDescriptor((AnnotationTree) value));
                                    }
                                }
                            }
                        }
                        if (!targets.isEmpty()) groups.computeIfAbsent(group, ignored -> new ArrayList<>()).addAll(targets);
                    }
                }
            }
        } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
        return List.copyOf(groups.values());
    }

    private static String readDescriptor(AnnotationTree descriptor) {
        String name = null, result = "V";
        var parameters = new ArrayList<String>();
        for (var argument : descriptor.getArguments()) {
            if (!(argument instanceof AssignmentTree assignment)) continue;
            switch (assignment.getVariable().toString()) {
                case "value" -> name = (String) ((LiteralTree) assignment.getExpression()).getValue();
                case "ret" -> result = descriptorOf(assignment.getExpression());
                case "args" -> {
                    if (assignment.getExpression() instanceof NewArrayTree array) {
                        array.getInitializers().forEach(value -> parameters.add(descriptorOf(value)));
                    } else parameters.add(descriptorOf(assignment.getExpression()));
                }
            }
        }
        assertTrue(name != null, "descriptor selector must have a method name");
        return name + "(" + String.join("", parameters) + ")" + result;
    }

    private static String descriptorOf(ExpressionTree literal) {
        String name = literal.toString().replaceAll("\\.class$", "");
        String primitive = switch (name) {
            case "boolean" -> "Z"; case "byte" -> "B"; case "char" -> "C"; case "short" -> "S";
            case "int" -> "I"; case "long" -> "J"; case "float" -> "F"; case "double" -> "D"; case "void" -> "V";
            default -> null;
        };
        if (primitive != null) return primitive;
        // Class literals in these selectors use full names; resolve nested event classes without initialization.
        while (true) {
            try { return org.objectweb.asm.Type.getDescriptor(Class.forName(name, false, MixinTargetSignatureTest.class.getClassLoader())); }
            catch (ClassNotFoundException missing) {
                int dot = name.lastIndexOf('.');
                if (dot < 0) throw new AssertionError("cannot resolve selector class literal: " + literal, missing);
                name = name.substring(0, dot) + "$" + name.substring(dot + 1);
            }
        }
    }

    @Test
    void descriptorSelectorsRetainArgumentsReturnTypeAndRuntimeGrouping() {
        String source = "class Example { @Group(name=\"feature\", min=1) "
                + "@Inject(target=@Desc(value=\"hook\", args={java.lang.String.class,int.class}, ret=boolean.class)) void one() {} "
                + "@Group(name=\"feature\", min=1) @Inject(target=@Desc(value=\"hook\")) void two() {} }";
        assertTrue(methodTargetGroups(source).equals(List.of(List.of("hook(Ljava/lang/String;I)Z", "hook()V"))));
    }

    @Test
    void selectorParsingKeepsNamedAndSrgAlternativesOfTheSameInjection() {
        String source = "class Example { @Inject(method = {\"applyValue()V\", \"m_5697_()V\"}) void hook() {} }";
        assertTrue(methodTargetGroups(source).equals(List.of(List.of("applyValue()V", "m_5697_()V"))));
    }

    @Test
    void anotherWorkingInjectionCannotHideAnUnmatchedFeature() {
        String source = "class Example { @Inject(method=\"working()V\") void first() {} "
                + "@Inject(method=\"missing()V\") void second() {} }";
        var groups = methodTargetGroups(source);
        assertTrue(groups.size() == 2);
        assertFalse(groups.stream().allMatch(group -> group.stream().anyMatch("working()V"::equals)));
    }

    @Test
    void onlyExplicitRuntimeGroupsPermitAlternativeForkHooks() {
        String source = "class Example { @Group(name=\"feature\", min=1) @Inject(method=\"old()V\") void oldHook() {} "
                + "@Group(name=\"feature\", min=1) @Inject(method=\"new()V\") void newHook() {} "
                + "@Inject(method=\"independent()V\") void other() {} }";
        assertTrue(methodTargetGroups(source).equals(List.of(List.of("old()V", "new()V"), List.of("independent()V"))));
    }

    @Test
    void aJarWithOnlyOneOfTwoIndependentHooksCannotPassTheRealContract(@TempDir Path directory) throws Exception {
        Files.writeString(directory.resolve("ExampleMixin.java"), """
                @Mixin(targets="example.Target") class ExampleMixin {
                    @Inject(method="working()V") void first() {}
                    @Inject(method="missing()V") void second() {}
                }
                """);
        var type = new org.objectweb.asm.ClassWriter(0);
        type.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "example/Target", null, "java/lang/Object", null);
        var method = type.visitMethod(Opcodes.ACC_PUBLIC, "working", "()V", null, null);
        method.visitCode(); method.visitInsn(Opcodes.RETURN); method.visitMaxs(0, 1); method.visitEnd();
        type.visitEnd();
        Path jar = directory.resolve("fixture.jar");
        try (var output = new ZipOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new ZipEntry("example/Target.class"));
            output.write(type.toByteArray()); output.closeEntry();
        }
        var problems = new ArrayList<String>();
        assertTrue(checkJar(jar, directory, ignored -> true, problems) == 1);
        assertTrue(problems.size() == 1 && problems.get(0).contains("missing()V"), problems.toString());
    }


    /**
     * Mixins whose target class is on the compile classpath (Epic Fight, Minecraft, or the optional
     * maid mods), so the Mixin annotation processor checks the {@code @Mixin} target at build time and
     * an unresolved target fails compilation. They are listed here so the coverage check below can
     * tell "validated by the compiler" from "nobody looks at it"; each must use a class literal, and
     * a class literal for a missing class cannot compile.
     */
    private static final Set<String> COMPILE_CLASSPATH_VERIFIED = Set.of(
            "AnimationManagerValidationMixin.java",
            "AnimationRegistryClientFilterMixin.java",
            "EpicFightRenderLivingEventMixin.java",
            "DiscreteInputActionTriggerMixin.java",
            "MouseHandlerMixin.java",
            "PPlayerRendererMixin.java",
            "RenderEngineEntityScopeMixin.java",
            "EntitySnapshotVisibilityMixin.java",
            "RenderSystemAccessorMixin.java",
            "RenderStateShardNameAccessorMixin.java",
            "SkinnedMeshCpuRenderMixin.java",
            "LivingEntityRendererLayersMixin.java",
            "YsmArmaturePoseMixin.java",
            "YsmMaidRendererMixin.java");

    @Test
    void compileClasspathTargetsHaveRealMethodsAndAccessorFields() throws IOException {
        var problems = new ArrayList<String>();
        for (String name : COMPILE_CLASSPATH_VERIFIED) {
            List<Path> files;
            try (var sources = Files.walk(MIXINS)) {
                files = sources.filter(path -> path.getFileName().toString().equals(name)).toList();
            }
            assertTrue(files.size() == 1, "expected one source for " + name);
            String text = Files.readString(files.get(0));
            Matcher target = CLASS_TARGET.matcher(text);
            assertTrue(target.find(), "cannot read class-literal target: " + name);
            String className = target.group(1);
            assertTrue(className != null, "expected class literal: " + name);
            String first = className.split("\\.", 2)[0];
            Matcher imported = Pattern.compile("(?m)^import\\s+([\\w.]+\\." + Pattern.quote(first) + ");").matcher(text);
            if (imported.find()) className = imported.group(1) + className.substring(first.length());
            var methods = new HashSet<String>();
            var fields = new HashSet<String>();
            String candidate = className;
            ClassReader reader = null;
            while (reader == null) {
                try (var input = getClass().getClassLoader().getResourceAsStream(candidate.replace('.', '/') + ".class")) {
                    if (input != null) reader = new ClassReader(input);
                }
                if (reader == null) {
                    int dot = candidate.lastIndexOf('.');
                    assertTrue(dot >= 0, "cannot resolve actual target bytecode: " + className);
                    candidate = candidate.substring(0, dot) + "$" + candidate.substring(dot + 1);
                }
            }
            reader.accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    methods.add(name + desc); return null;
                }
                @Override public org.objectweb.asm.FieldVisitor visitField(int access, String name, String desc, String signature, Object value) {
                    fields.add(name); return null;
                }
            }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            var groups = methodTargetGroups(text);
            for (var group : groups) if (group.stream().noneMatch(signature -> matchesMethod(methods, signature))) {
                problems.add(name + ": missing method feature " + group);
            }
            Matcher accessor = Pattern.compile("@Accessor\\((?:value\\s*=\\s*)?\"([^\"]+)\"").matcher(text);
            boolean hasAccessor = false;
            while (accessor.find()) {
                hasAccessor = true;
                if (!fields.contains(accessor.group(1))) problems.add(name + ": missing accessor field " + accessor.group(1));
            }
            assertTrue(!groups.isEmpty() || hasAccessor, "no selector or accessor checked: " + name);
        }
        assertTrue(problems.isEmpty(), problems.toString());
    }

    private static boolean matchesMethod(Set<String> methods, String signature) {
        return signature.indexOf('(') >= 0 ? methods.contains(signature)
                : methods.stream().anyMatch(method -> method.startsWith(signature + "("));
    }

    @Test
    void officialYsmTargetsMatchThePackagedJar() throws IOException {
        Path jar = Path.of("libs/ysm-2.6.5.jar");
        assertTrue(Files.isRegularFile(jar), "official YSM jar missing: " + jar);
        List<String> problems = new ArrayList<>();
        int checked = checkJar(jar, MixinTargetSignatureTest::isOfficialJarContractMixin, problems);
        assertTrue(checked >= 8, "the contract did not inspect the obfuscated YSM mixins");
        assertTrue(problems.isEmpty(), "official YSM mixin targets drifted: " + problems);
    }

    @Test
    void suppliedForkTargetsMatchTheirJar() throws IOException {
        String fork = System.getProperty("ysmef.fork", "").toLowerCase(java.util.Locale.ROOT);
        String jarPath = System.getProperty("ysmef.fork.jar", "");
        Assumptions.assumeTrue(!jarPath.isBlank(), "supply -Dysmef.fork.jar and -Dysmef.fork to check a fork");
        assertTrue(fork.equals("open") || fork.equals("modern"), "ysmef.fork must be open or modern");
        Path jar = Path.of(jarPath);
        assertTrue(Files.isRegularFile(jar), "fork jar missing: " + jar);
        List<String> problems = new ArrayList<>();
        int checked = checkJar(jar, path -> isSourceContractMixin(path, fork), problems);
        assertTrue(checked >= 12, "the contract did not inspect the " + fork + " mixins");
        assertTrue(problems.isEmpty(), fork + " YSM mixin targets drifted: " + problems);
    }

    @Test
    void suppliedForkTargetsMatchTheirSource() throws IOException {
        String fork = System.getProperty("ysmef.fork", "").toLowerCase(java.util.Locale.ROOT);
        String sourcePath = System.getProperty("ysmef.fork.source", "");
        Assumptions.assumeTrue(!sourcePath.isBlank(), "supply -Dysmef.fork.source and -Dysmef.fork");
        assertTrue(fork.equals("open") || fork.equals("modern"), "ysmef.fork must be open or modern");
        Path project = Path.of(sourcePath);
        Path javaRoot = fork.equals("open") ? project.resolve("src/main/java")
                : project.resolve("common/src/main/java");
        assertTrue(Files.isDirectory(javaRoot), "fork Java source missing: " + javaRoot);
        List<String> problems = new ArrayList<>();
        int checked = 0;
        try (Stream<Path> sources = Files.list(MIXINS)) {
            for (Path mixin : (Iterable<Path>) sources.filter(path -> isSourceContractMixin(path, fork))::iterator) {
                String name = mixin.getFileName().toString();
                String text = Files.readString(mixin, StandardCharsets.UTF_8);
                Matcher target = CLASS_TARGET.matcher(text);
                if (!target.find()) {
                    problems.add(name + ": no mixin class target found");
                    continue;
                }
                String className = target.group(1) != null ? target.group(1) : target.group(2);
                Path javaFile = javaRoot.resolve(className.replace('.', '/') + ".java");
                if (!Files.isRegularFile(javaFile) && fork.equals("modern")) {
                    javaFile = project.resolve("forge/src/main/java")
                            .resolve(className.replace('.', '/') + ".java");
                }
                if (!Files.isRegularFile(javaFile)) {
                    problems.add(name + ": source class " + className + " is absent");
                    continue;
                }
                List<SourceMethod> methods = sourceMethods(javaFile);
                List<List<String>> groups = methodTargetGroups(text);
                if (groups.isEmpty()) problems.add(name + ": no injection selectors were read");
                for (List<String> alternatives : groups) {
                    if (alternatives.stream().noneMatch(signature -> methods.stream().anyMatch(method -> method.matches(signature)))) {
                        problems.add(name + ": feature alternatives " + alternatives + " are absent from " + className);
                    }
                }
                checked++;
            }
        }
        assertTrue(checked >= 12, "too few fork mixins were checked: " + checked);
        assertTrue(problems.isEmpty(), fork + " YSM source targets drifted: " + problems);
    }

    /**
     * The mixin configurations are the single source of truth for which mixins ship. Every one of
     * them has to be checked by exactly one mechanism: the official YSM jar, a supplied fork's
     * source/jar, or the compiler (class-literal targets on the compile classpath). This test makes
     * that partition explicit.
     *
     * <p>Without it, the include predicates above are a name-prefix whitelist: a new fork mixin named
     * outside {@code OpenYsm*}/{@code YsmUnobf*}/{@code ModernYsm*} would be filtered out of every
     * check and the suite would stay green - the silent-drift failure mode the rest of this class
     * exists to prevent. Here it fails instead, with the name to classify.
     */
    @Test
    void everyConfiguredMixinIsCoveredBySomeContract() throws IOException {
        Set<String> configured = configuredMixinNames();
        assertTrue(configured.size() >= 38,
                "the mixin configurations named only " + configured.size() + " mixins; is the parser "
                        + "reading the right files? " + configured);

        Set<String> covered = new TreeSet<>();
        covered.addAll(officialContractMixinNames());
        covered.addAll(forkContractMixinNames("open"));
        covered.addAll(forkContractMixinNames("modern"));
        covered.addAll(COMPILE_CLASSPATH_VERIFIED);

        List<String> uncovered = configured.stream()
                .filter(name -> !covered.contains(name))
                .sorted()
                .toList();
        assertTrue(uncovered.isEmpty(),
                "these configured mixins are checked by no contract, so their targets can drift "
                        + "silently: " + uncovered + ". Add each to the official/fork predicate or to "
                        + "COMPILE_CLASSPATH_VERIFIED (with a class-literal @Mixin target).");

        List<String> stale = COMPILE_CLASSPATH_VERIFIED.stream()
                .filter(name -> !configured.contains(name))
                .sorted()
                .toList();
        assertTrue(stale.isEmpty(),
                "these names are listed as compiler-verified but are not in any mixin configuration: "
                        + stale);
    }

    /** Every mixin class name in the two shipped mixin configurations, as {@code Name.java}. */
    private static Set<String> configuredMixinNames() throws IOException {
        Set<String> names = new TreeSet<>();
        for (Path config : List.of(MIXIN_CONFIG, EFTLM_MIXIN_CONFIG)) {
            assertTrue(Files.isRegularFile(config), "mixin configuration missing: " + config);
            JsonObject root = JsonParser.parseString(Files.readString(config, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            for (String section : List.of("mixins", "client")) {
                if (!root.has(section)) {
                    continue;
                }
                for (var entry : root.getAsJsonArray(section)) {
                    String name = entry.getAsString();
                    names.add(name.substring(name.lastIndexOf('.') + 1) + ".java");
                }
            }
        }
        return names;
    }

    /** Mixin source files the official-jar check inspects (see {@link #isOfficialJarContractMixin}). */
    private static Set<String> officialContractMixinNames() throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> sources = Files.list(MIXINS)) {
            sources.filter(path -> path.toString().endsWith("Mixin.java"))
                    .filter(MixinTargetSignatureTest::isOfficialJarContractMixin)
                    .map(path -> path.getFileName().toString())
                    .forEach(names::add);
        }
        return names;
    }

    /** Mixin source files the supplied-fork checks inspect for the given fork. */
    private static Set<String> forkContractMixinNames(String fork) throws IOException {
        Set<String> names = new TreeSet<>();
        try (Stream<Path> sources = Files.list(MIXINS)) {
            sources.filter(path -> path.toString().endsWith("Mixin.java"))
                    .filter(path -> isSourceContractMixin(path, fork))
                    .map(path -> path.getFileName().toString())
                    .forEach(names::add);
        }
        return names;
    }

    /** The official-YSM-jar half of the contract; the four exclusions are branch-only targets. */
    private static boolean isOfficialJarContractMixin(Path source) {
        String name = source.getFileName().toString();
        return name.startsWith("Ysm")
                && !COMPILE_CLASSPATH_VERIFIED.contains(name)
                && !name.startsWith("YsmUnobf")
                && !name.equals("YsmExtraPlayerOverlayMixin.java")
                && !name.equals("YsmAnimationTransitionGuardMixin.java")
                && !name.equals("YsmLivingMovementPredicateMixin.java")
                && !name.equals("YsmRouletteConfigExpressionMixin.java");
    }

    private static boolean isSourceContractMixin(Path path, String fork) {
        String name = path.getFileName().toString();
        if (name.equals("ModernYsmCompatibilityWarningMixin.java")) {
            return fork.equals("modern");
        }
        if (name.equals("OpenYsmCompatibilityWarningMixin.java")) {
            return fork.equals("open");
        }
        return name.startsWith("OpenYsm") || name.startsWith("YsmUnobf")
                || name.equals("YsmExtraPlayerOverlayMixin.java")
                || name.equals("YsmAnimationTransitionGuardMixin.java")
                || name.equals("YsmLivingMovementPredicateMixin.java")
                || name.equals("YsmRouletteConfigExpressionMixin.java")
                || name.equals("YsmUnobfuscatedSliderExpressionMixin.java");
    }

    private record SourceMethod(String name, List<String> parameters, String returnType) {
        boolean matches(String signature) {
            int open = signature.indexOf('(');
            String expectedName = open < 0 ? signature : signature.substring(0, open);
            // Forge's production name for Screen#init; the supplied source uses Mojang mappings.
            if (expectedName.equals("m_7856_")) {
                expectedName = "init";
            }
            if (!name.equals(expectedName)) {
                return false;
            }
            if (open < 0) {
                return true;
            }
            int close = signature.indexOf(')', open);
            List<String> expected = descriptorTypes(signature.substring(open + 1, close));
            return parameters.equals(expected)
                    && returnType.equals(descriptorTypes(signature.substring(close + 1)).get(0));
        }
    }

    private static List<SourceMethod> sourceMethods(Path file) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertTrue(compiler != null, "source contract requires a JDK");
        try (var files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            var units = files.getJavaFileObjects(file.toFile());
            JavacTask task = (JavacTask) compiler.getTask(new StringWriter(), files, null,
                    List.of("-proc:none"), null, units);
            List<SourceMethod> methods = new ArrayList<>();
            for (CompilationUnitTree unit : task.parse()) {
                for (Tree declaration : unit.getTypeDecls()) {
                    if (declaration instanceof ClassTree type) {
                        for (Tree member : type.getMembers()) {
                            if (member instanceof MethodTree method && method.getReturnType() != null) {
                                methods.add(new SourceMethod(method.getName().toString(),
                                        method.getParameters().stream()
                                                .map(parameter -> simpleType(parameter.getType().toString())).toList(),
                                        simpleType(method.getReturnType().toString())));
                            }
                        }
                    }
                }
            }
            return methods;
        }
    }

    private static String simpleType(String type) {
        String raw = type.split("<", 2)[0];
        return raw.substring(raw.lastIndexOf('.') + 1);
    }

    private static List<String> descriptorTypes(String descriptor) {
        List<String> types = new ArrayList<>();
        for (int i = 0; i < descriptor.length(); ) {
            char code = descriptor.charAt(i++);
            if (code == 'L') {
                int end = descriptor.indexOf(';', i);
                assertTrue(end >= 0, "invalid descriptor: " + descriptor);
                String type = descriptor.substring(i, end);
                types.add(type.substring(Math.max(type.lastIndexOf('/'), type.lastIndexOf('$')) + 1));
                i = end + 1;
            } else {
                String type = switch (code) {
                    case 'V' -> "void";
                    case 'Z' -> "boolean";
                    case 'B' -> "byte";
                    case 'C' -> "char";
                    case 'S' -> "short";
                    case 'I' -> "int";
                    case 'J' -> "long";
                    case 'F' -> "float";
                    case 'D' -> "double";
                    default -> throw new IllegalArgumentException("unsupported descriptor: " + descriptor);
                };
                types.add(type);
            }
        }
        return types;
    }

    private static int checkJar(Path jarPath, java.util.function.Predicate<Path> include,
                                List<String> problems) throws IOException {
        return checkJar(jarPath, MIXINS, include, problems);
    }

    private static int checkJar(Path jarPath, Path sourceRoot, java.util.function.Predicate<Path> include,
                                List<String> problems) throws IOException {
        int checked = 0;
        try (ZipFile jar = new ZipFile(jarPath.toFile()); Stream<Path> sources = Files.list(sourceRoot)) {
            for (Path source : (Iterable<Path>) sources.filter(path -> path.toString().endsWith("Mixin.java"))
                    .filter(include)::iterator) {
                String text = Files.readString(source, StandardCharsets.UTF_8);
                Matcher target = CLASS_TARGET.matcher(text);
                if (!target.find()) {
                    problems.add(source.getFileName() + ": no mixin class target found");
                    continue;
                }
                String className = target.group(1) != null ? target.group(1) : target.group(2);
                ZipEntry entry = jar.getEntry(className.replace('.', '/') + ".class");
                if (entry == null) {
                    problems.add(source.getFileName() + ": class " + className + " is absent");
                    continue;
                }
                Set<String> methods = new HashSet<>();
                new ClassReader(jar.getInputStream(entry)).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                     String signature, String[] exceptions) {
                        methods.add(name + descriptor);
                        return null;
                    }
                }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);

                List<List<String>> targets = methodTargetGroups(text);
                for (List<String> alternatives : targets) {
                    boolean found = alternatives.stream().anyMatch(signature -> signature.indexOf('(') >= 0
                            ? methods.contains(signature)
                            : methods.stream().anyMatch(method -> method.startsWith(signature + "(")));
                    if (!found) problems.add(source.getFileName()
                            + ": method alternatives " + alternatives + " are absent from " + className);
                }
                if (targets.isEmpty()) {
                    problems.add(source.getFileName() + ": none of its method targets exists in " + className);
                }
                checked++;
            }
        }
        assertFalse(checked == 0 && problems.isEmpty(), "no mixin sources were examined");
        return checked;
    }
}
