package com.ysmef.compat.event;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.access.YSMModelAccess;
import com.ysmef.compat.model.library.YSMMeshLibrary;
import com.ysmef.compat.renderer.YSMPlayerRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.event.AddPackFindersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import yesman.epicfight.api.client.forgeevent.PatchedRenderersEvent;

/**
 * Client-side registration:
 * - hooks the YSM-aware patched renderer into Epic Fight's patched renderer registry
 * - registers the generated mesh resource pack (converted Epic Fight base meshes
 *   for every locally available YSM model, see YSMMeshLibrary)
 *
 * Conversion is fully lazy (OpenYSM-style): nothing is generated at startup.
 * YSMMeshLibrary converts each model on first use (background pool) and the
 * generated pack folder is a live PathPackResources, so mesh JSONs written
 * after the pack repository was built are picked up on demand.
 *
 * Epic Fight's own player patches (Server/Remote/LocalPlayerPatch) are intentionally
 * left untouched: they already handle combat animations and decide when Epic Fight
 * takes over rendering.
 */
@Mod.EventBusSubscriber(
        modid = YSMEpicFightCompat.MODID,
        bus = Mod.EventBusSubscriber.Bus.MOD,
        value = Dist.CLIENT
)
public class YSMCompatClientEvents {

    /**
     * Register the YSM-aware patched renderer for the player entity type.
     * LOWEST priority so this registration wins over other Epic Fight addons.
     *
     * <p>Winning the slot must not mean destroying what was in it: Epic Fight keeps
     * exactly one patched renderer per entity type, so anything registered earlier
     * would simply never be called again. Whatever provider held the slot is read
     * out of the event and handed to {@link YSMPlayerRenderer}, which passes players
     * this mod does not handle straight back to it. Ported from EpicYSM's
     * {@code PlayerRendererSlot} (MIT).
     */
    @SubscribeEvent(priority = net.minecraftforge.eventbus.api.EventPriority.LOWEST)
    public static void registerRenderer(PatchedRenderersEvent.Add event) {
        YSMPlayerRenderer.Previous previous = YSMPlayerRenderer.takePreviousProvider(event);
        event.addPatchedEntityRenderer(EntityType.PLAYER,
                (entityType) -> new YSMPlayerRenderer(event.getContext(), entityType, previous.renderer())
                        .initLayerLast(event.getContext(), entityType));
        YSMPlayerRenderer.rememberContext(event.getContext());

        YSMEpicFightCompat.LOGGER.info(
                "YSM-EF Compat: Registered YSMPlayerRenderer for Player entity{}",
                previous.description().isEmpty() ? "" : ", keeping " + previous.description() + " behind it");
    }

    /**
     * Register the generated mesh folder as an always-on client resource pack, so
     * Epic Fight's on-demand mesh loader can read the generated animmodels JSONs
     * (including ones written later by the lazy per-model conversion - the pack
     * is a folder pack and resolves resources live from disk).
     *
     * Only the pack skeleton (folder + pack.mcmeta) is prepared here; no model
     * is converted at startup.
     */
    @SubscribeEvent
    public static void addPackFinders(AddPackFindersEvent event) {
        if (event.getPackType() != PackType.CLIENT_RESOURCES) {
            return;
        }
        YSMMeshLibrary.preparePackFolder();
        event.addRepositorySource((consumer) -> {
            Pack pack = Pack.create(
                    "ysm_epicfight_compat_generated",
                    Component.literal("YSM-EF Generated Meshes"),
                    true,
                    (id) -> new PathPackResources(id, YSMMeshLibrary.getPackRoot(), true),
                    new Pack.Info(Component.literal("Generated Epic Fight base meshes for YSM models"), 15, FeatureFlags.VANILLA_SET),
                    PackType.CLIENT_RESOURCES,
                    Pack.Position.TOP,
                    false,
                    PackSource.BUILT_IN);
            if (pack != null) {
                consumer.accept(pack);
            }
        });
    }

