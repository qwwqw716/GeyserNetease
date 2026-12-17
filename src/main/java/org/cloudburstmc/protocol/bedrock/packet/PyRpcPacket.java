package org.cloudburstmc.protocol.bedrock.packet;

import org.cloudburstmc.protocol.bedrock.annotation.NetEaseOnly;
import org.cloudburstmc.protocol.common.PacketSignal;


/**
 * NetEase packet used for Python scripting RPC calls.
 */
@NetEaseOnly
public class PyRpcPacket implements BedrockPacket {
    /** NetEase-only packet type (Geyser\'s bedrock-codec has no constant for it; BedrockPacketType has a public constructor). */
    public static final BedrockPacketType PACKET_TYPE = new BedrockPacketType("PY_RPC");
    private byte[] data;
    private long msgId;

    public byte[] getData() { return data; }
    public void setData(byte[] data) { this.data = data; }
    public long getMsgId() { return msgId; }
    public void setMsgId(long msgId) { this.msgId = msgId; }

    @Override
    public PacketSignal handle(BedrockPacketHandler handler) {
        return PacketSignal.UNHANDLED;
    }

    @Override
    public BedrockPacketType getPacketType() {
        return PACKET_TYPE;
    }

    @Override
    public PyRpcPacket clone() {
        try {
            return (PyRpcPacket) super.clone();
        } catch (CloneNotSupportedException e) {
            throw new AssertionError(e);
        }
    }
}
