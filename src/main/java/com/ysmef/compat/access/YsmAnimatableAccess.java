package com.ysmef.compat.access;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.ysm.YsmFork;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.util.LazyOptional;
import java.lang.reflect.Field;

/** Shared fork capability access; wheel and variable readers own only their feature methods. */
final class YsmAnimatableAccess {
    private static volatile Capability<?> capability;
    private static volatile boolean capabilityResolved;
    private static volatile boolean failureLogged;
    private YsmAnimatableAccess() {}

    static Object resolve(Player player) {
        Capability<?> cap = resolveCapability();
        if (cap == null) {
            return null;
        }
        try {
            LazyOptional<?> lazy = player.getCapability(cap);
            Object resolved = lazy.resolve();
            // Forge's LazyOptional#resolve returns an Optional, not the stored
            // value directly (see the 1.20.1 Forge sources). Unwrap it before
            // reflecting over the YSM PlayerCapability.
            if (resolved instanceof java.util.Optional<?> optional) {
                return optional.orElse(null);
            }
            return resolved;
        } catch (Throwable t) {
            logFailureOnce(t);
            return null;
        }
    }

    private static synchronized Capability<?> resolveCapability() {
        if (capabilityResolved) {
            return capability;
        }
        capabilityResolved = true;
        // YsmFork resolves the provider by scanning YSM's own class list for the
        // class declaring a Capability<PlayerCapability> field, falling back to its
        // fingerprint table. Either way the exact class and field names come from
        // there, so this no longer probes layouts blindly - a blind probe chain
        // that omitted ModernYSM's forge.capability layout is precisely what
        // silently disabled the wheel bridge on ModernYSM.
        YsmFork.Info forkInfo = YsmFork.info();

        String providerClass = forkInfo.playerCapabilityProviderClass();
        if (providerClass == null) {
            // Obfuscated original: the provider exists but only under an obfuscated
            // name, which the scan cannot turn into a readable one.
            providerClass = forkInfo.obfuscatedPlayerCapabilityProviderClass();
        }
        if (providerClass != null) {
            capability = resolveCapabilityFrom(providerClass, forkInfo.playerCapabilityField());
        }
        if (capability == null && !forkInfo.obfuscated()) {
            // Last resort for a build whose provider moved somewhere the scan could
            // not classify: try the other known readable layouts.
            for (String candidate : new String[]{
                    "com.elfmcys.yesstevemodel.forge.capability.PlayerCapabilityProvider",
                    "com.elfmcys.yesstevemodel.capability.PlayerCapabilityProvider"}) {
                if (candidate.equals(providerClass)) {
                    continue;
                }
                capability = resolveCapabilityFrom(candidate, YsmFork.PLAYER_CAPABILITY_FIELD);
                if (capability != null) {
                    break;
                }
            }
        }

        if (capability == null) {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: [access] YSM PlayerCapability not resolvable for fork {} (provider {}), client animatable access unavailable",
                    forkInfo.fork(), providerDescription(forkInfo));
        } else {
            YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: [access] YSM PlayerCapability resolved for fork {} (provider {})",
                    forkInfo.fork(), providerDescription(forkInfo));
        }
        return capability;
    }

    /** Human-readable description of the provider class + field used for a fork. */
    private static String providerDescription(YsmFork.Info forkInfo) {
        String className = forkInfo.playerCapabilityProviderClass();
        if (className == null) {
            className = forkInfo.obfuscatedPlayerCapabilityProviderClass();
        }
        return className == null ? "not addressable" : className + "#" + forkInfo.playerCapabilityField();
    }

    private static Capability<?> resolveCapabilityFrom(String className, String fieldName) {
        try {
            Class<?> providerClass = Class.forName(className);
            Field field = providerClass.getDeclaredField(fieldName);
            field.setAccessible(true);
            Object value = field.get(null);
            return value instanceof Capability<?> cap ? cap : null;
        } catch (Throwable ignored) {
            return null;
        }
    }


    private static void logFailureOnce(Throwable failure) {
        if (failureLogged) return;
        failureLogged = true;
        YSMEpicFightCompat.LOGGER.debug("YSM-EF Compat: could not read YSM client animatable", failure);
    }

    static synchronized void invalidate() {
        capability = null;
        capabilityResolved = false;
        failureLogged = false;
    }
}