    /**
     * Register the Real Camera API bind function during client setup. Doing
     * this here (not lazily from a render hook) is load-bearing: registering
     * while RealCamera iterates its function list - its probe functions render
     * the entity, which re-enters our render hooks - crashes with a
     * ConcurrentModificationException (verified in game).
     */
    @SubscribeEvent
    public static void onClientSetup(net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent event) {
        // Identify the loaded YSM build once, up front. All three known builds
        // share modId "yes_steve_model" and a version inside this mod's
        // [2.6,2.7) contract, so the verdict cannot come from the mod list or the
        // version range - yet it decides which render hooks and which capability
        // provider are reachable. Reporting it here (instead of letting whichever
        // feature asks first log a fragment) is what made the earlier
        // mis-attribution between the OpenYSM and ModernYSM lineages possible.
        com.ysmef.compat.ysm.YsmFork.reportAtStartup();
        // Same report-once-up-front reasoning for the runtime environment:
        // Android launchers and GL translation layers are where the untestable
        // field reports come from, so the log should identify them before any
        // feature fails. Host facts need no GL context; the GL probe needs the
        // render thread, so it rides enqueueWork ahead of the path registration
        // whose outcome it explains.
        com.ysmef.compat.env.EnvironmentCheck.reportHost();
        com.ysmef.compat.network.ModelTransferClient.setListener(YSMMeshLibrary::onModelAvailabilityChanged);
        com.ysmef.compat.gpu.YsmGpuRenderEnable.reportToggleLinkage();
        // Load the three skinning paths on purpose, and report which answered.
        //
        // Registration happens in each path's static initializer, so until now "which paths exist"
        // depended on what happened to touch each class first: the CPU path was loaded only by the
        // drawPosed mixin (so not at all with Epic Fight's use_compute_shader on), the GPU path only
        // because the CPU path called a static method on it (so it went with it), and the Iris path
        // had no caller at all and was unreachable in every configuration. The user-visible half of
        // that is silent: with GPU skinning off, enableGpuRender and -Dysm_ef_compat.force_cpu_render
        // do nothing and say nothing.
        //
        // enqueueWork puts this on the client/main thread, which is the render thread, and after
        // setup, so the paths are live before the first frame that can draw a converted mesh.
        event.enqueueWork(com.ysmef.compat.env.EnvironmentCheck::reportGlContext);
        // The mesh draw reaches the runtime (bind-armature rebind, script/physics evaluation, the
        // entity being drawn) only through this hook, so it must be live before that first frame too.
        event.enqueueWork(com.ysmef.compat.model.runtime.YSMRuntimeBridge::registerMeshRuntime);
        event.enqueueWork(YSMCompatClientEvents::registerRenderPaths);
        // Let other mods' appearance takeovers claim a player; this mod steps aside
        // for as long as they do (see LookOwners).
        com.ysmef.compat.compat.LookOwners.registerBuiltIn();
        // The mesh draw and the runtime compile reach RealCamera only through these hooks. Enqueued
        // like initApiFunction, so the bridge still loads on the main thread after setup, before
        // any model can be drawn or compiled.
        event.enqueueWork(com.ysmef.compat.realcamera.YsmRealCameraBridge::registerModelHooks);
        event.enqueueWork(com.ysmef.compat.realcamera.YsmRealCameraBridge::initApiFunction);
    }

    /**
     * Force the three skinning paths to load, then state which of them the draw path will find.
     *
     * <p>Loading is the registration (each path registers itself from its own static initializer);
     * the calls below exist for no other reason, which is why each path spells that out at its own
     * {@code ensureRegistered}. The log line is the point of doing it here rather than leaving it to
     * the call graph: "the fallback chain is not actually there" is otherwise invisible, and it is
     * the difference between a config toggle working and doing nothing.
     */
    private static void registerRenderPaths() {
        com.ysmef.compat.gpu.YsmGpuRenderPath.ensureRegistered();
        com.ysmef.compat.cpu.YsmCpuRenderPath.ensureRegistered();
        com.ysmef.compat.gpu.YsmIrisComputePath.ensureRegistered();
        boolean gpu = com.ysmef.compat.model.RenderBridgeRegistry.gpu() != null;
        boolean cpu = com.ysmef.compat.model.RenderBridgeRegistry.cpu() != null;
        boolean iris = com.ysmef.compat.model.RenderBridgeRegistry.iris() != null;
        if (gpu && cpu && iris) {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: skinning paths registered (gpu=true, cpu=true, irisCompute=true)");
        } else {
            // Not a warning: a missing path is only a problem if the config asks for it, and the
            // draw path falls back. But it must be visible, because that fallback is silent.
            YSMEpicFightCompat.LOGGER.warn(
                    "YSM-EF Compat: skinning paths registered (gpu={}, cpu={}, irisCompute={}); a false here "
                            + "means the corresponding path cannot be used however the config is set",
                    gpu, cpu, iris);
        }
    }

    /**
     * On resource reload (F3+T): drop the registered meshes, texture state and
     * compiled runtime models so the next mesh lookup re-validates and lazily
     * re-converts whatever changed (cheap for unchanged models: verified cache
     * restore).
     */
    @SubscribeEvent
    public static void onRegisterReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> {
            YSMModelAccess.clearCache();
            YSMMeshLibrary.invalidateAll();
            YSMMeshLibrary.preparePackFolder();
        });
    }
}
