package com.ysmef.compat.contract;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import static org.junit.jupiter.api.Assertions.*;

class RenderScopeTargetContractTest {
    @Test
    void entityScopeRedirectMatchesExactlyOneCallInTheActualEpicFightDependency() throws Exception {
        String mixin = Files.readString(Path.of("src/main/java/com/ysmef/compat/mixin/RenderEngineEntityScopeMixin.java"));
        var target = Pattern.compile("target\\s*=\\s*\"([^\"]+)\"").matcher(mixin);
        assertTrue(target.find());
        String invocation = target.group(1);
        var matches = new AtomicInteger();
        try (var input = getClass().getClassLoader().getResourceAsStream("yesman/epicfight/client/events/engine/RenderEngine.class")) {
            assertNotNull(input);
            new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                           String signature, String[] exceptions) {
                    if (!name.equals("renderEntityArmatureModel")) return null;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                            if (invocation.equals("L" + owner + ";" + name + desc)) matches.incrementAndGet();
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        assertEquals(1, matches.get(), "the exception-safe scope must wrap the real patched-renderer dispatch");
    }
}
