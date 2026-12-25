package com.solarbiscuit.atmosphera.lib.net;

import com.solarbiscuit.atmosphera.lib.AtmospheraLib;
import com.solarbiscuit.atmosphera.lib.world.Weather;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import io.netty.handler.codec.DecoderException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * The library's networking (0.9.0), for the few things a client cannot work out by itself: the server's weather
 * ({@link Weather}) and what a server-side Atmosphera mod has switched on ({@link ServerSettings}).
 * <p>
 * Everything here is optional on both sides. The channel accepts a missing peer: a client with the library joins a
 * server without it, and a client without it joins a server with it. Nothing is sent to a player whose client did not
 * announce the channel. Packets only go from the server to clients. Common code: it loads on a dedicated server.
 */
public final class AtmosNet {
    private static final String VERSION = "1";
    /** 0.17.9 (deep-dive A7): wire limits. A message past them is refused whole, as a malformed packet. */
    static final int MAX_SETTINGS = 256;
    static final int MAX_KEY = 64;
    static final int MAX_DIMENSION_ID = 256;
    private static final SimpleChannel CHANNEL = channel(AtmospheraLib.MOD_ID, "main", VERSION);

    private AtmosNet() {
    }

    /**
     * A channel for a mod's own packets with the library's rule: either side may lack it. Register messages on it in
     * the mod's constructor, on both sides.
     */
    public static SimpleChannel channel(String modId, String name, String version) {
        return NetworkRegistry.newSimpleChannel(new ResourceLocation(modId, name), () -> version,
                NetworkRegistry.acceptMissingOr(version), NetworkRegistry.acceptMissingOr(version));
    }

    /** Whether this player's client has the library (and so receives its packets). */
    public static boolean reaches(ServerPlayer player) {
        // 0.18.0 (CORE-017): a fake player (machines of other mods) has no real connection behind it
        return player.connection != null && player.connection.connection != null
                && player.connection.connection.channel() != null
                && CHANNEL.isRemotePresent(player.connection.connection);
    }

