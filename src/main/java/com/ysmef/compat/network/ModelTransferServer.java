package com.ysmef.compat.network;

import com.ysmef.compat.YSMEpicFightCompat;
import com.ysmef.compat.config.YSMCompatServerConfig;
import com.ysmef.compat.ysm.ModelBlob;
import com.ysmef.compat.ysm.ServerModelOverlay;
import com.ysmef.compat.ysm.YsmModelPackage;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

/**
 * Hosting side of the model transfer: answers which version of a model this server has, and sends
 * the package to a client that lacks it or holds a different one.
 *
 * <p>Why this exists: the client converts model <i>files</i> into Epic Fight meshes. YSM's own sync
 * gives a client the server's models, but stored under {@code cache/client/} encrypted with a key
 * only YSM's runtime has, so a model the client does not also have in its own
 * {@code config/yes_steve_model} could not be converted - everyone wearing it rendered as the Epic
 * Fight default model in battle mode. The workaround was copying the server's folders by hand.
 *
 * <p>Flow per model: query -> {@link S2CModelInfoPacket} with the package's SHA-256 -> the client
 * compares with what it has and asks for the package only when nothing matches -> the package is
 * streamed as {@link S2CModelChunkPacket} slices under a per-player rate budget.
 *
 * <p>Cost bounds, since every connected player can trigger work: query hashing and download packing
 * run on separate background threads (never the server thread). Queries are admitted once per model
 * per connection, paced at four starts per second, with one outstanding result per connection and
 * at most 64 jobs waiting on the query executor; full queues retry on later ticks. A package's hash
 * is cached under a metadata signature
 * so a join re-reads nothing that did not change; packed packages are cached per model so every client
 * that asks for the same model shares one array and one read (see {@link PackedBlobCache} for its
 * memory bound); at most {@code maxConcurrentTransfers} packages are held in memory at once, each at
 * most {@code maxModelSizeMiB}; queries and queued downloads per connection are capped. Auth-folder
 * packages are refused unless the operator opts in.
 *
 * <p>All per-player state is touched on the server thread only; the background thread hands its
 * results back through {@link MinecraftServer#execute}.
 */
