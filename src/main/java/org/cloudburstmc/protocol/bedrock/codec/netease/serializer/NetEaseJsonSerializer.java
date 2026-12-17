package org.cloudburstmc.protocol.bedrock.codec.netease.serializer;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketSerializer;
import org.cloudburstmc.protocol.bedrock.packet.NetEaseJsonPacket;

public class NetEaseJsonSerializer implements BedrockPacketSerializer<NetEaseJsonPacket> {
    public static final NetEaseJsonSerializer INSTANCE = new NetEaseJsonSerializer();

    @Override
    public void serialize(ByteBuf buffer, BedrockCodecHelper helper, NetEaseJsonPacket packet) {
        helper.writeString(buffer, packet.getJson());
    }

    @Override
    public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, NetEaseJsonPacket packet) {
        // 0xCB is a bidirectional NetEase event channel; serverbound payloads are not always one string
        // (mc-dreamland/Geyser NeteaseJsonSerializer just skips them). Read a string when it parses, otherwise
        // consume the opaque payload so the packet is ignored instead of failing the decode.
        int start = buffer.readerIndex();
        try {
            packet.setJson(helper.readString(buffer));
        } catch (RuntimeException e) {
            buffer.readerIndex(start);
            packet.setJson("");
        }
        buffer.skipBytes(buffer.readableBytes());
    }
}
