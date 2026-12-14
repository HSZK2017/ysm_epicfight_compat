package com.ysmef.smoke;

import com.mojang.blaze3d.vertex.PoseStack;
import com.ysmef.compat.model.DrawPass;
import com.ysmef.compat.model.TextureStore;
import com.ysmef.compat.model.runtime.YSMRuntimeBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import sun.misc.Unsafe;
import yesman.epicfight.api.asset.AssetAccessor;
import yesman.epicfight.api.client.model.Mesh;
import yesman.epicfight.client.ClientEngine;
import yesman.epicfight.client.renderer.patched.entity.PatchedEntityRenderer;
import yesman.epicfight.world.capabilities.entitypatch.LivingEntityPatch;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Runs against the actual Forge/Mixin client; never loads a world or enters the release artifact. */
@Mod("ysmef_architecture_smoke")
public final class ArchitectureSmoke {
    private static boolean checked;
    private static int frames;
    private static boolean completed;
    private static int settledFrames;
    private static String lastScreen = "";
    private static final boolean EFFECTS = Boolean.getBoolean("ysmef.smoke.effects");
    private static final Path RESULT = Path.of("architecture-smoke-result.json");

    public ArchitectureSmoke() {
        FMLJavaModLoadingContext.get().getModEventBus().addListener(this::setup);
        MinecraftForge.EVENT_BUS.addListener(this::renderTick);
        var watchdog = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "ysm-architecture-smoke-watchdog");
            thread.setDaemon(true);
            return thread;
        });
        watchdog.schedule(() -> {
            fail("client timeout");
        }, 2, java.util.concurrent.TimeUnit.MINUTES);
    }

    private void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            try {
                require(Files.isRegularFile(TextureStore.PACK_ROOT.resolve("pack.mcmeta")),
                        "generated pack metadata exists on first startup");
                checkScopes();
                ResourceLocation texture = ResourceLocation.withDefaultNamespace("smoke");
                require(DrawPass.of(RenderType.entityCutoutNoCull(texture), Mesh.DrawingFunction.NEW_ENTITY,
                        false, false).allowsDirectMaterial(), "normal material accessor");
                require(!DrawPass.of(RenderType.eyes(texture), Mesh.DrawingFunction.NEW_ENTITY,
                        false, false).allowsDirectMaterial(), "custom shader preservation");
                require(!DrawPass.of(RenderType.entityCutoutNoCull(texture), Mesh.DrawingFunction.NEW_ENTITY,
                        true, false).allowsDirectMaterial(), "camera capture preservation");
                checked = true;
            } catch (Throwable failure) {
                failure.printStackTrace();
                fail("client assertions: " + failure);
            }
        });
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void checkScopes() throws Exception {
        var field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        Unsafe unsafe = (Unsafe) field.get(null);
        // Only identity and getType() are used. No entity tick/world/registry state is read.
        LivingEntity entity = (LivingEntity) unsafe.allocateInstance(ArmorStand.class);
        LivingEntity outer = (LivingEntity) unsafe.allocateInstance(ArmorStand.class);
        var engine = ClientEngine.getInstance().renderEngine;
        var cacheField = engine.getClass().getDeclaredField("entityRendererCache");
        cacheField.setAccessible(true);
        Map cache = (Map) cacheField.get(engine);
        ProbeRenderer probe = new ProbeRenderer();
        Object previous = cache.put(null, probe);
        try {
            // Actual transformed RenderEngine dispatch, including a cancelled/zero-draw render.
            for (int passCount : new int[]{0, 3}) {
                probe.passes = passCount;
                engine.renderEntityArmatureModel(entity, null, null, null, null, 0, 0);
                require(YSMRuntimeBridge.getCurrentEntity() == null, "scope closed after render");
            }
            probe.fail = true;
            YSMRuntimeBridge.withEntity(outer, () -> {
                try {
                    engine.renderEntityArmatureModel(entity, null, null, null, null, 0, 0);
                    throw new AssertionError("renderer failure was swallowed");
                } catch (ProbeFailure expected) {
                    require(YSMRuntimeBridge.getCurrentEntity() == outer, "nested scope restored after failure");
                }
            });
            require(YSMRuntimeBridge.getCurrentEntity() == null, "outer scope closed");
        } finally {
            if (previous == null) cache.remove(null);
            else cache.put(null, previous);
        }
    }

    private void renderTick(TickEvent.RenderTickEvent event) {
        if (!checked || completed || event.phase != TickEvent.Phase.END) return;
        Minecraft client = Minecraft.getInstance();
        ++frames;
        try {
            boolean ready = !EFFECTS || RepairEffectChecks.onFrame(frames);
            String screen = client.screen == null ? "" : client.screen.getClass().getSimpleName();
            if (client.getOverlay() != null || screen.isEmpty() || !screen.equals(lastScreen)) {
                settledFrames = 0;
                lastScreen = screen;
                return;
            }
            if (++settledFrames < 5 || frames < 20) return;
            require(screen.equals("TitleScreen") || screen.equals("AccessibilityOnboardingScreen"),
                    "unexpected startup screen " + screen);
            if (!ready) return;
            writeResult(true, "");
            completed = true;
            client.stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            fail(failure.toString());
        }
    }

    private static void writeResult(boolean passed, String reason) throws java.io.IOException {
        var result = new com.google.gson.JsonObject();
        result.addProperty("passed", passed);
        result.addProperty("screen", lastScreen);
        result.addProperty("frames", frames);
        result.addProperty("settledFrames", settledFrames);
        result.addProperty("packMetadata", checked);
        result.addProperty("scopes", checked);
        result.addProperty("materialAccessor", checked);
        if (!passed) result.addProperty("reason", reason);
        Files.writeString(RESULT, result.toString());
        if (EFFECTS) RepairEffectChecks.finish(passed, lastScreen, reason);
    }

    private static void fail(String reason) {
        try { writeResult(false, reason); }
        catch (Throwable failure) { failure.printStackTrace(); }
        Runtime.getRuntime().halt(1);
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }

    private static final class ProbeFailure extends RuntimeException {}

    @SuppressWarnings("rawtypes")
    private static final class ProbeRenderer extends PatchedEntityRenderer {
        int passes;
        boolean fail;
        @Override public AssetAccessor getDefaultMesh() { return null; }
        @Override public void render(LivingEntity entity, LivingEntityPatch patch, EntityRenderer renderer,
                                     MultiBufferSource buffer, PoseStack stack, int light, float partialTick) {
            require(YSMRuntimeBridge.getCurrentEntity() == entity, "outer render entry scope");
            for (int i = 0; i < passes; i++) require(YSMRuntimeBridge.getCurrentEntity() == entity, "multi-pass scope");
            if (fail) throw new ProbeFailure();
        }
    }
}
