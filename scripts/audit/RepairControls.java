import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.List;

/** Each check runs twice with fresh project classes. No modified bytecode is written to disk. */
public final class RepairControls {
    private static final String ROOT = "com.ysmef.compat.";
    private record Check(String owner, String operation, String test, String assertion) {}

    private static final List<Check> CHECKS = List.of(
        new Check("model.library.LocalSkinProfile", "apply",
                "model.library.LocalSkinProfileTest", "onlyPaintedIndicesChangeAndPivotsTravelWithThem"),
        new Check("gpu.YsmGpuMesh", "putSkin",
                "gpu.YsmGpuWeightsTest", "packedInfluencesFollowTheVertexAndKeepTheirExactSlots"),
        new Check("model.runtime.ConnectedCloth", "constrain",
                "model.runtime.ConnectedClothTest", "anImpulseReachesBothNeighboursAcrossTheWrapAndTheNextRow"),
        new Check("model.ClothSurface", "publish",
                "model.runtime.ConnectedClothTest", "weightedPoseAndHeldLodAreIndependentPerEntity"),
        new Check("model.runtime.LayerContact", "crossing",
                "model.runtime.LayerContactTest", "crossedEdgesWithoutAnyContainedCornerStillRequireSeparation"),
        new Check("model.runtime.ClothLayers", "project",
                "model.runtime.ClothLayersTest", "threeLayersResolveInsideOutInEitherWindingAndDoNotMoveTheSkirt"),
        new Check("model.ClothSurface", "setResolvedLayers",
                "model.runtime.ClothLayersTest", "threeLayersResolveInsideOutInEitherWindingAndDoNotMoveTheSkirt"),
        new Check("model.TextureDecoder", "compressed",
                "model.TextureCodecTest", "bundledDecodersPreserveAlphaAndChannelOrder"),
        new Check("ysm.YsmModelPackage", "readFolderTextures",
                "ysm.FolderTextureSelectionTest", "declaredPathAndCaseSurviveFolderIndexAndRegistration"),
        new Check("model.TextureStore$TextureAliases", "resolve",
                "ysm.FolderTextureSelectionTest", "declaredPathAndCaseSurviveFolderIndexAndRegistration"),
        new Check("model.TextureDimensions", "validatePng",
                "model.TextureCodecTest", "nativePngReadRequiresCompleteEncodedChunks"),
        new Check("model.GeneratedPack$StagedFiles", "removeOnPublish",
                "model.TextureCodecTest", "brokenSkinsInvalidateOnlyOnPublishAndRecoverOnReplacement"),
        new Check("model.runtime.YsmMeshSecondaryMotion", "lastPosedLever",
                "model.runtime.YsmSegmentDeltaTest", "collisionQuestionsAlsoFollowNonUniformModelScaling"),
        new Check("model.runtime.YsmMeshSecondaryMotion", "lastDisplacement",
                "model.runtime.YsmSegmentDeltaTest", "collisionQuestionsAlsoFollowNonUniformModelScaling"),
        new Check("model.TextureStore", "isImageExtension",
                "model.TextureStoreTextureIndexTest", "folderSkinsResolveTheirOwnFilenameBeforeTheFirstTextureFallback"),
        new Check("model.TextureStore", "ensureTextureUploaded",
                "model.TextureUploadAdmissionTest", "oversizedImageIsRejectedBeforeNativeDecodeAndCannotBecomeASynchronousEfFallback"),
        new Check("network.ModelTransferClient", "onChunk",
                "network.ModelTransferBackpressureTest", "realPacketHandlerBoundsRetainedPayloadWhileTheIoWorkerIsBlocked"),
        new Check("model.runtime.PhysicsFrameGate", "advance",
                "model.runtime.PhysicsFrameGateTest", "overlayAndCapturePassesDoNotAdvanceTheSimulationOrItsLodParity"),
        new Check("model.runtime.YSMRuntimeModel", "getIfReady",
                "model.runtime.RuntimeCameraPublicationTest", "revokedPreloadCannotNotifyCameraAfterReplacementPublishes"),
        new Check("model.runtime.RenderScope", "current",
                "model.runtime.RenderScopeTest", "cancelledRenderAndMultiplePassesHaveTheSameOuterLifetime"),
        new Check("model.library.ModelLoadRegistry", "ready",
                "model.library.ModelLoadRegistryTest", "replacementAndFailedLoadsCanRetryWithoutAcceptingAnOldRegistration"),
        new Check("model.GeneratedPack", "deleteCacheFileIfOld",
                "model.library.GeneratedCacheMaintenanceTest", "keepsUnvisitedValidModelsLiveJobsAndFreshFilesWhileCollectingOldOrphans"),
        new Check("util.ByteBudget", "tryReserve",
                "util.ByteBudgetTest", "liveWorkKeepsItsReservationAcrossLimitChangesAndRepeatedCleanup"),
        new Check("model.runtime.YsmMeshSecondaryMotion", "mutate-limit",
                "model.runtime.YsmSegmentDeltaTest", "aBoneLimitConstrictsTheActualDirectionAndTheDrawnTransformTogether"),
        new Check("model.runtime.YsmDynamicBoneSolver", "mutate-pose-limit",
                "model.runtime.YsmSegmentDeltaTest", "collisionQueriesRespectTheFinalPoseLimitWhenGravityAndPoseFaceOppositeWays"),
        new Check("model.runtime.YsmDynamicBoneSolver", "projectCoupledSegment",
                "model.runtime.YsmSegmentDeltaTest", "collisionQuestionsUseTheSameXyzReaderWhenAnEfPoseHasANoncanonicalFourthRow"),
        new Check("cpu.YsmCpuRenderPath", "skinVertexRigid",
                "cpu.YsmCpuSkinningTest", "rigidSkinningWritesCameraSpacePositionsUvsAndNormalizedNormals"),
        new Check("cpu.YsmCpuRenderPath", "skinVertexWeighted",
                "cpu.YsmCpuSkinningTest", "weightedSkinningAppliesThePartDeltaBeforeBothJointTransforms"),
        new Check("model.SnapshotVisibility", "capture",
                "model.SnapshotVisibilityTest", "interleavedSnapshotsRestoreTheirOwnMaskOnEveryDraw"),
        new Check("model.SnapshotVisibility", "restore",
                "model.SnapshotVisibilityTest", "interleavedSnapshotsRestoreTheirOwnMaskOnEveryDraw"),
        new Check("model.runtime.YsmCollisionPointProbeTest$RecordingColliders", "fullySkipped",
                "model.runtime.YsmCollisionPointProbeTest", "recorderSeparatesSkippedVolumesFromMissesAndRealHitsAcrossFrames")
    );

