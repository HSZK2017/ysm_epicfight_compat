package com.ysmef.compat.access;

import com.ysmef.compat.YSMEpicFightCompat;
import net.minecraft.world.entity.player.Player;

import java.lang.reflect.Method;

/**
 * Reads the currently wheel-selected extra animation of a player from YSM's
 * client-side PlayerCapability without any compile-time dependency on YSM's
 * obfuscated classes.
 *
 * Both supported YSM variants are resolved reflectively:
 * - YSM 2.6.5 release jar (obfuscated class/member names)
 * - OpenYSM / ModernYSM forks (un-obfuscated member names)
 *
 * YSM attaches PlayerCapabilityProvider to every AbstractClientPlayer on the
 * client, so this works for the local player and every remote player whose
 * extra-animation state YSM synced to the client.
 */
public final class YsmWheelAnimationState {

    /** animationName empty + playing false = no extra animation active. */
    public record State(String animationName, boolean playing) {
        public static final State NONE = new State("", false);
    }

    private record Methods(Method selected, Method playing) {}
    private static final java.util.Map<Class<?>, Methods> METHODS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.Set<Class<?>> MISSING_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private YsmWheelAnimationState() {}

    public static State read(Player player) {
        if (player == null || player.level() == null) {
            return State.NONE;
        }
        return readAnimatable(YsmAnimatableAccess.resolve(player));
    }

    static State readAnimatable(Object animatable) {
        if (animatable == null) return State.NONE;
        try {
            Methods methods = METHODS.computeIfAbsent(animatable.getClass(), type -> new Methods(
                    findNoArgStringMethod(type, "OOOoOOo0oO00O0OoOO0oO00O", "getSelectedModelId", "getModelId"),
                    findNoArgBooleanMethod(type, "O0OooOo0oOOoOoOoOooO000o", "isModelSwitching")));
            if (methods.selected() == null || methods.playing() == null) {
                if (MISSING_LOGGED.add(animatable.getClass())) YSMEpicFightCompat.LOGGER.info(
                        "YSM-EF Compat: wheel-state capability unavailable on {}", animatable.getClass().getName());
                return State.NONE;
            }
            Object rawName = methods.selected().invoke(animatable);
            Object rawPlaying = methods.playing().invoke(animatable);
            return new State(rawName instanceof String name ? name : "", rawPlaying instanceof Boolean playing && playing);
        } catch (Throwable failure) {
            logFailureOnce(failure);
            return State.NONE;
        }
    }

    private static Method findNoArgStringMethod(Class<?> type, String... names) {
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                if (method.getParameterCount() == 0 && method.getReturnType() == String.class) {
                    return method;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findNoArgBooleanMethod(Class<?> type, String... names) {
        for (String name : names) {
            try {
                Method method = type.getMethod(name);
                if (method.getParameterCount() == 0 && method.getReturnType() == boolean.class) {
                    return method;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static volatile boolean failureLogged;

    private static void logFailureOnce(Throwable t) {
        if (failureLogged) {
            return;
        }
        failureLogged = true;
        YSMEpicFightCompat.LOGGER.info("YSM-EF Compat: [wheel] failed to read YSM wheel state", t);
    }

    /** Force re-resolution after a YSM mod replacement / resource reload. */
    public static void invalidate() {
        YsmAnimatableAccess.invalidate();
        METHODS.clear();
        MISSING_LOGGED.clear();
        failureLogged = false;
    }
}