    /** Both sides, from the library's constructor. */
    public static void init() {
        CHANNEL.registerMessage(0, WeatherMessage.class, WeatherMessage::encode, WeatherMessage::decode,
                WeatherMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(1, SettingsMessage.class, SettingsMessage::encode, SettingsMessage::decode,
                SettingsMessage::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        // A player arriving in a level gets its weather and, at login, every published server setting.
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                ServerSettings.sendAll(player);
                sendWeather(player);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                sendWeather(player);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer player) {
                sendWeather(player);
            }
        });
    }

    private static void sendWeather(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        Weather.State state = Weather.published(level.dimension());
        if (state != null && reaches(player)) {
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new WeatherMessage(level.dimension(), state, false));
        }
    }

    /** Sends a level's weather to every client in it that has the library. Server thread. */
    public static void sendWeather(ServerLevel level, Weather.State state) {
        sendToLevel(level, new WeatherMessage(level.dimension(), state, false));
    }

    /**
     * Tells every client in a level that its weather state was withdrawn (0.10.3). The packet carries the last state
     * too, so a 0.10.2 client (which does not read the flag) keeps it, as it did before.
     */
    public static void sendWithdraw(ServerLevel level, Weather.State last) {
        sendToLevel(level, new WeatherMessage(level.dimension(), last, true));
    }

    private static void sendToLevel(ServerLevel level, WeatherMessage message) {
        for (ServerPlayer player : level.players()) {
            if (reaches(player)) {
                CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
            }
        }
    }

    /**
     * Runs a received packet's work on the main thread, and only while its connection is still open (0.10.3). Before,
     * handlers wrote on the network thread, so a packet decoded just before logout could fill the client's maps again
     * after the logout cleared them. Public since 0.18.0, for the mods' own packets.
     */
    public static void onMainThread(Supplier<NetworkEvent.Context> ctx, Runnable work) {
        NetworkEvent.Context context = ctx.get();
        net.minecraft.network.Connection connection = context.getNetworkManager();
        context.enqueueWork(() -> {
            if (connection == null || connection.isConnected()) {
                work.run();
            }
        });
        context.setPacketHandled(true);
    }

    static void sendSettings(ServerPlayer player, String modId, Map<String, Float> values) {
        if (!reaches(player)) {
            return;
        }
        // 0.11.1: names longer than the packet's 64 characters are left out (encoding them threw at every login).
        if (modId.length() > 64) {
            AtmospheraLib.LOGGER.warn("Server settings of {}: mod id longer than 64 characters, not sent", modId);
            return;
        }
        Map<String, Float> safe = SettingsMessage.sendable(values);
        if (safe.size() != values.size()) {
            AtmospheraLib.LOGGER.warn("Server settings of {}: values with long keys, non-finite numbers or past {} left out",
                    modId, MAX_SETTINGS);
        }
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SettingsMessage(modId, safe));
    }

    /** A level's weather state, or (0.10.3, {@code withdrawn}) word that the server no longer states one. */
    record WeatherMessage(ResourceKey<Level> dimension, Weather.State state, boolean withdrawn) {
        static void encode(WeatherMessage m, FriendlyByteBuf buf) {
            buf.writeResourceLocation(m.dimension.location());
            Weather.State s = m.state;
            buf.writeByte(s.type().id());
            buf.writeFloat(s.intensity());
            buf.writeFloat(s.windFactor());
            buf.writeByte(s.next().id());
            buf.writeFloat(s.nextIntensity());
            buf.writeLong(s.changeAt());
            buf.writeLong(s.seed());
            buf.writeFloat(s.contrast());
            // 0.10.2: appended, so the channel version stays 1 (an older client ignores the trailing bytes; a newer
            // client reading an older server's packet finds none and takes -1).
            buf.writeLong(s.stormAt());
            // 0.10.3: appended the same way; an older client ignores it, an older server's packet has none.
            buf.writeBoolean(m.withdrawn);
            // 0.23.1: appended the same way.
            buf.writeLong(s.since());
        }

        static WeatherMessage decode(FriendlyByteBuf buf) {
            Parts parts = decodeParts(buf);
            return new WeatherMessage(ResourceKey.create(Registries.DIMENSION, parts.dimension()), parts.state(),
                    parts.withdrawn());
        }

        /** The message's fields before the dimension becomes a registry key (which needs a bootstrapped game). */
        record Parts(ResourceLocation dimension, Weather.State state, boolean withdrawn) {
        }

        static Parts decodeParts(FriendlyByteBuf buf) {
            // 0.17.9 (CORE-002): the dimension id is read with a 256-character limit, not 32767.
            ResourceLocation dimension = ResourceLocation.tryParse(buf.readUtf(MAX_DIMENSION_ID));
            if (dimension == null) {
                throw new DecoderException("Atmosphera weather: bad dimension id");
            }
            Weather.Type type = Weather.Type.byId(buf.readByte());
            float intensity = unit(buf.readFloat(), 0f);
            float windFactor = finite(buf.readFloat(), 1f, 0f, 4f);
            Weather.Type next = Weather.Type.byId(buf.readByte());
            float nextIntensity = unit(buf.readFloat(), 0f);
            long changeAt = buf.readLong();
            long seed = buf.readLong();
            float contrast = unit(buf.readFloat(), 0f);
            // 0.17.9 (CORE-007): the tail is nothing (0.10.1), stormAt (0.10.2), or stormAt and the flag (0.10.3), and
            // more only from a newer server. 1 to 7 bytes is a broken packet: before, it read as "withdrawn".
            int tail = buf.readableBytes();
            if (tail > 0 && tail < 8) {
                throw new DecoderException("Atmosphera weather: " + tail + " trailing bytes");
            }
            long stormAt = tail >= 8 ? buf.readLong() : -1L;
            boolean withdrawn = buf.readableBytes() >= 1 && buf.readBoolean();
            long since = buf.readableBytes() >= 8 ? buf.readLong() : -1L; // 0.23.1
            // 0.11.1: a NaN or infinite value from a buggy server would reach the uniforms; replaced and clamped.
            Weather.State state = new Weather.State(type, intensity, windFactor, next, nextIntensity, changeAt, seed,
                    contrast, stormAt, since);
            return new Parts(dimension, state, withdrawn);
        }

        static void handle(WeatherMessage m, Supplier<NetworkEvent.Context> ctx) {
            onMainThread(ctx, () -> {
                if (m.withdrawn) {
                    Weather.dropSynced(m.dimension);
                } else {
                    Weather.acceptSynced(m.dimension, m.state);
                }
            });
        }

        // In the record (0.17.9), so decoding never loads AtmosNet itself (its channel needs a running game).
        private static float unit(float v, float fallback) {
            return finite(v, fallback, 0f, 1f);
        }

        private static float finite(float v, float fallback, float min, float max) {
            return Float.isFinite(v) ? Math.max(min, Math.min(max, v)) : fallback;
        }
    }

    /** One server mod's settings: names to numbers (a switch is 0 or 1). */
    record SettingsMessage(String modId, Map<String, Float> values) {
        static void encode(SettingsMessage m, FriendlyByteBuf buf) {
            buf.writeUtf(m.modId, MAX_KEY);
            buf.writeVarInt(m.values.size());
            for (Map.Entry<String, Float> e : m.values.entrySet()) {
                buf.writeUtf(e.getKey(), MAX_KEY);
                buf.writeFloat(e.getValue());
            }
        }

        /**
         * 0.17.9: the values a settings message can carry: keys of at most 64 characters, finite numbers (a client
         * refuses a NaN or an infinity), and at most 256 of them.
         */
        static Map<String, Float> sendable(Map<String, Float> values) {
            Map<String, Float> safe = new HashMap<>();
            for (Map.Entry<String, Float> e : values.entrySet()) {
                String key = e.getKey();
                Float value = e.getValue();
                if (key != null && key.length() <= MAX_KEY && value != null && Float.isFinite(value)
                        && safe.size() < MAX_SETTINGS) {
                    safe.put(key, value);
                }
            }
            return safe;
        }

        /**
         * 0.17.9 (CORE-001/018): the count must be 0..256 and fit the bytes left (an entry takes at least 5), and every
         * value must be finite; otherwise the message is refused. Before, a negative count read as empty, a count past
         * 256 left bytes behind, and a NaN reached the mods.
         */
        static SettingsMessage decode(FriendlyByteBuf buf) {
            String modId = buf.readUtf(MAX_KEY);
            int n = buf.readVarInt();
            if (n < 0 || n > MAX_SETTINGS || n > buf.readableBytes() / 5) {
                throw new DecoderException("Atmosphera settings of " + modId + ": bad count " + n);
            }
            Map<String, Float> values = new HashMap<>(Math.max(4, n * 2));
            for (int i = 0; i < n; i++) {
                String key = buf.readUtf(MAX_KEY);
                float value = buf.readFloat();
                if (!Float.isFinite(value)) {
                    throw new DecoderException("Atmosphera settings of " + modId + ": " + key + " is not finite");
                }
                values.put(key, value);
            }
            return new SettingsMessage(modId, values);
        }

        static void handle(SettingsMessage m, Supplier<NetworkEvent.Context> ctx) {
            onMainThread(ctx, () -> ServerSettings.accept(m.modId, m.values));
        }
    }
}
