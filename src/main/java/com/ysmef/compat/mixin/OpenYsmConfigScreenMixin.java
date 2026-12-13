package com.ysmef.compat.mixin;

import com.ysmef.compat.gui.YsmConfigScreenHook;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds the "YSM-EF Compat: GPU Rendering" checkbox to YSM's config screen
 * (com.elfmcys.yesstevemodel.client.gui.ExtraPlayerConfigScreen, "YSM Config
 * GUI" - the config screen of the model selection GUI, present in the official
 * YSM 2.6.5 release and OpenYSM with the same un-obfuscated class layout).
 *
 * The screen lays out 22px checkbox rows at y+45..y+243 and the
 * loading_state_position button at y+264. The mixin:
 * The init hook appends a checkbox row and moves the loading button together through
 * {@link YsmConfigScreenHook}; a layout-only hook cannot satisfy the required option group.
 *
 * Alternate hooks share a required group: the ModernYSM fork ships a
 * different GUI (OptionScreen with its own UseGpuRenderer row), where these
 * injections simply do not apply and nothing is added.
 */
@Mixin(targets = "com.elfmcys.yesstevemodel.client.gui.ExtraPlayerConfigScreen", remap = false)
public abstract class OpenYsmConfigScreenMixin {

    /** Append the GPU render checkbox below the last config row. */
    @Group(name = "ysmef_gpu_option", min = 1)
    @Inject(method = {"init", "m_7856_"}, at = @At("TAIL"), require = 0)
    private void ysmef$addGpuRenderCheckbox(CallbackInfo ci) {
        YsmConfigScreenHook.addGpuRenderCheckbox((Screen) (Object) this, 265);
    }

    /**
     * ModernYSM-style OptionScreen variant: appends a BooleanOptionRow to the
     * "performance" group (only when the fork is not ModernYSM, which already
     * ships its own UseGpuRenderer checkbox).
     */
    @Group(name = "ysmef_gpu_option", min = 1)
    @Inject(method = "registerGroups", at = @At("TAIL"), require = 0)
    private void ysmef$addGpuRenderOption(CallbackInfo ci) {
        YsmConfigScreenHook.addOpenYsmGpuRenderOption((Screen) (Object) this);
    }
}
