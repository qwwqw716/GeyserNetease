/*
 * NetEase-specific packet layouts for protocol 860/898 clients, ported from
 * mc-dreamland/Geyser (branch netease/1.21.130, MIT License, Copyright (c) 2019-2026 GeyserMC).
 */
package nc.geyserext.netease.util.protocol;

import io.netty.buffer.ByteBuf;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.codec.BedrockPacketSerializer;
import org.cloudburstmc.protocol.bedrock.codec.v291.serializer.CommandRequestSerializer_v291;
import org.cloudburstmc.protocol.bedrock.codec.v291.serializer.ContainerOpenSerializer_v291;
import org.cloudburstmc.protocol.bedrock.codec.v291.serializer.ResourcePackClientResponseSerializer_v291;
import org.cloudburstmc.protocol.bedrock.codec.v630.serializer.SetPlayerInventoryOptionsSerializer_v630;
import org.cloudburstmc.protocol.bedrock.codec.v898.serializer.AnimateSerializer_v898;
import org.cloudburstmc.protocol.bedrock.codec.v898.serializer.ResourcePackStackSerializer_v898;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.common.util.VarInts;

public final class NeteaseExtraSerializers {
    private NeteaseExtraSerializers() {}

    /** v898 stack + two trailing NetEase VIP pack lists (resource, behavior). Without them the client drops the stack. */
    public static final BedrockPacketSerializer<ResourcePackStackPacket> STACK_V898 = new ResourcePackStackSerializer_v898() {
        @Override
        public void serialize(ByteBuf buffer, BedrockCodecHelper helper, ResourcePackStackPacket packet) {
            super.serialize(buffer, helper, packet);
            VarInts.writeUnsignedInt(buffer, 0); // NetEase VIP resource packs
            VarInts.writeUnsignedInt(buffer, 0); // NetEase VIP behavior packs
        }

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, ResourcePackStackPacket packet) {
            super.deserialize(buffer, helper, packet);
            buffer.skipBytes(buffer.readableBytes());
        }
    };

    /** NetEase adds status 5 (download failed); treat it as a refusal instead of throwing. */
    public static final BedrockPacketSerializer<ResourcePackClientResponsePacket> CLIENT_RESPONSE = new ResourcePackClientResponseSerializer_v291() {
        private final ResourcePackClientResponsePacket.Status[] statuses = ResourcePackClientResponsePacket.Status.values();

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, ResourcePackClientResponsePacket packet) {
            int status = buffer.readUnsignedByte();
            if (status == 5 || status >= statuses.length) packet.setStatus(ResourcePackClientResponsePacket.Status.REFUSED);
            else packet.setStatus(statuses[status]);
            helper.readArray(buffer, packet.getPackIds(), ByteBuf::readUnsignedShortLE, helper::readString);
        }
    };

    /** v898 Animate carries a trailing NetEase attack actor id (signed VarLong). */
    public static final BedrockPacketSerializer<AnimatePacket> ANIMATE_V898 = new AnimateSerializer_v898() {
        @Override
        public void serialize(ByteBuf buffer, BedrockCodecHelper helper, AnimatePacket packet) {
            super.serialize(buffer, helper, packet);
            VarInts.writeLong(buffer, 0);
        }

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, AnimatePacket packet) {
            super.deserialize(buffer, helper, packet);
            if (buffer.isReadable()) VarInts.readLong(buffer);
        }
    };

    /** v898 CommandRequest: NetEase "unlimit" flag before the version string. */
    public static final BedrockPacketSerializer<CommandRequestPacket> COMMAND_REQUEST_V898 = new CommandRequestSerializer_v291() {
        @Override
        public void serialize(ByteBuf buffer, BedrockCodecHelper helper, CommandRequestPacket packet) {
            super.serialize(buffer, helper, packet);
            buffer.writeBoolean(false);
            helper.writeString(buffer, "latest");
        }

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, CommandRequestPacket packet) {
            super.deserialize(buffer, helper, packet);
            buffer.readBoolean();
            helper.readString(buffer);
            packet.setVersion(48);
        }
    };

    /** v898 ContainerOpen always carries four NetEase extension fields. */
    public static final BedrockPacketSerializer<ContainerOpenPacket> CONTAINER_OPEN_V898 = new ContainerOpenSerializer_v291() {
        @Override
        public void serialize(ByteBuf buffer, BedrockCodecHelper helper, ContainerOpenPacket packet) {
            super.serialize(buffer, helper, packet);
            buffer.writeBoolean(false);
            helper.writeString(buffer, "");
            helper.writeString(buffer, "");
            buffer.writeBoolean(false);
        }

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, ContainerOpenPacket packet) {
            super.deserialize(buffer, helper, packet);
            buffer.readBoolean();
            helper.readString(buffer);
            helper.readString(buffer);
            buffer.readBoolean();
        }
    };

    /** v860+ SetPlayerInventoryOptions has one extra unsigned VarInt. */
    public static final BedrockPacketSerializer<SetPlayerInventoryOptionsPacket> INVENTORY_OPTIONS_V860 = new SetPlayerInventoryOptionsSerializer_v630() {
        @Override
        public void serialize(ByteBuf buffer, BedrockCodecHelper helper, SetPlayerInventoryOptionsPacket packet) {
            super.serialize(buffer, helper, packet);
            VarInts.writeUnsignedInt(buffer, 0);
        }

        @Override
        public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, SetPlayerInventoryOptionsPacket packet) {
            super.deserialize(buffer, helper, packet);
            if (buffer.isReadable()) VarInts.readUnsignedInt(buffer);
        }
    };

    /**
     * ClientCacheBlobStatus with the bounds checks of mc-dreamland's NeteaseClientCacheBlobStatusSerializer:
     * NetEase clients send this packet (the blob cache is on by default there); a hostile length must not make
     * the server loop or allocate before the buffer runs out. The extension never enables the blob cache, so
     * the content is only read and dropped by the handler.
     */
    public static final BedrockPacketSerializer<ClientCacheBlobStatusPacket> CLIENT_CACHE_BLOB_STATUS =
        new org.cloudburstmc.protocol.bedrock.codec.v361.serializer.ClientCacheBlobStatusSerializer_v361() {
            private static final int MAX_STATUS_ENTRIES = 4095;

            @Override
            public void deserialize(ByteBuf buffer, BedrockCodecHelper helper, ClientCacheBlobStatusPacket packet) {
                int naks = VarInts.readUnsignedInt(buffer);
                int acks = VarInts.readUnsignedInt(buffer);
                long total = (long) naks + acks;
                if (naks < 0 || acks < 0 || total > MAX_STATUS_ENTRIES || total * Long.BYTES > buffer.readableBytes()) {
                    throw new IllegalArgumentException("Invalid ClientCacheBlobStatus sizes: naks=" + naks + " acks=" + acks);
                }
                for (int i = 0; i < naks; i++) packet.getNaks().add(buffer.readLongLE());
                for (int i = 0; i < acks; i++) packet.getAcks().add(buffer.readLongLE());
            }
        };
}
