package com.ysmef.compat.contract;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Handle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

/** Checks reachable bytecode, so moving forbidden work into another helper cannot hide it. */
class RuntimeBoundaryContractTest {
    private record Method(String owner, String name, String descriptor) {}
    private final Map<String, Map<Method, List<Method>>> classes = new HashMap<>();

    @Test
    void queuedTextureRequestsDoNotKeepEvictedEncodedArraysAlive() throws Exception {
        var requests = new ArrayList<String>();
        try (var input = getClass().getClassLoader().getResourceAsStream("com/ysmef/compat/model/TextureStore.class")) {
            assertNotNull(input);
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    if (!name.equals("ensureTextureUploaded")) return null;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... args) {
                            if (descriptor.endsWith("Ljava/lang/Runnable;")) requests.add(descriptor);
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        assertFalse(requests.isEmpty(), "the production decode submission must be examined");
        assertFalse(requests.stream().anyMatch(descriptor -> descriptor.contains("[B") || descriptor.contains("[I")),
                "queued decode work retains only location/token; encoded bytes belong to the texture store");
    }

    @Test
    void cacheQueryCannotReachDiskParsingCompilationOrAnExecutor() throws Exception {
        var root = new Method("com/ysmef/compat/model/runtime/YSMRuntimeModel", "getIfReady",
                "(Ljava/lang/String;)Lcom/ysmef/compat/model/runtime/YSMRuntimeModel;");
        Set<Method> reachable = reachable(root, new HashSet<>());
        assertTrue(reachable.size() > 1);
        assertFalse(reachable.stream().anyMatch(method -> method.owner().startsWith("java/nio/file/")
                || method.owner().startsWith("java/io/") || method.owner().contains("JsonParser")
                || method.owner().startsWith("java/util/concurrent/") || method.name().equals("compile")), reachable.toString());
    }

    @Test
    void asynchronousEvaluationCannotReadLiveEntitiesItemsOrMinecraftRegistries() throws Exception {
        var root = new Method("com/ysmef/compat/model/runtime/YSMPlayerAnimator", "evaluate",
                "(DLcom/ysmef/compat/model/runtime/AnimatorEvalInputs;)V");
        Set<Method> reachable = reachable(root, new HashSet<>());
        assertTrue(reachable.size() > 15, "must inspect the evaluator and its helpers");
        assertFalse(reachable.stream().anyMatch(method -> (method.owner().startsWith("net/minecraft/world/entity/")
                    && !method.owner().equals("net/minecraft/world/entity/Pose"))
                || method.owner().equals("net/minecraft/world/item/ItemStack")
                || method.owner().equals("net/minecraft/client/Minecraft")
                || method.owner().startsWith("net/minecraftforge/registries/")), reachable.toString());
    }

    private Set<Method> reachable(Method method, Set<Method> visited) throws IOException {
        if (!visited.add(method) || !method.owner().startsWith("com/ysmef/compat/")) return visited;
        Map<Method, List<Method>> methods = classes.get(method.owner());
        if (methods == null) {
            methods = readClass(method.owner());
            classes.put(method.owner(), methods);
        }
        for (Method called : methods.getOrDefault(method, List.of())) {
            reachable(called, visited);
            if (called.owner().equals("com/ysmef/compat/ysm/script/Molang$Env")) {
                // Env dispatch during evaluate() targets the same animator, not just the interface declaration.
                reachable(new Method("com/ysmef/compat/model/runtime/YSMPlayerAnimator", called.name(), called.descriptor()), visited);
            }
        }
        return visited;
    }

    private Map<Method, List<Method>> readClass(String owner) throws IOException {
        Map<Method, List<Method>> methods = new HashMap<>();
        try (var input = getClass().getClassLoader().getResourceAsStream(owner + ".class")) {
            assertNotNull(input, owner);
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    List<Method> calls = new ArrayList<>();
                    methods.put(new Method(owner, name, desc), calls);
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitMethodInsn(int opcode, String target, String name, String descriptor, boolean itf) {
                            calls.add(new Method(target, name, descriptor));
                        }
                        @Override public void visitFieldInsn(int opcode, String target, String name, String descriptor) {
                            calls.add(new Method(target, "field:" + name, descriptor));
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        return methods;
    }
}
