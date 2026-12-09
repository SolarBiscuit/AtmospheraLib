package com.solarbiscuit.atmosphera.lib.net;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.world.CloudField;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * The cloud field's own channel (0.11.9). It is separate from {@link AtmosNet}'s main channel so that only clients
 * with this library version or newer announce it: a 0.11.8 client has the main channel too, and a new message id on it
 * would reach that client as an unknown packet with every keyframe. Server to client only; either side may lack it.
 */
public final class CloudFieldNet {
    private static final String VERSION = "1";
    private static final SimpleChannel CHANNEL = AtmosNet.channel(AtmospheraLib.MOD_ID, "field", VERSION);
    /** The sub filter's stride: the same channel of the previous cell in the interleaved groups. */
    private static final int STRIDE = 4;
    private static volatile boolean warned;

    private CloudFieldNet() {
    }

    /** Both sides, from {@link AtmosNet#init()}. */
    static void init() {
        CHANNEL.registerMessage(0, FieldMessage.class, FieldMessage::encode, FieldMessage::decode,
                FieldMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static boolean reaches(ServerPlayer player) {
        return player.connection != null && CHANNEL.isRemotePresent(player.connection.connection);
    }

    public static void send(ServerPlayer player, CloudField.Snapshot snapshot) {
        if (reaches(player)) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new FieldMessage(snapshot));
        }
    }

    /** One snapshot; null after a decode that failed or came in a newer format (then ignored). */
    private record FieldMessage(CloudField.Snapshot snapshot) {
        static void encode(FieldMessage m, FriendlyByteBuf buf) {
            CloudField.Snapshot s = m.snapshot;
            buf.writeByte(CloudField.FORMAT);
            buf.writeResourceLocation(s.dimension().location());
            buf.writeLong(s.simTick());
            buf.writeInt(s.originCellX());
            buf.writeInt(s.originCellZ());
            buf.writeVarInt(s.cellSize());
            buf.writeVarInt(s.size());
            buf.writeDouble(s.lowX());
            buf.writeDouble(s.lowZ());
            buf.writeDouble(s.highX());
            buf.writeDouble(s.highZ());
            buf.writeDouble(s.evoX());
            buf.writeDouble(s.evoZ());
            buf.writeByte(s.jump() ? 1 : 0);
            buf.writeByteArray(Deflate.deflate(s.data(), 0, s.data().length, 1, STRIDE));
            // Later fields are appended here; a decoder reads only those it finds.
        }

        static FieldMessage decode(FriendlyByteBuf buf) {
            try {
                int format = buf.readUnsignedByte();
                if (format > CloudField.FORMAT) {
                    warnOnce("cloud field format " + format + " is newer than this library's " + CloudField.FORMAT);
                    buf.skipBytes(buf.readableBytes());
                    return new FieldMessage(null);
                }
                ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, buf.readResourceLocation());
                long simTick = buf.readLong();
                int originX = buf.readInt();
                int originZ = buf.readInt();
                int cellSize = buf.readVarInt();
                int size = buf.readVarInt();
                double lowX = buf.readDouble();
                double lowZ = buf.readDouble();
                double highX = buf.readDouble();
                double highZ = buf.readDouble();
                double evoX = buf.readDouble();
                double evoZ = buf.readDouble();
                boolean jump = (buf.readByte() & 1) != 0;
                if (size < 1 || size > CloudField.MAX_SIZE || cellSize < 16 || cellSize > 1024) {
                    throw new IllegalArgumentException("size " + size + ", cell " + cellSize);
                }
                int raw = size * size * CloudField.CHANNELS;
                byte[] packed = buf.readByteArray(raw + raw / 8 + 1024);
                byte[] data = Deflate.inflate(packed, raw, STRIDE);
                if (!(Double.isFinite(lowX) && Double.isFinite(lowZ) && Double.isFinite(highX)
                        && Double.isFinite(highZ) && Double.isFinite(evoX) && Double.isFinite(evoZ))) {
                    throw new IllegalArgumentException("drift not finite");
                }
                buf.skipBytes(buf.readableBytes());
                return new FieldMessage(new CloudField.Snapshot(dimension, simTick, originX, originZ, cellSize, size,
                        data, lowX, lowZ, highX, highZ, evoX, evoZ, jump));
            } catch (Exception e) {
                warnOnce("bad cloud field packet ignored: " + e);
                buf.skipBytes(buf.readableBytes());
                return new FieldMessage(null);
            }
        }

        static void handle(FieldMessage m, Supplier<NetworkEvent.Context> ctx) {
            if (m.snapshot == null) {
                ctx.get().setPacketHandled(true);
                return;
            }
            AtmosNet.onMainThread(ctx, () -> CloudField.accept(m.snapshot));
        }
    }

    private static void warnOnce(String message) {
        if (!warned) {
            warned = true;
            AtmospheraLib.LOGGER.warn("{} (further ones are not logged)", message);
        }
    }
}
