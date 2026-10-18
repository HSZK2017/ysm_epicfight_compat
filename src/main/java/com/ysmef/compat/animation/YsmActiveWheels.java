package com.ysmef.compat.animation;

import net.minecraft.world.entity.player.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The wheel animation each player is playing in Epic Fight battle mode, and when it
 * started. Written by the wheel playback bridge on the client tick; read while drawing,
 * where the converted model shows the props the animation brings out (a spoon, a cup)
 * that the Epic Fight frame clip cannot carry.
 */
public final class YsmActiveWheels {

    /** {@code startTick} is the player's {@code tickCount} when YSM started the animation. */
    public record Active(String animation, int startTick) {}

    private static final Map<UUID, Active> ACTIVE = new ConcurrentHashMap<>();

    private YsmActiveWheels() {}

    public static void start(Player player, String animation) {
        ACTIVE.put(player.getUUID(), new Active(animation, player.tickCount));
    }

    public static void stop(UUID player) {
        ACTIVE.remove(player);
    }

    /** The active wheel animation, or null when none is playing. */
    public static Active of(Player player) {
        return player == null ? null : ACTIVE.get(player.getUUID());
    }

    public static void clear() {
        ACTIVE.clear();
    }
}
