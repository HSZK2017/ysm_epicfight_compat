package com.ysmef.smoke;

import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.ysmef.compat.cpu.YsmCpuSkinShader;
import com.ysmef.compat.gpu.GlRenderState;
import com.ysmef.compat.gpu.YsmBoneSkinShader;
import com.ysmef.compat.model.RenderBridgeRegistry;
import com.ysmef.compat.model.TextureStore;
import com.ysmef.compat.ysm.YsmFork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import java.nio.file.Files;
import java.nio.file.Path;

/** Actual GL and optional-API checks. No world, production install, or fabricated pass result. */
final class RepairEffectChecks {
    private static String configScreen() {
        return YsmFork.fork() == YsmFork.Fork.LEGACY_YSM
                ? "O0o000o0oOoOoOoOOO0oOOoO" : "client.gui.ExtraPlayerConfigScreen";
    }

    private static final JsonObject result = new JsonObject();
    private static boolean finished;

    static boolean onFrame(int frame) throws Exception {
        if (finished) return true;
        try {
            if (frame == 1) {
                checkRuntime();
                startTextureUpload();
            }
            if (!checkTextureProgress(frame)) return false;
            result.addProperty("passed", true);
            finished = true;
            return true;
        } catch (Throwable failure) {
            result.addProperty("passed", false);
            result.addProperty("failure", failure.toString());
            throw failure;
        } finally {
            if (result.has("passed")) Files.writeString(Path.of("repair-effect-result.json"), result.toString());
        }
    }

    private static void checkRuntime() throws Exception {
        result.addProperty("gl", GL11.glGetString(GL11.GL_VERSION));
        result.addProperty("ysmFork", YsmFork.fork().name());
        require(YsmFork.fork().name().equals(System.getProperty("ysmef.smoke.expectedFork", "OPEN_YSM")),
                "the actual fork must match the requested smoke input");
        JsonArray transformedTargets = new JsonArray();
        String[] targets = YsmFork.fork() == YsmFork.Fork.LEGACY_YSM
                ? new String[]{"O0oOOo00o0oooOo0OoO0OOo0", "ooOOOoOO000oo0o00o00o000",
                        "O000O0O00ooo000O0oOOoo00", configScreen()}
                : new String[]{"client.event.ReplacePlayerRenderEvent", "client.event.ReplacePlayerHandRenderEvent",
                        "client.event.RenderFirstPlayerBackground", configScreen()};
        for (String target : targets) {
            Class.forName("com.elfmcys.yesstevemodel." + target, false, RepairEffectChecks.class.getClassLoader());
            transformedTargets.add(target);
        }
        result.add("transformedMixinTargets", transformedTargets);
        Class<?> snapshot = Class.forName("yesman.epicfight.api.utils.EntitySnapshot", false,
                RepairEffectChecks.class.getClassLoader());
        require(java.util.Arrays.stream(snapshot.getDeclaredMethods())
                        .anyMatch(m -> m.getName().contains("ysmef$captureVisibility")),
                "the snapshot constructor hook must be present in the transformed EF class");
        result.addProperty("snapshotHook", true);
        checkWarningFilter(result);
        checkConfigOption(result);
        Class<?> access = Class.forName("com.ysmef.compat.access.YsmAnimatableAccess");
        var resolve = access.getDeclaredMethod("resolveCapability");
        resolve.setAccessible(true);
        require(resolve.invoke(null) != null, "real YSM capability must resolve");
        result.addProperty("ysmCapability", true);
        require(RenderBridgeRegistry.cpu() != null && RenderBridgeRegistry.gpu() != null,
                "both render backends must actually be registered");
        require(YsmCpuSkinShader.isCapabilityAvailable() && YsmCpuSkinShader.ensureCompiled(),
                "CPU render shader must compile and link");
        require(YsmCpuSkinShader.program() != 0, "missing linked CPU program");
        result.addProperty("cpuShader", true);
        if (GL.getCapabilities().OpenGL43) {
            require(YsmBoneSkinShader.ensureCompiled(), "GPU render shader must compile and link");
            require(YsmBoneSkinShader.program() != 0, "missing linked GPU program");
            result.addProperty("gpuShader", true);
        } else result.addProperty("gpuShader", "unsupported context; not validated");
        checkGlRestore(result);
    }

    private static final String MODEL = "ysmef_smoke_texture";
    private static final int RED = 0xff0000ff, GREEN = 0x8000ff00; // NativeImage ABGR
    private static DynamicTexture uploaded;
    private static long deadline;

