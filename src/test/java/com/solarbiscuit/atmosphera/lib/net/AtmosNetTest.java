package com.solarbiscuit.atmosphera.lib.net;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 0.17.9 (deep-dive A7): malformed settings and weather messages are refused, good ones read back. */
class AtmosNetTest {
    private static FriendlyByteBuf buf() {
        return new FriendlyByteBuf(Unpooled.buffer());
    }

    private static FriendlyByteBuf settings(String modId, int count, Object... pairs) {
        FriendlyByteBuf b = buf();
        b.writeUtf(modId, 64);
        b.writeVarInt(count);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            b.writeUtf((String) pairs[i], 64);
            b.writeFloat((Float) pairs[i + 1]);
        }
        return b;
    }

    @Test
    void settingsRoundTrip() {
        Map<String, Float> values = new HashMap<>();
        values.put("flight_strength", 1.5f);
        values.put("enabled", 1f);
        FriendlyByteBuf b = buf();
        AtmosNet.SettingsMessage.encode(new AtmosNet.SettingsMessage("gale", values), b);
        AtmosNet.SettingsMessage m = AtmosNet.SettingsMessage.decode(b);
        assertEquals("gale", m.modId());
        assertEquals(values, m.values());
    }

    @Test
    void settingsRefuseBadCountsAndValues() {
        assertThrows(DecoderException.class, () -> AtmosNet.SettingsMessage.decode(settings("gale", -1)));
        assertThrows(DecoderException.class, () -> AtmosNet.SettingsMessage.decode(settings("gale", 257)));
        // a count the remaining bytes cannot hold
        assertThrows(DecoderException.class, () -> AtmosNet.SettingsMessage.decode(settings("gale", 200, "a", 1f)));
        assertThrows(DecoderException.class, () -> AtmosNet.SettingsMessage.decode(settings("gale", 1, "a", Float.NaN)));
        assertThrows(DecoderException.class,
                () -> AtmosNet.SettingsMessage.decode(settings("gale", 1, "a", Float.POSITIVE_INFINITY)));
        assertTrue(AtmosNet.SettingsMessage.decode(settings("gale", 0)).values().isEmpty());
    }

    @Test
    void sendableDropsWhatAClientWouldRefuse() {
        Map<String, Float> values = new HashMap<>();
        values.put("ok", 0.5f);
        values.put("nan", Float.NaN);
        values.put("inf", Float.NEGATIVE_INFINITY);
        values.put("x".repeat(65), 1f);
        Map<String, Float> safe = AtmosNet.SettingsMessage.sendable(values);
        assertEquals(Map.of("ok", 0.5f), safe);
        Map<String, Float> many = new HashMap<>();
        for (int i = 0; i < 300; i++) {
            many.put("k" + i, (float) i);
        }
        assertEquals(AtmosNet.MAX_SETTINGS, AtmosNet.SettingsMessage.sendable(many).size());
    }

    private static FriendlyByteBuf weatherHead(String dimension) {
        FriendlyByteBuf b = buf();
        b.writeUtf(dimension);
        b.writeByte(0);
        b.writeFloat(0.5f);
        b.writeFloat(1f);
        b.writeByte(0);
        b.writeFloat(0f);
        b.writeLong(100L);
        b.writeLong(7L);
        b.writeFloat(0.25f);
        return b;
    }

    private static FriendlyByteBuf withFlag(boolean withdrawn) {
        FriendlyByteBuf b = weatherHead("minecraft:overworld");
        b.writeLong(500L);
        b.writeBoolean(withdrawn);
        return b;
    }

    @Test
    void weatherTails() {
        AtmosNet.WeatherMessage.Parts none = AtmosNet.WeatherMessage.decodeParts(weatherHead("minecraft:overworld"));
        assertEquals(-1L, none.state().stormAt());
        assertFalse(none.withdrawn());

        FriendlyByteBuf storm = weatherHead("minecraft:overworld");
        storm.writeLong(500L);
        AtmosNet.WeatherMessage.Parts s = AtmosNet.WeatherMessage.decodeParts(storm);
        assertEquals(500L, s.state().stormAt());
        assertFalse(s.withdrawn());

        FriendlyByteBuf both = weatherHead("minecraft:overworld");
        both.writeLong(500L);
        both.writeBoolean(true);
        assertTrue(AtmosNet.WeatherMessage.decodeParts(both).withdrawn());
        assertEquals(-1L, AtmosNet.WeatherMessage.decodeParts(withFlag(false)).state().since(), "a server before 0.23.1");

        FriendlyByteBuf since = withFlag(false); // 0.23.1
        since.writeLong(77L);
        AtmosNet.WeatherMessage.Parts t = AtmosNet.WeatherMessage.decodeParts(since);
        assertEquals(77L, t.state().since());
        assertEquals(500L, t.state().stormAt());
        assertFalse(t.withdrawn());

        for (int tail = 1; tail < 8; tail++) {
            FriendlyByteBuf broken = weatherHead("minecraft:overworld");
            broken.writeZero(tail);
            assertThrows(DecoderException.class, () -> AtmosNet.WeatherMessage.decodeParts(broken), tail + " bytes");
        }
    }

    @Test
    void weatherDimensionIds() {
        assertEquals("minecraft:the_nether",
                AtmosNet.WeatherMessage.decodeParts(weatherHead("minecraft:the_nether")).dimension().toString());
        assertThrows(DecoderException.class, () -> AtmosNet.WeatherMessage.decodeParts(weatherHead("Not A:Valid Id")));
        assertThrows(DecoderException.class, () -> AtmosNet.WeatherMessage.decodeParts(weatherHead("a:" + "b".repeat(300))));
    }
}
