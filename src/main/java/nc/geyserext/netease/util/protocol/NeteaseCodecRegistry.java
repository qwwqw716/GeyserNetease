/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.util.protocol;

import org.cloudburstmc.protocol.bedrock.codec.*;
import org.cloudburstmc.protocol.bedrock.codec.v630_netease.Bedrock_v630_NetEase;
import org.cloudburstmc.protocol.bedrock.codec.v686_netease.Bedrock_v686_NetEase;
import org.cloudburstmc.protocol.bedrock.codec.v766_netease.Bedrock_v766_NetEase;
import org.cloudburstmc.protocol.bedrock.codec.v819_netease.Bedrock_v819_NetEase;
import org.cloudburstmc.protocol.bedrock.codec.v860_netease.Bedrock_v860_NetEase;
import org.cloudburstmc.protocol.bedrock.codec.v898_netease.Bedrock_v898_NetEase;
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class NeteaseCodecRegistry {

    private static final Map<Integer, BedrockCodec> CODECS = new ConcurrentHashMap<>();

    static {
        register(Bedrock_v630_NetEase.CODEC);
        register(Bedrock_v686_NetEase.CODEC);
        register(Bedrock_v766_NetEase.CODEC);
        register(Bedrock_v819_NetEase.CODEC);
        register(Bedrock_v860_NetEase.CODEC);
        register(Bedrock_v898_NetEase.CODEC);
    }

    /**
     * 解码上限。
     *
     * <p>这里曾经全部设为 {@link Integer#MAX_VALUE}，等于把 bedrock-codec 内置的畸形包防护
     * 整体关掉：客户端只要在包里声明一个超大长度（例如 BiomeDefinitionList 的 tag 数量），
     * 就能让服务端按该长度预分配内存，直接 OutOfMemoryError 杀掉整个 JVM。
     * 现在改用与上游 Geyser/bedrock-codec 一致的上限，既保留防护，又足够容纳正常网易包
     * （皮肤贴图 &lt; 1MB、geo JSON &lt; 32KB、列表条目远小于 1536）。</p>
     */
    private static final EncodingSettings ENCODING = EncodingSettings.builder()
        .maxListSize(1536)
        .maxByteArraySize(1024 * 1024)
        .maxNetworkNBTSize(512 * 1024 * 1024)
        .maxItemNBTSize(100 * 1024)
        .maxStringLength(32 * 1024)
        .build();

    private static void register(BedrockCodec c) {
        // One helper per connection (the factory is called for every pipeline). Before r7 a single helper was
        // shared by every NetEase session, so per-session state (Geyser's item/block registries, the hash-aware
        // block registry, the item ID translator) leaked between players.
        BedrockCodec.Builder b = c.toBuilder().helper(() -> {
            BedrockCodecHelper h = c.createHelper();
            h.setEncodingSettings(ENCODING);
            return h;
        });
        int v = c.getProtocolVersion();
        b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.ResourcePackClientResponsePacket.class, NeteaseExtraSerializers.CLIENT_RESPONSE);
        b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.ClientCacheBlobStatusPacket.class, NeteaseExtraSerializers.CLIENT_CACHE_BLOB_STATUS);
        if (v >= 860) {
            b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.SetPlayerInventoryOptionsPacket.class, NeteaseExtraSerializers.INVENTORY_OPTIONS_V860);
        }
        if (v >= 898) {
            b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.ResourcePackStackPacket.class, NeteaseExtraSerializers.STACK_V898);
            b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.AnimatePacket.class, NeteaseExtraSerializers.ANIMATE_V898);
            b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket.class, NeteaseExtraSerializers.COMMAND_REQUEST_V898);
            b.updateSerializer(org.cloudburstmc.protocol.bedrock.packet.ContainerOpenPacket.class, NeteaseExtraSerializers.CONTAINER_OPEN_V898);
        }
        CODECS.put(v, b.build());
    }

    public static BedrockCodec getCodec(int version) { return CODECS.get(version); }
}
