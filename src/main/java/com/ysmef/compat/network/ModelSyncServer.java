package com.ysmef.compat.network;

import com.ysmef.compat.YSMEpicFightCompat;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side YSM model selection broadcaster, mirroring the OpenYSM sync flow
 * (参考/OpenYSM .../capability/ModelInfoCapability.java + event/CapabilityEvent.java):
 *
 * - on join the server sends S2CVersionCheckPacket; once the client replies
 *   with a matching version (C2SVersionCheckPacket -> onClientHandshake),
 *   every online player's current selection is streamed to it
 * - PlayerEvent.StartTracking pushes the tracked player's selection to the
 *   tracker (OpenYSM's onStartTracking)
 * - a periodic server tick diff (every 40 ticks for each player, half OpenYSM's 20-tick
 *   dirty-capability polling cadence - detecting a change requires serializing the full player
 *   NBT, so the diff is the dominant server-side cost) detects model switches, texture switches and
 *   entity id changes (respawn, dimension change) and re-broadcasts them to tracking players + self
 *   (OpenYSM's sendToTrackingEntityAndSelf). The players are staggered across the 40-tick window (a
 *   player's own period stays 40 ticks; its phase comes from its list index) so a big server no longer
 *   pays every player's NBT serialization in the same tick.
 *
 * The selection itself is read from the serializable YSM ModelInfoCapability
 * NBT (model_id / select_texture) via YsmCapabilityReader, the same data
 * source the client-side cache uses; no compile-time dependency on YSM's
 * (obfuscated) classes.
 */
@Mod.EventBusSubscriber(modid = YSMEpicFightCompat.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ModelSyncServer {

    /**
     * Cadence of the change-detection diff (every 40 ticks / 2 s). Detecting a
     * change requires serializing each player's full NBT (the capability class
     * is obfuscated and can only be read through ForgeCaps serialization), so
     * the cadence is a direct trade-off between server thread cost and
     * change-propagation latency. Join, handshake and StartTracking push
     * selections immediately, so the slower diff only delays picking up a
     * model switch by up to 2 s.
     *
     * <p>The checks are staggered across the interval instead of all running on the same tick: a player
     * with phase {@code i} is checked when {@code (serverTick + i) % 40 == 0}. Each player still has its
     * own 40-tick period (the propagation latency is still at most 2 s), but a server with N players
     * pays about N/40 serializations per tick rather than N in one tick - the burst that made the diff
     * a tick-budget spike on large servers.
     */
    private static final int DIFF_INTERVAL_TICKS = 40;
    private static final int VERSION_RETRY_TICKS = 200;

    private record Snapshot(MinecraftServer owner, int entityId, String modelId, String textureName) {}

    private static final Map<UUID, Snapshot> LAST = new ConcurrentHashMap<>();

    /**
     * Stable diff phase per online player, 0..{@link #DIFF_INTERVAL_TICKS}-1. Deliberately not the
     * player-list index: that index shifts when a player earlier in the list logs out, moving a player
     * off its slot and stretching one gap to almost two intervals. Round-robin assignment spreads a
     * joining wave evenly over the window while keeping each player's own 40-tick period, so the 2 s
     * propagation bound actually holds for as long as the player stays online.
     */
    private static final Map<UUID, Integer> PHASE = new ConcurrentHashMap<>();
    /** Next phase to hand out; only touched from {@link #onServerTick}'s server thread. */
    private static int nextPhase;

    private ModelSyncServer() {}

    /** Published immutable data only; safe for the integrated client's render thread. */
    public static YsmCapabilityReader.Selection selectionFor(MinecraftServer owner, UUID playerId) {
        if (owner == null) return null;
        Snapshot snapshot = LAST.get(playerId);
        return snapshot == null || snapshot.owner() != owner ? null
                : new YsmCapabilityReader.Selection(snapshot.modelId(), snapshot.textureName());
    }

    @SubscribeEvent
    public static void onServerStopped(net.minecraftforge.event.server.ServerStoppedEvent event) {
        LAST.entrySet().removeIf(entry -> entry.getValue().owner() == event.getServer());
        PHASE.clear();
        nextPhase = 0;
    }

    /**
     * Kick off the version handshake when a server player enters the level
     * (covers login and respawn; the connection attribute makes re-sends
     * idempotent on both sides).
     */
    @SubscribeEvent
    public static void onEntityJoinLevel(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            LAST.put(player.getUUID(), readSnapshot(player));
            NetworkHandler.sendToClientPlayer(new S2CVersionCheckPacket(), player);
            // A respawn or dimension change reuses the negotiated connection. The version
            // reply is then idempotent, and an update sent while the old entity was no
            // longer tracked may never have reached its owner. Replay the fresh snapshot
            // directly, including an empty selection. A first login still waits for the
            // handshake through sendModelToPlayer's connection check.
            sendModelToPlayer(player, player);
        }
    }

    /**
     * When a client starts tracking another player, push the tracked player's
     * current selection to the tracker (mirrors OpenYSM's onStartTracking).
     */
    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getTarget() instanceof ServerPlayer tracked && event.getEntity() instanceof ServerPlayer tracker) {
            sendModelToPlayer(tracked, tracker);
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            LAST.remove(player.getUUID());
            PHASE.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        MinecraftServer server = event.getServer();
        if (server == null) {
            return;
        }
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) {
            return;
        }
        for (ServerPlayer player : players) {
            if (!NetworkHandler.isPlayerConnected(player) && player.tickCount % VERSION_RETRY_TICKS == 0) {
                NetworkHandler.sendToClientPlayer(new S2CVersionCheckPacket(), player);
            }
        }
        // Stagger the NBT-reading diff across the interval (see DIFF_INTERVAL_TICKS): the previous
        // version ran every player on the same 40th tick, so a 100-player server serialized 100 player
        // NBTs in one tick and none for the next 39. Each player keeps its own stable phase, so the
        // per-player period stays 40 ticks while the work spreads over the window.
        long tick = server.getTickCount();
        for (ServerPlayer player : players) {
            if (dueThisTick(tick, phaseOf(player), DIFF_INTERVAL_TICKS)) {
                Snapshot current = readSnapshot(player);
                Snapshot previous = LAST.put(player.getUUID(), current);
                if (!current.equals(previous)) {
                    broadcastModel(player, current);
                }
            }
        }
    }

    /** The player's stable diff phase, assigned round-robin on first sight (server thread only). */
    private static int phaseOf(ServerPlayer player) {
        Integer assigned = PHASE.get(player.getUUID());
        if (assigned != null) {
            return assigned;
        }
        int phase = nextPhase;
        nextPhase = nextPhase + 1 >= DIFF_INTERVAL_TICKS ? 0 : nextPhase + 1;
        Integer raced = PHASE.putIfAbsent(player.getUUID(), phase);
        return raced != null ? raced : phase;
    }

    /**
     * Whether the diff slot with {@code index} (a player's phase, {@code 0..interval-1}) falls on
     * {@code serverTick}: true exactly once per {@code interval} ticks, with the phase shifting which
     * tick that is. {@code interval <= 0} means "no cadence", i.e. every tick.
     *
     * <p>Pure so the staggering contract can be tested without a server: over one interval every index
     * is due exactly once, and with {@code interval} players exactly one player is due per tick - that
     * is what flattens the former single-tick burst. {@link Math#floorMod} keeps the answer correct for
     * negative tick counts too (tick counters are signed ints upstream, and nothing here relies on them
     * being non-negative).
     */
    static boolean dueThisTick(long serverTick, int index, int interval) {
        if (interval <= 0) {
            return true;
        }
        return Math.floorMod(serverTick + index, (long) interval) == 0L;
    }

    /**
     * Called from C2SVersionCheckPacket once the client confirmed a matching
     * protocol version: stream every online player's current selection to it.
     */
    public static void onClientHandshake(ServerPlayer player) {
        YSMEpicFightCompat.LOGGER.info("YSM-EF Compat: player '{}' completed model sync handshake",
                player.getGameProfile().getName());
        for (ServerPlayer other : player.server.getPlayerList().getPlayers()) {
            sendModelToPlayer(other, player);
        }
    }

    private static void sendModelToPlayer(ServerPlayer target, ServerPlayer recipient) {
        if (!NetworkHandler.isPlayerConnected(recipient)) {
            return;
        }
        // readSnapshot serializes the target's whole player NBT, and this is called once per
        // (recipient, other player) pair when a client finishes its handshake - so on a server whose
        // players join one after another, that serialization was paid O(n^2) times. LAST already
        // holds what the periodic diff last saw, so the selection is reused from there; only a player
        // the diff has not reached yet (the first frames after a join) is read directly.
        //
        // The entity id is taken from the live player rather than from the cached snapshot: it
        // changes on respawn, and the packet carries it for protocol fidelity and diagnostics (the
        // client keys its registry by UUID).
        Snapshot snapshot = LAST.get(target.getUUID());
        if (snapshot == null) {
            snapshot = readSnapshot(target);
            LAST.put(target.getUUID(), snapshot);
        }
        NetworkHandler.sendToClientPlayer(new S2CSetModelAndTexturePacket(
                target.getId(), target.getUUID(), snapshot.modelId(), snapshot.textureName(),
                snapshot.modelId().isEmpty()), recipient);
    }

    private static void broadcastModel(ServerPlayer player, Snapshot snapshot) {
        NetworkHandler.sendToTrackingEntityAndSelf(new S2CSetModelAndTexturePacket(
                player.getId(), player.getUUID(), snapshot.modelId(), snapshot.textureName(),
                snapshot.modelId().isEmpty()), player);
        YSMEpicFightCompat.LOGGER.debug(
                "YSM-EF Compat: broadcast model '{}' texture '{}' for player '{}' (entity {})",
                snapshot.modelId(), snapshot.textureName(), player.getGameProfile().getName(), snapshot.entityId());
    }

    private static Snapshot readSnapshot(ServerPlayer player) {
        YsmCapabilityReader.Selection selection = YsmCapabilityReader.readFromPlayer(player);
        if (selection == null) {
            return new Snapshot(player.server, player.getId(), "", "");
        }
        return new Snapshot(player.server, player.getId(), selection.modelId(), selection.textureName());
    }
}
