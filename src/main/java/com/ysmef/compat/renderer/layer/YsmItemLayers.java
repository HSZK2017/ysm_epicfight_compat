package com.ysmef.compat.renderer.layer;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.config.YSMCompatConfig;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import yesman.epicfight.client.renderer.patched.layer.PatchedItemInHandLayer;
import yesman.epicfight.client.renderer.patched.layer.PatchedLayer;
import yesman.epicfight.client.renderer.patched.layer.RenderOriginalModelLayer;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Finds the held-item layers of a patched player renderer and wraps each one in a
 * {@link YsmAnchoredItemLayer}, whoever registered it.
 *
 * <p>Epic Fight keeps a renderer's layers in a map keyed by the exact vanilla layer class
 * plus a list of custom layers, and any mod may change both after the renderer is built
 * (PatchedRenderersEvent.Modify). Running this before every layer pass catches each change
 * where every layer has to pass anyway, without a mixin or a class transformer per mod.
 * A layer draws held items when
 * <ul>
 *   <li>it is registered for a vanilla held-item layer ({@link ItemInHandLayer} or a subclass),</li>
 *   <li>it is Epic Fight's {@link PatchedItemInHandLayer} or a subclass of it, or</li>
 *   <li>its class, or a superclass, is listed in {@code extraWeaponLayerClasses}.</li>
 * </ul>
 */
public final class YsmItemLayers {

    private static final Set<String> WRAPPED_LOGGED = ConcurrentHashMap.newKeySet();
    private static volatile List<? extends String> cachedConfig;
    private static volatile Set<String> cachedExtraClasses = Set.of();

    private YsmItemLayers() {}

    /**
     * Wraps every held-item layer once. Vanilla held-item layers with no Epic Fight layer of
     * their own - a subclass another mod's renderer uses, which Epic Fight's exact-class
     * lookup would miss, or one Epic Fight could only draw as the vanilla model - first get
     * {@code defaultItemLayer}.
     *
     * @param patchedLayers  the renderer's vanilla layer class -&gt; Epic Fight layer map
     * @param customLayers   the renderer's custom layers
     * @param vanillaLayers  the classes of the vanilla renderer's layers being drawn
     * @param wrappers       per-renderer cache, so one delegate keeps one wrapper
     * @return whether anything changed
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static boolean wrapAll(Map<Class<?>, ? extends PatchedLayer> patchedLayers,
                                  List<? extends PatchedLayer> customLayers,
                                  Collection<Class<?>> vanillaLayers,
                                  Supplier<? extends PatchedLayer> defaultItemLayer,
                                  Map<PatchedLayer, YsmAnchoredItemLayer> wrappers) {
        Map<Class<?>, PatchedLayer> map = (Map<Class<?>, PatchedLayer>) patchedLayers;
        List<PatchedLayer> custom = (List<PatchedLayer>) customLayers;
        Set<String> extra = extraClasses();
        boolean changed = false;
        for (Class<?> vanilla : vanillaLayers) {
            Class<?> key = dispatchKey(vanilla);
            if (key != null && ItemInHandLayer.class.isAssignableFrom(key)) {
                PatchedLayer current = map.get(key);
                if (current == null || current instanceof RenderOriginalModelLayer) {
                    map.put(key, defaultItemLayer.get());
                    changed = true;
                }
            }
        }
        for (Map.Entry<Class<?>, PatchedLayer> entry : map.entrySet()) {
            if (drawsHeldItems(entry.getKey(), entry.getValue(), extra)) {
                entry.setValue(wrap(entry.getValue(), wrappers));
                changed = true;
            }
        }
        for (int i = 0; i < custom.size(); i++) {
            if (drawsHeldItems(null, custom.get(i), extra)) {
                custom.set(i, wrap(custom.get(i), wrappers));
                changed = true;
            }
        }
        return changed;
    }

    /** The class Epic Fight looks a vanilla layer up by: anonymous classes use their superclass. */
    static Class<?> dispatchKey(Class<?> vanillaLayer) {
        return vanillaLayer != null && vanillaLayer.isAnonymousClass() ? vanillaLayer.getSuperclass() : vanillaLayer;
    }

    /** Whether {@code layer}, registered under {@code key} (null for a custom layer), draws held items. */
    static boolean drawsHeldItems(Class<?> key, Object layer, Set<String> extraClasses) {
        if (layer == null || layer instanceof YsmAnchoredItemLayer) {
            return false;
        }
        if (key != null && ItemInHandLayer.class.isAssignableFrom(key)) {
            return true;
        }
        if (layer instanceof PatchedItemInHandLayer) {
            return true;
        }
        for (Class<?> type = layer.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            if (extraClasses.contains(type.getName())) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static YsmAnchoredItemLayer wrap(PatchedLayer layer, Map<PatchedLayer, YsmAnchoredItemLayer> wrappers) {
        YsmAnchoredItemLayer wrapper = wrappers.get(layer);
        if (wrapper == null) {
            wrapper = new YsmAnchoredItemLayer(layer);
            wrappers.put(layer, wrapper);
            if (WRAPPED_LOGGED.add(layer.getClass().getName())) {
                YSMEpicFightCompat.LOGGER.info(
                        "YSM-EF Compat: held-item layer {} now draws with YSM hand poses", layer.getClass().getName());
            }
        }
        return wrapper;
    }

    /** A fresh wrapper cache for one renderer. */
    @SuppressWarnings("rawtypes")
    public static Map<PatchedLayer, YsmAnchoredItemLayer> newWrapperCache() {
        return new IdentityHashMap<>();
    }

    private static Set<String> extraClasses() {
        List<? extends String> configured;
        try {
            configured = YSMCompatConfig.EXTRA_WEAPON_LAYER_CLASSES.get();
        } catch (RuntimeException notLoaded) {
            // The config is read before the client config file has loaded (or in tests).
            configured = YSMCompatConfig.EXTRA_WEAPON_LAYER_CLASSES.getDefault();
        }
        if (configured != cachedConfig) {
            Set<String> names = ConcurrentHashMap.newKeySet();
            for (String name : configured) {
                names.add(name.trim());
            }
            cachedExtraClasses = names;
            cachedConfig = configured;
        }
        return cachedExtraClasses;
    }
}
