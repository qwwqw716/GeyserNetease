/*
 * Ported from mc-dreamland/Geyser (branch netease/1.21.130, MIT License, Copyright (c) 2019-2025 GeyserMC):
 * core/src/main/java/org/geysermc/geyser/network/netease/serializers/NeteaseTextSerializer.java (V898).
 */
package org.cloudburstmc.protocol.bedrock.codec.v898_netease.serializer;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.v898.serializer.TextSerializer_v898;
import org.cloudburstmc.protocol.bedrock.packet.TextPacket;
import org.cloudburstmc.protocol.common.util.TextConverter;

/**
 * TextPacket for NetEase clients based on Bedrock 1.21.130 (protocol 898).
 *
 * <p>Layout taken from mc-dreamland/Geyser: NetEase adds a parameter list to the AuthorAndMessage variant
 * (CHAT / WHISPER / ANNOUNCEMENT), written right after the message and before the vanilla suffix
 * (xuid, platform chat id, optional filtered message). Every other variant keeps the vanilla v898 layout.</p>
 *
 * <p>Before r7 this class appended one extra string after the vanilla suffix of CHAT and POPUP packets;
 * that guess did not match the mc-dreamland layout and is gone.</p>
 */
public class TextSerializer_v898_NetEase extends TextSerializer_v898 {
    public static final TextSerializer_v898_NetEase INSTANCE = new TextSerializer_v898_NetEase();

    @Override
    public void serialize(ByteBuf buffer, BedrockCodecHelper helper, TextPacket packet) {
        TextPacket.Type type = packet.getType();
        if (type != TextPacket.Type.CHAT && type != TextPacket.Type.WHISPER && type != TextPacket.Type.ANNOUNCEMENT) {
            super.serialize(buffer, helper, packet);
            return;
        }

        TextConverter converter = helper.getTextConverter();
        CharSequence message = packet.getMessage(CharSequence.class);
        Boolean needsTranslation = converter.needsTranslation(message);
        buffer.writeBoolean(needsTranslation != null ? needsTranslation : packet.isNeedsTranslation());
        buffer.writeByte(1); // AuthorAndMessage
        helper.writeString(buffer, "chat");
        helper.writeString(buffer, "whisper");
        helper.writeString(buffer, "announcement");
        buffer.writeByte(type.ordinal());
        helper.writeString(buffer, packet.getSourceName() == null ? "" : packet.getSourceName());
        String text = converter.serialize(message);
        helper.writeString(buffer, text.isEmpty() ? " " : text);

        // NetEase adds parameters to AuthorAndMessage, before the standard packet suffix.
        helper.writeArray(buffer, packet.getParameters(), helper::writeString);
        helper.writeString(buffer, packet.getXuid() == null ? "" : packet.getXuid());
        helper.writeString(buffer, packet.getPlatformChatId() == null ? "" : packet.getPlatformChatId());
        String filtered = converter.serialize(packet.getFilteredMessage(CharSequence.class));
        helper.writeOptional(buffer, s -> !s.isEmpty(), filtered, (buf, codecHelper, s) -> codecHelper.writeString(buf, s));
    }

    @Override
    public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, TextPacket packet) {
        // The category byte follows needsTranslation in v898. Other categories keep the vanilla layout.
        if (buffer.readableBytes() < 2 || buffer.getUnsignedByte(buffer.readerIndex() + 1) != 1) {
            super.deserialize(buffer, helper, packet);
            return;
        }

        TextConverter converter = helper.getTextConverter();
        boolean needsTranslation = buffer.readBoolean();
        packet.setNeedsTranslation(needsTranslation);
        buffer.readUnsignedByte(); // AuthorAndMessage
        for (int i = 0; i < 3; i++) {
            helper.readString(buffer);
        }
        int typeIndex = buffer.readUnsignedByte();
        TextPacket.Type[] types = TextPacket.Type.values();
        if (typeIndex >= types.length) {
            throw new IllegalArgumentException("Invalid TextPacket type " + typeIndex);
        }
        packet.setType(types[typeIndex]);
        packet.setSourceName(helper.readString(buffer));
        packet.setMessage(converter.deserialize(helper.readString(buffer), needsTranslation));
        helper.readArray(buffer, packet.getParameters(), helper::readString);
        packet.setXuid(helper.readString(buffer));
        packet.setPlatformChatId(helper.readString(buffer));
        String filtered = helper.readOptional(buffer, "", (buf, codecHelper) -> codecHelper.readString(buf));
        packet.setFilteredMessage(converter.deserialize(filtered, needsTranslation));
    }
}