    private static void startTextureUpload() throws Exception {
        var location = TextureStore.locationOf(MODEL, "probe");
        try (var image = new NativeImage(2, 1, false)) {
            image.setPixelRGBA(0, 0, RED);
            image.setPixelRGBA(1, 0, GREEN);
            TextureStore.registerTexture(MODEL, "probe", location, image.asByteArray(), null);
        }
        require(!location.equals(TextureStore.drawableTexture(location)), "pending image must use fallback");
        TextureStore.ensureTextureUploaded(location);
        require(!TextureStore.isTextureUploaded(location), "upload must wait for the frame drain");
        deadline = System.nanoTime() + 15_000_000_000L;
    }

    /** Observe the normal render/client tick handlers. Calling their drains here would mask broken wiring. */
    private static boolean checkTextureProgress(int frame) {
        var location = TextureStore.locationOf(MODEL, "probe");
        var texture = Minecraft.getInstance().getTextureManager().getTexture(location, null);
        if (uploaded != null) {
            require(!TextureStore.isTextureUploaded(location), "eviction must invalidate the uploaded token");
            if (texture == null) {
                require(uploaded.getPixels() == null, "texture manager must close the native image");
                result.addProperty("textureReleasedFrame", frame);
                return true;
            }
            require(texture == uploaded && System.nanoTime() < deadline, "delayed texture release stalled");
            return false;
        }
        require(System.nanoTime() < deadline, "async texture upload stalled");
        if (!TextureStore.isTextureUploaded(location)) return false;
        require(texture instanceof DynamicTexture && location.equals(TextureStore.drawableTexture(location))
                && TextureStore.isTranslucentTexture(location), "manager registration and alpha detection");
        uploaded = (DynamicTexture) texture;
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        try (var pixels = new NativeImage(2, 1, false)) {
            RenderSystem.bindTexture(uploaded.getId());
            require(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) == 2
                    && GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT) == 1,
                    "uploaded texture dimensions");
            pixels.downloadTexture(0, false);
            require(pixels.getPixelRGBA(0, 0) == RED && pixels.getPixelRGBA(1, 0) == GREEN,
                    "GPU texels differ from the source PNG");
        } finally {
            RenderSystem.bindTexture(previous);
        }
        result.addProperty("textureReadbackFrame", frame);
        require(TextureStore.releaseTexturesOfModel(MODEL).contains(location)
                && Minecraft.getInstance().getTextureManager().getTexture(location, null) == uploaded,
                "eviction must schedule release without closing the current frame's image");
        return false;
    }

    /** Exercise the handler installed in the live class without opening any warning dialogs. */
    private static void checkWarningFilter(JsonObject result) throws Exception {
        String target = switch (YsmFork.fork()) {
            case LEGACY_YSM -> "OOoo00oOOoooooooooOooOOo";
            case OPEN_YSM -> "client.event.ClientSetupEvent";
            case MODERN_YSM -> "forge.ForgeClientSetupHooks";
            default -> throw new AssertionError("unknown YSM fork");
        };
        Class<?> owner = Class.forName("com.elfmcys.yesstevemodel." + target);
        var filter = java.util.Arrays.stream(owner.getDeclaredMethods())
                .filter(m -> m.getName().contains("ysmef$skipEpicFightWarning"))
                .findFirst().orElseThrow(() -> new AssertionError("missing warning hook on " + target));
        filter.setAccessible(true);
        for (String[] pair : new String[][]{{"epicfight", "Epic Fight"}, {"other", "Epic Fight"},
                {"epicfight", "Other"}, {"other", "Other"}}) {
            var callback = new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("warning", true);
            filter.invoke(null, pair[0], pair[1], callback);
            boolean expected = pair[0].equals("epicfight") && pair[1].equals("Epic Fight");
            require(callback.isCancelled() == expected, "incorrect cancellation for " + pair[0] + "/" + pair[1]);
        }
        result.addProperty("warningFilter", true);
    }

    private static void checkConfigOption(JsonObject result) throws Exception {
        Class<?> type = Class.forName("com.elfmcys.yesstevemodel." + configScreen());
        var screen = (net.minecraft.client.gui.screens.Screen)
                type.getConstructors()[0].newInstance((Object) null);
        screen.init(net.minecraft.client.Minecraft.getInstance(), 960, 540);
        if (YsmFork.fork() == YsmFork.Fork.MODERN_YSM) {
            checkModernConfig(screen, result);
            return;
        }
        var option = screen.children().stream()
                .filter(child -> child instanceof com.ysmef.compat.gui.YsmGpuRenderCheckbox)
                .map(child -> (net.minecraft.client.gui.components.AbstractWidget) child)
                .findFirst();
        require(option.isPresent(), "actual YSM screen must contain the injected GPU option");
        String loadingType = YsmFork.fork() == YsmFork.Fork.LEGACY_YSM
                ? "o0oOooooOoo0oOO0OOO0Oo0O" : "LoadingStateButton";
        var loading = screen.children().stream()
                .filter(child -> child.getClass().getSimpleName().equals(loadingType))
                .map(child -> (net.minecraft.client.gui.components.AbstractWidget) child)
                .findFirst();
        require(loading.isPresent() && loading.get().getY() >= option.get().getY() + option.get().getHeight(),
                "the GPU option must not overlap the existing loading-state button");
        boolean original = com.ysmef.compat.config.YSMCompatConfig.ENABLE_GPU_RENDER.get();
        try {
            // Dispatch through Minecraft's screen. This also catches an overlapping widget
            // consuming the click and exercises the production remapping of the override.
            var button = option.get();
            require(com.ysmef.compat.gpu.YsmGpuRenderEnable.isEnabled() == original,
                    "the initial render gate must match the saved setting");
            require(screen.mouseClicked(button.getX() + 5, button.getY() + 5, 0),
                    "the real screen must accept a click on the GPU checkbox");
            require(com.ysmef.compat.gpu.YsmGpuRenderEnable.isEnabled() != original,
                    "pressing the real checkbox must change the render gate");
        } finally {
            com.ysmef.compat.config.YSMCompatConfig.ENABLE_GPU_RENDER.set(original);
        }
        result.addProperty("gpuConfigOption", true);
    }

    private static void checkModernConfig(net.minecraft.client.gui.screens.Screen screen,
                                           JsonObject result) throws Exception {
        var groupsField = Class.forName("rip.ysm.gui.OptionScreen").getDeclaredField("groups");
        groupsField.setAccessible(true);
        boolean found = false;
        for (Object group : (Iterable<?>) groupsField.get(screen)) {
            for (Object row : (Iterable<?>) group.getClass().getMethod("getRows").invoke(group)) {
                Object option = row.getClass().getMethod("getOption").invoke(row);
                if (option == null) continue;
                var label = (net.minecraft.network.chat.Component) option.getClass().getMethod("getLabel").invoke(option);
                if (label.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents text
                        && text.getKey().endsWith(".use_gpu_renderer")) found = true;
            }
        }
        require(found, "ModernYSM must retain its own actual GPU option");
        var general = Class.forName("com.elfmcys.yesstevemodel.config.GeneralConfig");
        var gpu = (net.minecraftforge.common.ForgeConfigSpec.BooleanValue) general.getField("USE_GPU_RENDERER").get(null);
        var compatibility = (net.minecraftforge.common.ForgeConfigSpec.BooleanValue)
                general.getField("USE_COMPATIBILITY_RENDERER").get(null);
        boolean originalGpu = gpu.get(), originalCompatibility = compatibility.get();
        try {
            for (boolean[] values : new boolean[][]{{false, false}, {true, true}, {true, false}}) {
                gpu.set(values[0]); compatibility.set(values[1]);
                Thread.sleep(300); // The production reader deliberately caches config for 250 ms.
                require(com.ysmef.compat.gpu.YsmGpuRenderEnable.isEnabled() == (values[0] && !values[1]),
                        "the actual ModernYSM toggles must control the compat GPU gate");
            }
        } finally {
            gpu.set(originalGpu); compatibility.set(originalCompatibility);
        }
        result.addProperty("gpuConfigOption", true);
        result.addProperty("modernGpuToggleLinkage", true);
    }

    private static void checkGlRestore(JsonObject result) {
        var original = GlRenderState.capture();
        int source = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        int target = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        int targetAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        try {
            RenderSystem.enableBlend();
            RenderSystem.disableCull();
            RenderSystem.disableDepthTest();
            RenderSystem.depthMask(false);
            RenderSystem.blendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE, GL11.GL_ZERO, GL11.GL_ONE);
            var saved = GlRenderState.capture();
            RenderSystem.disableBlend();
            RenderSystem.enableCull();
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.defaultBlendFunc(); // Both direct render paths actually change these factors.
            GlRenderState.restore(saved);
            require(GL11.glIsEnabled(GL11.GL_BLEND) && !GL11.glIsEnabled(GL11.GL_CULL_FACE)
                    && !GL11.glIsEnabled(GL11.GL_DEPTH_TEST) && !GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK),
                    "GL boolean state must be restored");
            result.addProperty("glBooleanRestore", true);
            require(GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB) == GL11.GL_ONE
                    && GL11.glGetInteger(GL14.GL_BLEND_DST_RGB) == GL11.GL_ONE
                    && GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA) == GL11.GL_ZERO
                    && GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA) == GL11.GL_ONE,
                    "GL blend factors changed by the draw must be restored");
            result.addProperty("glBlendRestore", true);
        } finally {
            RenderSystem.blendFuncSeparate(source, target, sourceAlpha, targetAlpha);
            GlRenderState.restore(original);
        }
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