    public static void main(String[] args) throws Exception {
        for (Check check : CHECKS) run(check, false);
        System.out.println("Passed all " + CHECKS.size() + " unmodified controls");
        for (Check check : CHECKS) run(check, true);
        System.out.println("Detected all " + CHECKS.size() + " broken variants");
    }

    private static void run(Check check, boolean broken) throws Exception {
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        var loader = new ProjectLoader(broken ? check : null);
        try {
            thread.setContextClassLoader(loader);
            var selector = DiscoverySelectors.selectMethod(loader.loadClass(ROOT + check.test), check.assertion);
            var request = LauncherDiscoveryRequestBuilder.request().selectors(selector).build();
            var listener = new SummaryGeneratingListener();
            LauncherFactory.create().execute(request, listener);
            var summary = listener.getSummary();
            var failures = summary.getFailures();
            boolean expected = broken
                    ? loader.modified && failures.size() == 1 && summary.getTestsFailedCount() == 1
                      && failures.get(0).getTestIdentifier().getSource().orElse(null) instanceof MethodSource source
                      && source.getClassName().equals(ROOT + check.test) && source.getMethodName().equals(check.assertion)
                      && failures.get(0).getException() instanceof AssertionError error
                      && error.getCause() == null
                    : failures.isEmpty() && summary.getTestsSucceededCount() == 1;
            if (summary.getTestsFoundCount() != 1 || !expected) {
                var out = new PrintWriter(System.err, true);
                summary.printTo(out);
                summary.printFailuresTo(out);
                throw new AssertionError("Unexpected result for " + check + " broken=" + broken);
            }
            if (broken) System.out.println(check.owner + "." + check.operation + " rejected by "
                    + check.assertion + " -> " + failures.get(0).getException().getMessage());
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    // Reload the complete mod namespace, including package-private tests. Forge and JUnit stay shared.
    private static final class ProjectLoader extends ClassLoader {
        private final Check check;
        private boolean modified;

        ProjectLoader(Check check) {
            super(RepairControls.class.getClassLoader());
            this.check = check;
        }

        @Override
        protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(ROOT)) return super.loadClass(name, resolve);
            Class<?> type = findLoadedClass(name);
            if (type == null) {
                try (var stream = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                    if (stream == null) throw new ClassNotFoundException(name);
                    byte[] bytes = stream.readAllBytes();
                    if (check != null && name.equals(ROOT + check.owner)) {
                        bytes = breakOperation(bytes, check.operation);
                        modified = true;
                    }
                    type = defineClass(name, bytes, 0, bytes.length);
                } catch (IOException ex) {
                    throw new ClassNotFoundException(name, ex);
                }
            }
            if (resolve) resolveClass(type);
            return type;
        }
    }

