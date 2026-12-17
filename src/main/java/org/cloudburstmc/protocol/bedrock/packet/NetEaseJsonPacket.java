package org.cloudburstmc.protocol.bedrock.packet;

import org.cloudburstmc.protocol.bedrock.annotation.NetEaseOnly;
import org.cloudburstmc.protocol.common.PacketSignal;


/**
 * Carries NetEase-specific JSON payloads.
 */
@NetEaseOnly
public class NetEaseJsonPacket implements BedrockPacket {
    /** NetEase-only packet type (Geyser\'s bedrock-codec has no constant for it; BedrockPacketType has a public constructor). */
    public static final BedrockPacketType PACKET_TYPE = new BedrockPacketType("NET_EASE_JSON");
    private String json;

    public String getJson() { return json; }
    public void setJson(String json) { this.json = json; }

    @Override
    public PacketSignal handle(BedrockPacketHandler handler) {
        return PacketSignal.UNHANDLED;
    }

    @Override
    public BedrockPacketType getPacketType() {
        return PACKET_TYPE;
    }

    @Override
    public NetEaseJsonPacket clone() {
        try {
            return (NetEaseJsonPacket) super.clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }
}
