/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 *
 * Flag layout ported from mc-dreamland/Geyser (branch netease/1.21.130, MIT License,
 * Copyright (c) 2019-2025 GeyserMC), file
 * core/src/main/java/org/geysermc/geyser/network/netease/serializers/NeteasePlayerAuthInputSerializer.java
 * (NETEASE_INPUT_BITS / createWireToInputMapping, used there as V860_898 for protocol >= 860).
 */

package org.cloudburstmc.protocol.bedrock.codec.netease;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData;
import org.cloudburstmc.protocol.common.util.VarInts;

import java.math.BigInteger;
import java.util.Set;

/**
 * PlayerAuthInput flag bit layout of NetEase clients based on Bedrock 1.21.120 / 1.21.130 (protocol 860 / 898).
 *
 * <p>NetEase reserves wire bits 44 and 45 right after {@code STOP_FLYING}, so every later vanilla flag
 * ({@code RECEIVED_SERVER_DATA} onwards) sits two bits higher on the wire than its ordinal: 67 wire bits for
 * the 65 vanilla flags of 1.21.130.</p>
 *
 * <p>Before r7 this extension skipped a single bit (45) and shifted reads the wrong way, which mis-read every
 * flag from {@code RECEIVED_SERVER_DATA} on (vehicle prediction, collisions, item use start, raw jump/sneak).</p>
 */
public final class NeteaseAuthInputFlags {
    /** Wire bits used by NetEase 860/898 clients (mc-dreamland: NETEASE_INPUT_BITS). */
    public static final int NETEASE_INPUT_BITS = 67;
    private static final int STOP_FLYING = PlayerAuthInputData.STOP_FLYING.ordinal();
    private static final PlayerAuthInputData[] VALUES = PlayerAuthInputData.values();

    private NeteaseAuthInputFlags() {}

    public static int toWireBit(int ordinal) {
        return ordinal <= STOP_FLYING ? ordinal : ordinal + 2;
    }

    public static void read(ByteBuf buffer, Set<PlayerAuthInputData> flags) {
        // 10 VarInt groups = 70 bits, enough for the 67 NetEase wire bits.
        BigInteger value = VarInts.readUnsignedBigVarInt(buffer, 70);
        for (PlayerAuthInputData flag : VALUES) {
            int wire = toWireBit(flag.ordinal());
            if (wire < NETEASE_INPUT_BITS && value.testBit(wire)) {
                flags.add(flag);
            }
        }
    }

    public static void write(ByteBuf buffer, Set<PlayerAuthInputData> flags) {
        BigInteger value = BigInteger.ZERO;
        for (PlayerAuthInputData flag : flags) {
            int wire = toWireBit(flag.ordinal());
            if (wire < NETEASE_INPUT_BITS) {
                value = value.setBit(wire);
            }
        }
        VarInts.writeUnsignedBigVarInt(buffer, value);
    }
}
