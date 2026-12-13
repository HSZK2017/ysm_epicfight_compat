package com.ysmef.compat.renderer.layer;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.ItemInHandRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.CapeLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.PlayerItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.world.entity.LivingEntity;
import org.junit.jupiter.api.Test;
import yesman.epicfight.api.utils.math.OpenMatrix4f;
import yesman.epicfight.api.utils.math.Vec3f;
import yesman.epicfight.client.renderer.patched.layer.PatchedItemInHandLayer;
import yesman.epicfight.client.renderer.patched.layer.PatchedLayer;
import yesman.epicfight.client.renderer.patched.layer.RenderOriginalModelLayer;
import yesman.epicfight.world.capabilities.entitypatch.LivingEntityPatch;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings({"rawtypes", "unchecked"})
class YsmItemLayersTest {

    /** Another mod's item layer of its own design (not an EF held-item layer subclass). */
    static class OwnItemLayer extends PatchedLayer {
        @Override
        protected void renderLayer(LivingEntityPatch patch, LivingEntity entity, RenderLayer layer, PoseStack poseStack,
                                   MultiBufferSource buffer, int light, OpenMatrix4f[] poses,
                                   float bob, float yRot, float xRot, float partialTicks) {
        }
    }

    /** A back-worn weapon layer added as a custom layer, listed in the config. */
    static class BackWeaponLayer extends OwnItemLayer {}

    static class SheathLayer extends BackWeaponLayer {}

    /** A cape layer replacement: not about held items. */
    static class OwnCapeLayer extends OwnItemLayer {}

    /** Another mod's subclass of EF's held-item layer. */
    static class SubclassItemLayer extends PatchedItemInHandLayer {}

    /** A vanilla held-item layer subclass another mod's player renderer uses; never instantiated. */
    static class ModdedPlayerItemInHandLayer extends PlayerItemInHandLayer<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> {
        ModdedPlayerItemInHandLayer(RenderLayerParent<AbstractClientPlayer, PlayerModel<AbstractClientPlayer>> parent,
                                    ItemInHandRenderer renderer) {
            super(parent, renderer);
        }
    }

    @Test
    void heldItemLayersAreFoundByKeyByTypeAndByConfig() {
        Set<String> extra = Set.of(BackWeaponLayer.class.getName());
        assertTrue(YsmItemLayers.drawsHeldItems(ItemInHandLayer.class, new OwnItemLayer(), extra),
                "any layer registered for the vanilla held-item layer");
        assertTrue(YsmItemLayers.drawsHeldItems(CapeLayer.class, new SubclassItemLayer(), extra),
                "an EF held-item layer subclass wherever it is registered");
        assertTrue(YsmItemLayers.drawsHeldItems(null, new SheathLayer(), extra),
                "a listed superclass covers its subclasses");
        assertFalse(YsmItemLayers.drawsHeldItems(CapeLayer.class, new OwnCapeLayer(), extra));
        assertFalse(YsmItemLayers.drawsHeldItems(null, new OwnItemLayer(), extra));
        assertFalse(YsmItemLayers.drawsHeldItems(ItemInHandLayer.class,
                new YsmAnchoredItemLayer(new PatchedItemInHandLayer()), extra), "already wrapped");
    }

    @Test
    void wrapsInsteadOfReplacingAndFillsUnpatchedHeldItemKeys() {
        Map<Class<?>, PatchedLayer> patched = new HashMap<>();
        OwnItemLayer otherModsItemLayer = new OwnItemLayer();
        OwnCapeLayer cape = new OwnCapeLayer();
        patched.put(ItemInHandLayer.class, otherModsItemLayer);
        patched.put(PlayerItemInHandLayer.class, otherModsItemLayer);
        patched.put(CapeLayer.class, cape);
        patched.put(ModdedPlayerItemInHandLayer.class, new RenderOriginalModelLayer("", new Vec3f(), new Vec3f()));
        List<PatchedLayer> custom = new ArrayList<>(List.of(new OwnItemLayer()));
        PatchedItemInHandLayer fallback = new PatchedItemInHandLayer();
        Map<PatchedLayer, YsmAnchoredItemLayer> wrappers = YsmItemLayers.newWrapperCache();
        List<Class<?>> vanilla = List.of(PlayerItemInHandLayer.class, ModdedPlayerItemInHandLayer.class, CapeLayer.class);

        assertTrue(YsmItemLayers.wrapAll(patched, custom, vanilla, () -> fallback, wrappers));

        YsmAnchoredItemLayer wrapped = assertInstanceOf(YsmAnchoredItemLayer.class, patched.get(PlayerItemInHandLayer.class));
        assertSame(otherModsItemLayer, wrapped.delegate(), "the other mod's layer keeps doing the drawing");
        assertSame(wrapped, patched.get(ItemInHandLayer.class), "one delegate, one wrapper");
        assertSame(fallback, ((YsmAnchoredItemLayer) patched.get(ModdedPlayerItemInHandLayer.class)).delegate(),
                "a held-item subclass EF could only draw as the vanilla model gets EF's item layer");
        assertSame(cape, patched.get(CapeLayer.class));
        assertInstanceOf(OwnItemLayer.class, custom.get(0), "unlisted custom layers are left alone");

        assertFalse(YsmItemLayers.wrapAll(patched, custom, vanilla, () -> fallback, wrappers),
                "a second pass over wrapped layers changes nothing");

        PatchedItemInHandLayer replacedLater = new PatchedItemInHandLayer();
        patched.put(PlayerItemInHandLayer.class, replacedLater);
        assertTrue(YsmItemLayers.wrapAll(patched, custom, vanilla, () -> fallback, wrappers));
        assertSame(replacedLater, ((YsmAnchoredItemLayer) patched.get(PlayerItemInHandLayer.class)).delegate(),
                "a layer another mod installs after the renderer was built is wrapped on the next pass");
    }

    @Test
    void anonymousVanillaLayersAreLookedUpByTheirSuperclass() {
        RenderLayer<LivingEntity, EntityModel<LivingEntity>> anonymous =
                new RenderLayer<>(null) {
                    @Override
                    public void render(PoseStack poseStack, MultiBufferSource buffer, int light, LivingEntity entity,
                                       float limbSwing, float limbSwingAmount, float partialTick, float ageInTicks,
                                       float netHeadYaw, float headPitch) {
                    }
                };
        assertSame(RenderLayer.class, YsmItemLayers.dispatchKey(anonymous.getClass()));
        assertSame(CapeLayer.class, YsmItemLayers.dispatchKey(CapeLayer.class));
    }
}
