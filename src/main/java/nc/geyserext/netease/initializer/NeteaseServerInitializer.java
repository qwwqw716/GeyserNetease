/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.initializer;

import io.netty.channel.Channel;
import nc.geyserext.netease.NeteaseExtension;
import nc.geyserext.netease.handler.NetEaseUpstreamHandler;
import org.checkerframework.checker.nullness.qual.NonNull;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.CompressionCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.NoopCompression;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.SimpleCompressionStrategy;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec;
import org.cloudburstmc.protocol.bedrock.netty.codec.packet.BedrockPacketCodec_v3;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.network.bedrock.InvalidPacketHandler;
import org.geysermc.geyser.network.bedrock.raknet.RakServerInitializer;
import org.geysermc.geyser.session.GeyserSession;

/**
 * Pipeline initializer for the replacement RakNet listener.
 *
 * <p>Geyser 2.12 split the login flow into {@code LoginPacketHandler} and {@code UpstreamPacketHandler}
 * and moved the listener initializer to {@link RakServerInitializer}. Vanilla (RakNet v11) clients
 * are handed straight to Geyser's own pipeline via {@code super.initSession}; only NetEase
 * (RakNet v8) connections get the NetEase compression/packet framing and handler.</p>
 */
public class NeteaseServerInitializer extends RakServerInitializer {
    public static final int NETEASE_RAKNET = 8;
    private final GeyserImpl geyser;
    private final boolean onlyNeteaseClients;

    public NeteaseServerInitializer(GeyserImpl geyser, boolean rakCookie, boolean onlyNeteaseClients) {
        super(geyser, rakCookie);
        this.geyser = geyser;
        this.onlyNeteaseClients = onlyNeteaseClients;
    }

    private static boolean isNetEase(Channel c) {
        Integer v = c.config().getOption(RakChannelOption.RAK_PROTOCOL_VERSION);
        return v != null && v == NETEASE_RAKNET;
    }

    @Override
    protected void preInitChannel(Channel c) throws Exception {
        super.preInitChannel(c);
        // NetEase clients do not compress until NetworkSettings is negotiated.
        if (isNetEase(c)) {
            c.pipeline().replace(CompressionCodec.NAME, CompressionCodec.NAME,
                new CompressionCodec(new SimpleCompressionStrategy(new NoopCompression()), false));
        }
    }

    @Override
    protected void initPacketCodec(Channel c) throws Exception {
        // NetEase sends the merged (v3) packet header on RakNet v8, where vanilla would use the split format.
        if (isNetEase(c)) {
            c.pipeline().addLast(BedrockPacketCodec.NAME, new BedrockPacketCodec_v3());
            if (nc.geyserext.netease.netty.NeteaseBatchLimiter.LIMIT > 0) {
                // between the batch encoder and the packet codec: sees encoded packets before they are batched
                c.pipeline().addBefore(BedrockPacketCodec.NAME, nc.geyserext.netease.netty.NeteaseBatchLimiter.NAME,
                    new nc.geyserext.netease.netty.NeteaseBatchLimiter());
            }
            return;
        }
        super.initPacketCodec(c);
    }

    @Override
    public void initSession(@NonNull BedrockServerSession srv) {
        if (!isNetEase(srv.getPeer().getChannel())) {
            if (onlyNeteaseClients) {
                srv.disconnect(NeteaseExtension.CONFIG != null ? NeteaseExtension.CONFIG.disconnectMessage()
                    : "This server only accepts NetEase clients.");
                return;
            }
            // Vanilla Bedrock client: Geyser's own LoginPacketHandler pipeline, unchanged.
            super.initSession(srv);
            return;
        }
        try {
            srv.setLogging(geyser.config().debugMode()
                || (NeteaseExtension.CONFIG != null && NeteaseExtension.CONFIG.debugMode()));
            GeyserSession session = new GeyserSession(geyser, srv, getEventLoopGroup().next());
            if (!srv.isSubClient()) {
                InvalidPacketHandler handler = srv.getPeer().getChannel().pipeline().get(InvalidPacketHandler.class);
                if (handler != null) handler.setSession(session);
            }
            NeteaseExtension.debug("[GeyserNetease] New NetEase session (raknet v8)");
            srv.setPacketHandler(new NetEaseUpstreamHandler(geyser, session));
        } catch (Throwable e) {
            geyser.getLogger().error("Error initializing NetEase player!", e);
            srv.disconnect(e.getMessage());
        }
    }
}
