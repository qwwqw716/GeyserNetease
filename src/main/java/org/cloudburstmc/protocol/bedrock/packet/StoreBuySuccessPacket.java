package org.cloudburstmc.protocol.bedrock.packet;

import org.cloudburstmc.protocol.bedrock.annotation.NetEaseOnly;
import org.cloudburstmc.protocol.common.PacketSignal;


/**
 * Sent by NetEase clients and servers when a store purchase succeeds.
 */
@NetEaseOnly
public class StoreBuySuccessPacket implements BedrockPacket {
    /** NetEase-only packet type (Geyser\'s bedrock-codec has no constant for it; BedrockPacketType has a public constructor). */
    public static final BedrockPacketType PACKET_TYPE = new BedrockPacketType("STORE_BUY_SUCCESS");

    @Override
    public PacketSignal handle(BedrockPacketHandler handler) {
        return PacketSignal.UNHANDLED;
    }

    @Override
    public BedrockPacketType getPacketType() {
        return PACKET_TYPE;
    }

    @Override
    public StoreBuySuccessPacket clone() {
        try {
            return (StoreBuySuccessPacket) super.clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }
}
