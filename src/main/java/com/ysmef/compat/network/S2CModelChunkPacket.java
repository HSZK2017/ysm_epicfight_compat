package com.ysmef.compat.network;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkEvent;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Server -> client: one consecutive slice of a model blob (see {@code ModelBlob}). Slices of one model
 * arrive in order on one connection; the client checks every offset against what it has written.
 *
 * <p>On the send side the slice is a window into the download's shared blob rather than a copy: the
 * server hands out {@code (data, dataOffset, dataLength)} and the encoder writes the window through
 * {@code writeBytes(data, dataOffset, dataLength)}. At 128 KiB/tick/player the old {@code
 * Arrays.copyOfRange} produced 2.5 MiB/s of short-lived garbage per player for no protocol benefit.
 * The decoded form is still a fresh array of exactly the slice ({@code dataOffset == 0}), so the
 * client-side handler and {@link ModelTransferClient#onChunk} keep their signature and semantics.
 */
public class S2CModelChunkPacket {

    /** Hard cap on a slice, well under the 1 MiB client-bound custom payload limit. */
    public static final int MAX_CHUNK_BYTES = 64 * 1024;

    private final String modelId;
    private final long offset;
    private final long total;
    private final byte[] data;
    /** First byte of this slice inside {@link #data}; non-zero only for a server-side window. */
    private final int dataOffset;
    /** Number of slice bytes inside {@link #data}; equals {@code data.length} for a decoded packet. */
    private final int dataLength;

    /** A packet owning its slice; this is what {@link #decode} builds. */
    public S2CModelChunkPacket(String modelId, long offset, long total, byte[] data) {
        this(modelId, offset, total, data, 0, data.length);
    }

    /**
     * A packet holding a window into a shared array. The array is read-only from here on: the
     * server retains it as the download's buffer (and possibly shares it with other downloads of the
     * same model), so nothing may write to it between construction and encoding. Package-private so
     * only {@link ModelTransferServer} can create the non-owning form.
     */
    S2CModelChunkPacket(String modelId, long offset, long total, byte[] data, int dataOffset, int dataLength) {
        this.modelId = modelId;
        this.offset = offset;
        this.total = total;
        this.data = data;
        this.dataOffset = dataOffset;
        this.dataLength = dataLength;
        // Fail at construction (server thread) rather than mid-encode if a caller passes a bad window.
        Objects.checkFromIndexSize(dataOffset, dataLength, data.length);
    }

    public static void encode(S2CModelChunkPacket message, FriendlyByteBuf buf) {
        buf.writeUtf(message.modelId, NetworkHandler.MAX_MODEL_ID_LENGTH);
        buf.writeVarLong(message.offset);
        buf.writeVarLong(message.total);
        // Identical bytes to the previous buf.writeByteArray(message.data): writeByteArray is
        // writeVarInt(data.length) followed by writeBytes(data), and this writes the same length
        // prefix plus exactly those bytes out of the (possibly larger) shared array. Decoding is
        // unchanged, so both sides of an existing protocol version still agree byte for byte.
        buf.writeVarInt(message.dataLength);
        buf.writeBytes(message.data, message.dataOffset, message.dataLength);
    }

    public static S2CModelChunkPacket decode(FriendlyByteBuf buf) {
        return new S2CModelChunkPacket(buf.readUtf(NetworkHandler.MAX_MODEL_ID_LENGTH), buf.readVarLong(),
                buf.readVarLong(), buf.readByteArray(MAX_CHUNK_BYTES));
    }

    public static void handle(S2CModelChunkPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        if (context.getDirection().getReceptionSide().isClient()
                && NetworkHandler.isConnectionValid(context.getNetworkManager())) {
            // Only ever reached for a decoded packet, whose data is exactly this slice
            // (dataOffset == 0, dataLength == data.length), so passing data is the full slice.
            // Straight to the transfer's own ordered writer, not the main thread: the slices are file
            // writes, and this connection delivers them in order.
            ModelTransferClient.onChunk(message.modelId, message.offset, message.total, message.data);
        }
        context.setPacketHandled(true);
    }
}
