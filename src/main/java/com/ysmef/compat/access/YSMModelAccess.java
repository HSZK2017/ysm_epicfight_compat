package com.ysmef.compat.access;

import com.ysmef.compat.network.ModelSyncClient;
import com.ysmef.compat.network.ModelSyncServer;
import com.ysmef.compat.network.YsmCapabilityReader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the Yes Steve Model model selection of a player without any compile-time
 * dependency on YSM classes.
 *
 * YSM's runtime classes are obfuscated, and its ModelInfoCapability (which stores the
 * persistent selection under the ForgeCaps key "yes_steve_model:model_id") is attached
 * to players on the SERVER side only. On the client side, the current model lives in a
 * non-serializable animatable capability that cannot be read without referencing
 * obfuscated classes.
 *
 * The selection is therefore resolved from three sources, in order:
 * 1. the model-sync channel (see com.ysmef.compat.network): when the mod runs on the
 *    server too, every player's selection is streamed to the client over the network
 *    after a version handshake, following the OpenYSM/YSM 2.6.5 protocol - this covers
 *    dedicated servers for both remote players and the local player. It is change-driven
 *    and free to read, so it is preferred over serializing the full player NBT;
 * 2. the integrated server's published selection snapshots (which do carry the serializable
 *    capability) - covers single-player and self-hosted servers before the
 *    handshake completes;
 * 3. the client capability NBT (normally absent, degrading to Epic Fight's biped mesh).
 *
 * The NBT snapshot is cached briefly per player to avoid serializing the full player
 * every frame. The cache is keyed per client world (the client Level instance): a new
 * world (or returning to the menu and re-entering a world) always gets a fresh read,
 * so a model selection from a previous world can never pin the current one. This
 * matters because the game-time-based TTL alone is unsafe across worlds: entering a
 * new save whose game time is lower than the previous save's would keep a stale entry
 * "fresh" (negative delta is always below the TTL), pinning the old model forever.
 */
@OnlyIn(Dist.CLIENT)
public final class YSMModelAccess {

    /** Cache TTL for players that resolved to a YSM model (1 s). */
    private static final long CACHE_TTL_TICKS = 20;

    /**
     * Cache TTL for players that resolved to "no model" (10 s). A null result
     * can only change through a model-sync broadcast (which invalidates the
     * entry early, see {@link #syncChangedSince}) or an integrated-server
     * capability change, so serializing the full player NBT more often than
     * every 10 s would be pure waste - this was the per-20-tick saveWithoutId
     * cost for every model-less player.
     */
    private static final long CACHE_TTL_NULL_TICKS = 200;

    private record CacheEntry(Level level, YSMModelRef model, long gameTime) {}

    private static final Map<UUID, CacheEntry> CACHE = new ConcurrentHashMap<>();

    public record YSMModelRef(String modelId, String textureName) {}

    /**
     * YSM's built-in "vanilla player" models (the "杂项模型" / Misc model pack):
     * {@code misc/2_steve} is Steve and {@code misc/1_alex} is Alex, both declared
     * in the shipped ysm.json as "原版史蒂夫模型（Minecraft Steve Model）" /
     * "原版艾利克斯模型（Minecraft Alex Model）".
     *
     * They are not custom models at all: YSM itself special-cases exactly these two
     * ids (ServerModelManager's hardcoded {@code isCustomSkinModel}) and renders them
     * with the player's own Mojang skin - falling back to the vanilla
     * wide/slim skin when the profile carries none - on the vanilla player rig.
     * For the compat mod that means the Epic Fight biped reproduces them exactly,
     * so they are treated as "no YSM model" (see {@link #isVanillaPlayerModel}).
     */
    private static final String[] VANILLA_PLAYER_MODEL_IDS = {"misc/2_steve", "misc/1_alex"};

    /**
     * Whether the model id is one of YSM's built-in vanilla player models (see
     * {@link #VANILLA_PLAYER_MODEL_IDS}). Does not consult the current selection.
     */
    public static boolean isVanillaPlayerModelId(String modelId) {
        if (modelId == null || modelId.isEmpty()) {
            return false;
        }
        for (String vanillaId : VANILLA_PLAYER_MODEL_IDS) {
            if (vanillaId.equals(modelId)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the player is currently running a YSM model that this mod needs to
     * bridge: false when the player has no YSM model, and false when the selection
     * is one of YSM's built-in vanilla player models (Steve/Alex), which render
     * through the plain vanilla player renderer instead.
     */
    public static boolean isYsmDriven(Player player) {
        return !isVanillaPlayerModel(getCurrentModel(player));
    }

    /** {@link #isVanillaPlayerModelId} applied to a resolved selection. */
    private static boolean isVanillaPlayerModel(YSMModelRef model) {
        return model != null && isVanillaPlayerModelId(model.modelId());
    }

    /**
     * Get the current YSM model selection of the player, or null if the player has no
     * YSM model (or the selection cannot be determined, e.g. on a server without the
     * model-sync channel).
     */
    public static YSMModelRef getCurrentModel(Player player) {
        if (player == null || player.level() == null) {
            return null;
        }
        Level level = player.level();
        long gameTime = level.getGameTime();
        UUID uuid = player.getUUID();
        CacheEntry entry = CACHE.get(uuid);
        if (entry != null && entry.level() == level) {
            long ttl = entry.model() == null ? CACHE_TTL_NULL_TICKS : CACHE_TTL_TICKS;
            if (gameTime - entry.gameTime() < ttl && !syncChangedSince(uuid, entry.model())) {
                return entry.model();
            }
        }

        YSMModelRef model = readModel(player);
        CACHE.put(uuid, new CacheEntry(level, model, gameTime));
        logCapabilityRead(player, model);
        logVanillaModelOnce(player, model);
        return model;
    }

    /**
     * Once per player: the selection is one of YSM's built-in vanilla player models,
     * so the compat mod leaves the player to the plain biped render path.
     */
    private static final java.util.Set<java.util.UUID> LOGGED_VANILLA_MODELS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void logVanillaModelOnce(Player player, YSMModelRef model) {
        if (!isVanillaPlayerModel(model) || !LOGGED_VANILLA_MODELS.add(player.getUUID())) {
            return;
        }
        com.ysmef.compat.YSMEpicFightCompat.LOGGER.info(
                "YSM-EF Compat: player '{}' selected YSM's built-in vanilla player model '{}' - using the Epic Fight default biped and letting YSM's own rendering be skipped",
                player.getGameProfile().getName(), model.modelId());
    }

    /**
     * Whether the server-synced selection differs from the cached result: a
     * fresh sync broadcast invalidates the cache entry early, so a model
     * change is picked up immediately instead of up to TTL ticks later (a
     * model-less player whose model appears would otherwise stay cached as
     * "no model" for the whole null-result TTL).
     */
    private static boolean syncChangedSince(UUID uuid, YSMModelRef cached) {
        ModelSyncClient.SyncedModel synced = ModelSyncClient.getSyncedModel(uuid);
        if (synced == null) {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            YsmCapabilityReader.Selection published = server == null ? null : ModelSyncServer.selectionFor(server, uuid);
            if (published == null) return false;
            return published.modelId().isEmpty() ? cached != null : cached == null
                    || !published.modelId().equals(cached.modelId())
                    || !published.textureName().equals(cached.textureName());
        }
        if (synced.modelId().isEmpty()) {
            return cached != null;
        }
        return cached == null
                || !synced.modelId().equals(cached.modelId())
                || !synced.textureName().equals(cached.textureName());
    }

    private static YSMModelRef readModel(Player player) {
        // The server-synced selection is change-driven and free to read: prefer
        // it so the per-20-tick saveWithoutId of the fallback sources only runs
        // before the first handshake completes (or on servers without the mod).
        ModelSyncClient.SyncedModel synced = ModelSyncClient.getSyncedModel(player.getUUID());
        if (synced != null) {
            return synced.modelId().isEmpty() ? null : new YSMModelRef(synced.modelId(), synced.textureName());
        }
        YSMModelRef fromServer = readFromIntegratedServer(player);
        if (fromServer != null) {
            return fromServer;
        }
        return readFromCapabilityNbt(player);
    }

    /**
     * Reads only the immutable selection published by the server thread.
     * The client never serializes or traverses a ServerPlayer.
     */
    private static YSMModelRef readFromIntegratedServer(Player player) {
        try {
            MinecraftServer server = Minecraft.getInstance().getSingleplayerServer();
            if (server == null) {
                return null;
            }
            YsmCapabilityReader.Selection selection = ModelSyncServer.selectionFor(server, player.getUUID());
            return selection == null || selection.modelId().isEmpty() ? null : new YSMModelRef(selection.modelId(), selection.textureName());
        } catch (Exception e) {
            return null;
        }
    }

    private static YSMModelRef readFromCapabilityNbt(Player player) {
        YsmCapabilityReader.Selection selection = YsmCapabilityReader.readFromPlayer(player);
        return selection == null || selection.modelId().isEmpty() ? null : new YSMModelRef(selection.modelId(), selection.textureName());
    }

    private static void logCapabilityRead(Player player, YSMModelRef model) {
        // the selection cache refreshes every CACHE_TTL_TICKS; log the read only
        // once per player per session instead of spamming the log every second
        if (!LOGGED_MODEL_READS.add(player.getUUID())) {
            return;
        }
        if (model != null) {
            com.ysmef.compat.YSMEpicFightCompat.LOGGER.info(
                    "YSM-EF Compat: player '{}' uses YSM model '{}' with texture '{}'",
                    player.getGameProfile().getName(), model.modelId(), model.textureName());
        } else {
            com.ysmef.compat.YSMEpicFightCompat.LOGGER.debug(
                    "YSM-EF Compat: no YSM model capability data for player '{}'",
                    player.getGameProfile().getName());
        }
    }

    private static final java.util.Set<java.util.UUID> LOGGED_MODEL_READS = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Clear the per-player NBT selection cache (called on resource reload and
     * when leaving a world / disconnecting, see YSMReloadTrigger).
     *
     * The synced selections (ModelSyncClient) are deliberately NOT cleared
     * here: the server only re-broadcasts on change, so clearing them on F3+T
     * would pin remote players to the Epic Fight biped until their model
     * changes. They are cleared separately when leaving the world.
     */
    public static void clearCache() {
        CACHE.clear();
        LOGGED_MODEL_READS.clear();
        LOGGED_VANILLA_MODELS.clear();
    }
}