    private static byte[] breakOperation(byte[] input, String operation) {
        ClassWriter writer = new ClassWriter(0);
        int[] changes = {0};
        new ClassReader(input).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                var output = super.visitMethod(access, name, desc, signature, exceptions);
                if (operation.equals("mutate-pose-limit") && name.equals("update")
                        && desc.endsWith("Lorg/joml/Matrix4f;F)V")) {
                    // Replace only loads of the last parameter (the pose cap), keeping gravity intact.
                    int lastSlot = Type.getArgumentsAndReturnSizes(desc) / 4 - 1;
                    return new MethodVisitor(Opcodes.ASM9, output) {
                        @Override public void visitVarInsn(int opcode, int slot) {
                            if (opcode == Opcodes.FLOAD && slot == lastSlot) {
                                super.visitLdcInsn(Float.POSITIVE_INFINITY);
                                changes[0]++;
                            } else super.visitVarInsn(opcode, slot);
                        }
                    };
                }
                if ((operation.equals("lastPosedLever") || operation.equals("lastDisplacement"))
                        && name.equals("resolveSegment")) {
                    return new MethodVisitor(Opcodes.ASM9, output) {
                        boolean measurement;
                        @Override public void visitFieldInsn(int opcode, String owner, String field, String descriptor) {
                            super.visitFieldInsn(opcode, owner, field, descriptor);
                            if (field.equals(operation) && descriptor.equals("[F")) measurement = true;
                        }
                        @Override public void visitInsn(int opcode) {
                            if (measurement && opcode == Opcodes.FASTORE) {
                                super.visitInsn(Opcodes.POP);
                                super.visitInsn(Opcodes.FCONST_0);
                                measurement = false;
                                changes[0]++;
                            }
                            super.visitInsn(opcode);
                        }
                    };
                }
                if (operation.equals("mutate-limit") && name.equals("resolveSegment")) {
                    return new MethodVisitor(Opcodes.ASM9, output) {
                        boolean limit;

                        @Override public void visitFieldInsn(int opcode, String owner, String field, String descriptor) {
                            super.visitFieldInsn(opcode, owner, field, descriptor);
                            if (field.equals("limit") && descriptor.equals("[F")) limit = true;
                        }

                        @Override public void visitInsn(int opcode) {
                            super.visitInsn(opcode);
                            if (limit && opcode == Opcodes.FALOAD) {
                                super.visitInsn(Opcodes.POP);
                                super.visitLdcInsn(Float.POSITIVE_INFINITY);
                                limit = false;
                                changes[0]++;
                            }
                        }
                    };
                }
                if (!name.equals(operation)) return output;
                // Disable all overloads, providing a legal empty/false result for each.
                changes[0]++;
                output.visitCode();
                switch (Type.getReturnType(desc).getSort()) {
                    case Type.VOID -> output.visitInsn(Opcodes.RETURN);
                    case Type.BOOLEAN -> {
                        output.visitInsn(Opcodes.ICONST_0);
                        output.visitInsn(Opcodes.IRETURN);
                    }
                    case Type.OBJECT -> {
                        output.visitInsn(Opcodes.ACONST_NULL);
                        output.visitInsn(Opcodes.ARETURN);
                    }
                    default -> throw new IllegalArgumentException(desc);
                }
                output.visitMaxs(1, Type.getArgumentsAndReturnSizes(desc) / 4);
                output.visitEnd();
                return null;
            }
        }, 0);
        if (changes[0] == 0 || operation.equals("mutate-limit") && changes[0] != 1
                || operation.equals("mutate-pose-limit") && changes[0] < 2) {
            throw new IllegalStateException("Expected mutation site missing or changed for " + operation);
        }
        return writer.toByteArray();
    }
}