@Mod.EventBusSubscriber(modid = YSMEpicFightCompat.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ModelTransferServer {

    private static final int CHUNK_BYTES = 32 * 1024;
    private static final int MAX_QUEUED_DOWNLOADS = 64;
    private static final Path SERVER_ID_FILE = Paths.get("config", "ysm_epicfight_compat", "server_id.txt");

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "ysm-ef-model-transfer");
        thread.setDaemon(true);
        return thread;
    });

    // Queries must not queue behind (or starve) actual package downloads.
    private static final ThreadPoolExecutor QUERY_IO = createQueryExecutor();

    static ThreadPoolExecutor createQueryExecutor() {
        return new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(64), runnable -> {
                    Thread thread = new Thread(runnable, "ysm-ef-model-query");
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    /** What the server last computed for a package, valid while its metadata signature holds. */
    private record Offer(long signature, long size, String sha256) {}

    private record Answer(ModelTransferStatus status, long size, String sha256) {
        static Answer of(ModelTransferStatus status) {
            return new Answer(status, 0L, "");
        }
    }

    private static final Map<String, Offer> OFFERS = new ConcurrentHashMap<>();

    /**
     * Packed packages shared by all downloads of one model (F8a): the IO thread looks one up in
     * {@link #load} and the bytes are retained while any download still reads them. Its memory bound is
     * {@code maxConcurrentTransfers} entries of at most {@code maxModelSizeMiB} each, enforced by
     * {@link PackedBlobCache}; the cache holds its own lock because the server thread releases, trims and
     * clears it.
     *
     * <p>Unreferenced entries also expire after {@link #PACKED_IDLE_TTL_NANOS}: the cache exists for a
     * join wave asking for the same model, not to keep package-sized arrays resident for the rest of the
     * server's uptime.
     */
    private static final PackedBlobCache PACKED = new PackedBlobCache();

    /** How long an unreferenced packed blob stays cached after its last use. */
    private static final long PACKED_IDLE_TTL_NANOS = 60_000_000_000L;

    private static final class Download {
        final String modelId;
        final String sha256;
        volatile byte[] blob;
        /** Cache entry {@link #blob} belongs to, if any; released when this download ends. */
        volatile PackedBlobCache.Entry packed;
        volatile boolean failed;
        /** The package no longer has the offered hash; the client gets a fresh answer. */
        volatile boolean changed;
        /**
         * Set by {@link #finish} (and therefore by logout/drop paths too). The IO thread may still be
         * packing when that happens, so the attach step has to notice and give its cache reference back
         * instead of pinning an entry nothing will ever release.
         */
        volatile boolean finished;
        int offset;
        boolean holdsSlot;

        Download(String modelId, String sha256) {
            this.modelId = modelId;
            this.sha256 = sha256;
        }
    }

    private static final class PlayerState {
        final ModelQueryQueue queries = new ModelQueryQueue();
        /** model id -> the hash offered to this player, the only one it may ask to download. */
        final Map<String, String> offered = new HashMap<>();
        final ArrayDeque<Download> queue = new ArrayDeque<>();
        Download active;
        boolean capReported;
    }

    private static final Map<UUID, PlayerState> PLAYERS = new ConcurrentHashMap<>();
    /** Packages currently held for sending; server thread only. */
    private static int slotsInUse;
    private static volatile String serverId;

    private ModelTransferServer() {}

    /** Server thread: a client asks for this server's version of {@code modelId}. */
    public static void onQuery(ServerPlayer player, String modelId) {
        PlayerState state = PLAYERS.computeIfAbsent(player.getUUID(), uuid -> new PlayerState());
        ModelQueryQueue.Admission admission = state.queries.request(modelId);
        if (admission == ModelQueryQueue.Admission.DUPLICATE) return;
        if (admission == ModelQueryQueue.Admission.FULL) {
            if (!state.capReported) {
                state.capReported = true;
                YSMEpicFightCompat.LOGGER.warn(
                        "YSM-EF Compat: player '{}' asked about more than {} models in one session; further "
                                + "model queries from this connection are ignored",
                        player.getGameProfile().getName(), ModelQueryQueue.MAX_MODELS);
            }
            return;
        }
        if (!YSMCompatServerConfig.MODEL_TRANSFER_ENABLED.get()) {
            reply(player, S2CModelInfoPacket.unavailable(modelId, ModelTransferStatus.DISABLED));
            return;
        }
        if (YsmModelPackage.safeRelativePath(modelId) == null) {
            reply(player, S2CModelInfoPacket.unavailable(modelId, ModelTransferStatus.NOT_FOUND));
            return;
        }
        if (player.server.isSingleplayerOwner(player.getGameProfile())) {
            // The integrated server's own player reads the very files the server would send.
            reply(player, S2CModelInfoPacket.unavailable(modelId, ModelTransferStatus.SAME_FILES));
            return;
        }
        state.queries.refresh(modelId);
    }

    /** Server thread: a client asks for the package it was offered under {@code sha256}. */
    public static void onDownload(ServerPlayer player, String modelId, String sha256) {
        PlayerState state = PLAYERS.get(player.getUUID());
        if (state == null || !YSMCompatServerConfig.MODEL_TRANSFER_ENABLED.get()) {
            return;
        }
        String offered = state.offered.get(modelId);
        if (offered == null || !offered.equals(sha256)) {
            // Only what was offered may be requested: anything else is a stale or forged request.
            YSMEpicFightCompat.LOGGER.debug(
                    "YSM-EF Compat: ignoring a download of '{}' from '{}' that does not match the offer",
                    modelId, player.getGameProfile().getName());
            return;
        }
        if (state.active != null && state.active.modelId.equals(modelId)) {
            return;
        }
        for (Download queued : state.queue) {
            if (queued.modelId.equals(modelId)) {
                return;
            }
        }
        if (state.queue.size() >= MAX_QUEUED_DOWNLOADS) {
            reply(player, S2CModelInfoPacket.unavailable(modelId, ModelTransferStatus.BUSY));
            return;
        }
        state.queue.add(new Download(modelId, sha256));
    }

    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        // Expire idle packed blobs even when nobody is online: otherwise one join wave would pin up
        // to the transfer limit's worth of package bytes until the server stops.
        PACKED.trimIdle(System.nanoTime(), PACKED_IDLE_TTL_NANOS);
        if (PLAYERS.isEmpty()) {
            return;
        }
        MinecraftServer server = event.getServer();
        if (server == null) {
            return;
        }
        int budget = YSMCompatServerConfig.MODEL_TRANSFER_KIB_PER_TICK.get() * 1024;
        int maxConcurrent = YSMCompatServerConfig.MODEL_TRANSFER_MAX_CONCURRENT.get();
        long maxBytes = maxModelBytes();
        boolean shareAuth = YSMCompatServerConfig.MODEL_TRANSFER_SHARE_AUTH.get();
        // A reloaded config may have lowered the bound; drop what is no longer allowed even on a tick
        // that starts no transfer (entries still referenced by a download are kept).
        PACKED.trim(maxConcurrent);
        Iterator<Map.Entry<UUID, PlayerState>> it = PLAYERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PlayerState> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            PlayerState state = entry.getValue();
            if (player == null) {
                release(state);
                it.remove();
                continue;
            }
            dispatchQuery(server, entry.getKey(), state);
            Download download = state.active;
            if (download == null) {
                if (state.queue.isEmpty() || slotsInUse >= maxConcurrent) {
                    continue;
                }
                download = state.queue.poll();
                state.active = download;
                download.holdsSlot = true;
                slotsInUse++;
                load(download, maxBytes, shareAuth, maxConcurrent);
                continue;
            }
            if (download.failed) {
                finish(state, download);
                if (download.changed) {
                    OFFERS.remove(download.modelId);
                    state.queries.refresh(download.modelId);
                } else {
                    reply(player, S2CModelInfoPacket.unavailable(download.modelId, ModelTransferStatus.FAILED));
                }
                continue;
            }
            byte[] blob = download.blob;
            if (blob == null) {
                continue;
            }
            int sent = 0;
            while (sent < budget && download.offset < blob.length) {
                int length = Math.min(Math.min(CHUNK_BYTES, budget - sent), blob.length - download.offset);
                // Hand the packet a window into the shared blob instead of copying the slice: the encoder
                // writes exactly the same bytes the old Arrays.copyOfRange copy would have contained, and
                // at 4 x 32 KiB per player per tick this removes 2.5 MiB/s of garbage per downloading
                // player. decode still produces a fresh per-slice array on the client.
                reply(player, new S2CModelChunkPacket(download.modelId, download.offset, blob.length,
                        blob, download.offset, length));
                download.offset += length;
                sent += length;
            }
            if (download.offset >= blob.length) {
                finish(state, download);
                YSMEpicFightCompat.LOGGER.info("YSM-EF Compat: sent model '{}' ({} KiB) to '{}'",
                        download.modelId, (blob.length + 1023) / 1024, player.getGameProfile().getName());
            }
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        PlayerState state = PLAYERS.remove(event.getEntity().getUUID());
        if (state != null) {
            release(state);
        }
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        PLAYERS.values().forEach(ModelTransferServer::release);
        PLAYERS.clear();
        QUERY_IO.getQueue().clear();
        OFFERS.clear();
        PACKED.clear();
        slotsInUse = 0;
    }

    private static void finish(PlayerState state, Download download) {
        synchronized (download) {
            if (download.finished) {
                return;
            }
            download.finished = true;
            if (download.holdsSlot) {
                download.holdsSlot = false;
                slotsInUse = Math.max(0, slotsInUse - 1);
            }
            // Drop this download's claim on the shared array. The array itself stays in the cache for the
            // next client asking for the same model (bounded, see PackedBlobCache), so this cannot free it
            // while another download is still reading it.
            PackedBlobCache.Entry packed = download.packed;
            download.packed = null;
            if (packed != null) {
                PACKED.release(packed);
            }
            download.blob = null;
            if (state.active == download) {
                state.active = null;
            }
        }
    }

    /**
     * Publish a cache entry and its array to the server thread, unless the download was finished while the
     * IO thread was still packing it (logout, dropped connection, server stop); then the reference the
     * lookup/pack just took is given straight back.
     */
    private static void attach(Download download, PackedBlobCache.Entry entry) {
        synchronized (download) {
            if (download.finished) {
                PACKED.release(entry);
                return;
            }
            download.packed = entry;
            download.blob = entry.blob;
        }
    }

    private static void release(PlayerState state) {
        state.queries.close();
        if (state.active != null) {
            finish(state, state.active);
        }
        state.queue.clear();
    }

    private static void dispatchQuery(MinecraftServer server, UUID playerId, PlayerState state) {
        String modelId = state.queries.poll(System.nanoTime());
        if (modelId == null) return;
        long maxBytes = maxModelBytes();
        boolean shareAuth = YSMCompatServerConfig.MODEL_TRANSFER_SHARE_AUTH.get();
        boolean enabled = YSMCompatServerConfig.MODEL_TRANSFER_ENABLED.get();
        try {
            QUERY_IO.execute(() -> {
                // Logout invalidates this particular connection, including queued file work.
                if (state.queries.isClosed()) return;
                Answer answer;
                String id;
                try {
                    answer = enabled ? describe(modelId, maxBytes, shareAuth)
                            : Answer.of(ModelTransferStatus.DISABLED);
                    id = answer.status() == ModelTransferStatus.AVAILABLE ? serverId() : "";
                } catch (Exception e) {
                    answer = Answer.of(ModelTransferStatus.FAILED);
                    id = "";
                    YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: model query failed for '{}'", modelId, e);
                }
                if (state.queries.isClosed()) return;
                Answer result = answer;
                String serverIdentity = id;
                server.execute(() -> {
                    // UUID alone is insufficient: a reconnect may already have a new PlayerState.
                    if (PLAYERS.get(playerId) != state || state.queries.isClosed()) return;
                    state.queries.complete();
                    ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                    if (player == null) return;
                    if (result.status() == ModelTransferStatus.AVAILABLE) {
                        state.offered.put(modelId, result.sha256());
                    } else {
                        state.offered.remove(modelId);
                    }
                    reply(player, new S2CModelInfoPacket(modelId, result.status(), serverIdentity,
                            result.size(), result.sha256()));
                });
            });
        } catch (RejectedExecutionException full) {
            state.queries.retry();
        }
    }

    /** Background thread: this server's answer for one model id. */
    private static Answer describe(String modelId, long maxBytes, boolean shareAuth) {
        YsmModelPackage.Located located = YsmModelPackage.locateLocal(modelId);
        if (located == null) {
            return Answer.of(ModelTransferStatus.NOT_FOUND);
        }
        if (located.isAuth() && !shareAuth) {
            return Answer.of(ModelTransferStatus.AUTH_RESTRICTED);
        }
        try {
            long size = ModelBlob.contentSize(located);
            if (size > maxBytes) {
                return Answer.of(ModelTransferStatus.TOO_LARGE);
            }
            long signature = ModelBlob.signature(located);
            Offer cached = OFFERS.get(modelId);
            if (cached == null || cached.signature() != signature) {
                cached = new Offer(signature, size, ModelBlob.sha256(located, maxBytes));
                OFFERS.put(modelId, cached);
            }
            return new Answer(ModelTransferStatus.AVAILABLE, cached.size(), cached.sha256());
        } catch (Exception e) {
            YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: could not read model '{}' for transfer: {}",
                    modelId, e.toString());
            return Answer.of(ModelTransferStatus.FAILED);
        }
    }

    /** Background thread: read the package into memory for sending, reusing the packed cache when possible. */
    private static void load(Download download, long maxBytes, boolean shareAuth, int maxConcurrent) {
        IO.execute(() -> {
            if (download.finished) {
                return; // the player left while this read was queued
            }
            String modelId = download.modelId;
            try {
                YsmModelPackage.Located located = YsmModelPackage.locateLocal(modelId);
                if (located == null || (located.isAuth() && !shareAuth)) {
                    PACKED.invalidate(modelId);
                    download.changed = true;
                    download.failed = true;
                    return;
                }
                // Cache hit path: still one metadata-only signature pass (paths, sizes, mtimes) so a
                // package edited on disk is never served from the old array. That pass is a directory
                // walk/stat per entry; what it skips is the full file read plus the SHA-256 over it,
                // which the single IO thread used to pay again for every client that asked.
                long signature = ModelBlob.signature(located);
                PackedBlobCache.Entry cached = PACKED.acquire(modelId, signature, download.sha256);
                if (cached != null) {
                    attach(download, cached);
                    return;
                }
                byte[] blob = ModelBlob.pack(located, maxBytes);
                if (!ModelBlob.sha256(blob).equals(download.sha256)) {
                    // The package no longer has the hash this download was offered: tell the server
                    // thread to drop the offer and answer the player with the new hash.
                    PACKED.invalidate(modelId);
                    download.changed = true;
                    download.failed = true;
                    return;
                }
                // Signature taken after packing describes the file state the packed bytes came from, so a
                // later edit (even a touch) makes the next acquire miss instead of trusting this entry.
                long packedSignature = ModelBlob.signature(located);
                PackedBlobCache.Entry entry =
                        PACKED.add(modelId, packedSignature, download.sha256, blob, maxConcurrent);
                attach(download, entry);
            } catch (Exception e) {
                PACKED.invalidate(modelId);
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: could not pack model '{}' for transfer: {}",
                        modelId, e.toString());
                download.failed = true;
            }
        });
    }

    private static void reply(ServerPlayer player, Object message) {
        NetworkHandler.sendToClientPlayer(message, player);
    }

    private static long maxModelBytes() {
        return YSMCompatServerConfig.MODEL_TRANSFER_MAX_MODEL_MIB.get() * 1024L * 1024L;
    }

    /**
     * This server's stable id: clients keep each server's copies in their own folder, so two servers
     * that ship different versions of the same model id do not overwrite each other's on every join.
     */
    private static String serverId() {
        String id = serverId;
        if (id != null) {
            return id;
        }
        synchronized (ModelTransferServer.class) {
            if (serverId != null) {
                return serverId;
            }
            try {
                if (Files.isRegularFile(SERVER_ID_FILE)) {
                    String stored = Files.readString(SERVER_ID_FILE, StandardCharsets.UTF_8).trim();
                    if (ServerModelOverlay.isValidServerId(stored)) {
                        serverId = stored;
                        return stored;
                    }
                }
                String fresh = UUID.randomUUID().toString();
                Files.createDirectories(SERVER_ID_FILE.getParent());
                Files.writeString(SERVER_ID_FILE, fresh, StandardCharsets.UTF_8);
                serverId = fresh;
            } catch (Exception e) {
                // Unpersisted: still unique for this run, clients just re-download after a restart.
                serverId = UUID.randomUUID().toString();
                YSMEpicFightCompat.LOGGER.warn("YSM-EF Compat: could not persist the model transfer server id: {}",
                        e.toString());
            }
            return serverId;
        }
    }
}
