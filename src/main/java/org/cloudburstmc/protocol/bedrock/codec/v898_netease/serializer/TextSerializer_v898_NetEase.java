package org.cloudburstmc.protocol.bedrock.codec.v898_netease.serializer;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.v898.serializer.TextSerializer_v898;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;

/**
 * Bedrock 1.21.130 (v898) reworked the TextPacket layout (oneOf MessageOnly / AuthorAndMessage /
 * MessageAndParams). NetEase clients append one extra string to CHAT/POPUP text packets; this keeps
 * the vanilla v898 layout and appends that field at the end, exactly like
 * {@code TextSerializer_v686_NetEase} does for the v685 layout.
 * <p>NOTE: the position of the NetEase extra field on 1.21.130-based NetEase clients is assumed
 * (by analogy with older NetEase codecs) and has not been verified against a real client.</p>
 */
public class TextSerializer_v898_NetEase extends TextSerializer_v898 {
    public static final TextSerializer_v898_NetEase INSTANCE = new TextSerializer_v898_NetEase();

    @Override
    public void serialize(ByteBuf buffer, BedrockCodecHelper helper, TextPacket packet) {
        super.serialize(buffer, helper, packet);
        TextPacket.Type type = packet.getType();
        if (type == TextPacket.Type.CHAT || type == TextPacket.Type.POPUP) {
            helper.writeString(buffer, textExtra(packet));
        }
    }

    private static String textExtra(TextPacket packet) {
        if ("message".equals(System.getProperty("GeyserNetease.TextExtraField")) && packet.getMessage() != null) {
            return packet.getMessage();
        }
        return "";
    }

    @Override
    public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, TextPacket packet) {
        super.deserialize(buffer, helper, packet);
        TextPacket.Type type = packet.getType();
        if ((type == TextPacket.Type.CHAT || type == TextPacket.Type.POPUP) && buffer.isReadable()) {
            helper.readString(buffer);
        }
    }
}
