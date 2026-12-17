/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.util;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.channel.*;
import io.netty.channel.socket.DatagramPacket;
import io.netty.util.NettyRuntime;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.internal.SystemPropertyUtil;
import nc.geyserext.netease.NeteaseExtension;
import nc.geyserext.netease.config.NeteaseConfig;
import nc.geyserext.netease.initializer.NeteaseServerInitializer;
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory;
import org.cloudburstmc.netty.channel.raknet.RakPing;
import org.cloudburstmc.netty.channel.raknet.RakPong;
import org.cloudburstmc.netty.channel.raknet.RakServerChannel;
import org.cloudburstmc.netty.channel.raknet.config.*;
import org.cloudburstmc.netty.handler.codec.raknet.server.RakServerOfflineHandler;
import org.cloudburstmc.protocol.bedrock.BedrockPong;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.configuration.GeyserConfig;
import org.geysermc.geyser.network.BedrockPingHandler;
import org.geysermc.geyser.network.ConnectionRequests;
import org.geysermc.mcprotocollib.network.helper.TransportHelper;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;

import static org.cloudburstmc.netty.channel.raknet.RakConstants.*;

/**
 * The extension's own RakNet listener for NetEase (China Edition) clients.
 *
 * <p>Since Geyser 2.12.1 (build 1280+) Geyser no longer owns a RakNet-only listener: the default
 * {@code bedrock.transport} is {@code nethernet} (WebRTC), and {@code both} additionally runs a RakNet
 * v11 listener. NetEase clients are still based on Bedrock 1.21.x and speak RakNet protocol 8, so
 * instead of rebinding Geyser's listener (which may not exist), this class binds a separate UDP port
 * ({@code netease-port}, default 19133) that accepts RakNet v8 (and, unless
 * {@code only-netease-clients} is set, RakNet v11 too) and hands every session to Geyser through
 * {@link NeteaseServerInitializer}. It works with either Geyser transport.</p>
 */
public final class NeteaseRakListener {
    private static final TransportHelper.TransportType TRANSPORT = TransportHelper.TRANSPORT_TYPE;
    private static NeteaseRakListener INSTANCE;

    private final EventLoopGroup group;
    private final EventLoopGroup childGroup;
    private final NeteaseServerInitializer initializer;
    private final Channel channel;
    private final InetSocketAddress bindAddress;

    private NeteaseRakListener(EventLoopGroup group, EventLoopGroup childGroup, NeteaseServerInitializer initializer,
                               Channel channel, InetSocketAddress bindAddress) {
        this.group = group;
        this.childGroup = childGroup;
        this.initializer = initializer;
        this.channel = channel;
        this.bindAddress = bindAddress;
    }

    public static synchronized void start(NeteaseConfig config) {
        if (INSTANCE != null) {
            NeteaseExtension.debug("[GeyserNetease] NetEase RakNet listener already running on " + INSTANCE.bindAddress);
            return;
        }
        GeyserImpl geyser = GeyserImpl.getInstance();
        try {
            INSTANCE = bind(geyser, config);
            NeteaseExtension.LOG.info("[GeyserNetease] NetEase RakNet listener started on UDP "
                + INSTANCE.bindAddress.getHostString() + ":" + INSTANCE.bindAddress.getPort()
                + (config.onlyNeteaseClients() ? " (RakNet v8 only)" : " (RakNet v8 + v11)")
                + "; Geyser transport = " + geyser.config().bedrock().transport().name().toLowerCase());
        } catch (Throwable t) {
            NeteaseExtension.LOG.error("[GeyserNetease] Failed to start NetEase RakNet listener on "
                + config.neteaseAddress() + ":" + config.neteasePort()
                + " (port in use? it must differ from Geyser's bedrock port / raknet port / webrtc-port)", t);
        }
    }

    public static synchronized void stop() {
        if (INSTANCE == null) return;
        INSTANCE.shutdown();
        INSTANCE = null;
    }

    private static NeteaseRakListener bind(GeyserImpl geyser, NeteaseConfig config) {
        GeyserConfig cfg = geyser.config();

        Integer bt = Integer.getInteger("Geyser.BedrockNetworkThreads");
        if (bt == null || bt < 1) {
            bt = Math.max(1, SystemPropertyUtil.getInt("io.netty.eventLoopThreads", NettyRuntime.availableProcessors() * 2));
        }
        EventLoopGroup group = TRANSPORT.eventLoopGroupFactory().apply(1, new DefaultThreadFactory("GeyserNeteaseServer", true));
        EventLoopGroup childGroup = TRANSPORT.eventLoopGroupFactory().apply(bt, new DefaultThreadFactory("GeyserNeteaseServerChild", true));

        boolean rakCookie = Boolean.parseBoolean(System.getProperty("Geyser.RakSendCookie", "true"));
        boolean rateLimitingDisabled = Boolean.parseBoolean(System.getProperty("Geyser.RakRateLimitingDisabled", "false"));
        int[] protocols = config.onlyNeteaseClients()
            ? new int[] {NeteaseServerInitializer.NETEASE_RAKNET}
            : new int[] {NeteaseServerInitializer.NETEASE_RAKNET, 11};

        NeteaseServerInitializer init = new NeteaseServerInitializer(geyser, rakCookie, config.onlyNeteaseClients());
        BedrockPingHandler pingResponder = new BedrockPingHandler(geyser);
        int port = config.neteasePort();

        ServerBootstrap bs = new ServerBootstrap()
            .channelFactory(RakChannelFactory.server(TRANSPORT.datagramChannelClass()))
            .group(group, childGroup)
            .option(RakChannelOption.RAK_HANDLE_PING, true)
            .option(RakChannelOption.RAK_SUPPORTED_PROTOCOLS, protocols)
            .option(RakChannelOption.RAK_MAX_MTU, cfg.advanced().bedrock().mtu())
            .option(RakChannelOption.RAK_PACKET_LIMIT, rateLimitingDisabled ? 0 : positiveProp("Geyser.RakPacketLimit", DEFAULT_PACKET_LIMIT))
            .option(RakChannelOption.RAK_GLOBAL_PACKET_LIMIT, positiveProp("Geyser.RakGlobalPacketLimit", DEFAULT_GLOBAL_PACKET_LIMIT))
            .option(RakChannelOption.RAK_SERVER_COOKIE_MODE, rakCookie ? RakServerCookieMode.ACTIVE : RakServerCookieMode.INVALID)
            .option(RakChannelOption.RAK_THROTTLE, rateLimitingDisabled ? null
                : new DefaultRakServerThrottle(positiveProp("Geyser.MaxConnectionsPerAddress", 10), 4_000, 3))
            .childHandler(init);

        InetSocketAddress address = new InetSocketAddress(config.neteaseAddress(), port);
        ChannelFuture future = bs.bind(address).syncUninterruptibly();
        if (!future.isSuccess()) {
            group.shutdownGracefully();
            childGroup.shutdownGracefully();
            init.getEventLoopGroup().shutdownGracefully();
            throw new IllegalStateException("bind failed", future.cause());
        }
        Channel ch = future.channel();
        ch.pipeline()
            .addBefore(RakServerOfflineHandler.NAME, ConnectionRequestHandler.NAME, new ConnectionRequestHandler(geyser))
            .addAfter(RakServerOfflineHandler.NAME, PingHandler.NAME, new PingHandler(pingResponder, port));
        return new NeteaseRakListener(group, childGroup, init, ch, address);
    }

    private void shutdown() {
        try {
            channel.close().syncUninterruptibly();
            childGroup.shutdownGracefully(100, 500, TimeUnit.MILLISECONDS).sync();
            group.shutdownGracefully(100, 500, TimeUnit.MILLISECONDS).sync();
            initializer.getEventLoopGroup().shutdownGracefully(100, 500, TimeUnit.MILLISECONDS).sync();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            NeteaseExtension.LOG.error("[GeyserNetease] Error stopping NetEase RakNet listener", t);
        }
    }

    private static int positiveProp(String p, int d) {
        String v = System.getProperty(p);
        try {
            int x = v != null ? Integer.parseInt(v) : d;
            return x < 1 ? d : x;
        } catch (NumberFormatException e) {
            return d;
        }
    }

    /** Fires Geyser's {@code ConnectionRequestEvent} for new RakNet connections, like Geyser's own RakNet listener. */
    @ChannelHandler.Sharable
    private static final class ConnectionRequestHandler extends ChannelInboundHandlerAdapter {
        static final String NAME = "netease-connection-request-handler";
        private final GeyserImpl geyser;

        ConnectionRequestHandler(GeyserImpl geyser) { this.geyser = geyser; }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (!(msg instanceof DatagramPacket packet)) { ctx.fireChannelRead(msg); return; }
            ByteBuf buf = packet.content();
            if (!buf.isReadable()) { buf.release(); return; }
            ByteBuf magic = ctx.channel().config().getOption(RakChannelOption.RAK_UNCONNECTED_MAGIC);
            int start = buf.readerIndex();
            boolean request;
            try {
                request = buf.readUnsignedByte() == ID_OPEN_CONNECTION_REQUEST_1
                    && buf.isReadable(magic.readableBytes())
                    && ByteBufUtil.equals(buf.readSlice(magic.readableBytes()), magic);
            } finally {
                buf.readerIndex(start);
            }
            if (!request) { ctx.fireChannelRead(msg); return; }

            InetSocketAddress sender = packet.sender();
            InetSocketAddress client = ((RakServerChannel) ctx.channel()).getClientAddress(sender);
            if (ConnectionRequests.accept(geyser, client != null ? client : sender, null, "NetEase RakNet")) {
                ctx.fireChannelRead(msg);
                return;
            }
            packet.release();
            long guid = ctx.channel().config().getOption(RakChannelOption.RAK_GUID);
            ByteBuf out = ctx.alloc().ioBuffer(25, 25);
            out.writeByte(ID_CONNECTION_BANNED);
            out.writeBytes(magic, magic.readerIndex(), magic.readableBytes());
            out.writeLong(guid);
            ctx.writeAndFlush(new DatagramPacket(out, sender));
        }
    }

    /** Answers unconnected pings with Geyser's MOTD, advertising this listener's port. */
    @ChannelHandler.Sharable
    private static final class PingHandler extends SimpleChannelInboundHandler<RakPing> {
        static final String NAME = "netease-rak-ping-handler";
        private final BedrockPingHandler responder;
        private final int port;

        PingHandler(BedrockPingHandler responder, int port) { this.responder = responder; this.port = port; }

        @Override
        protected void channelRead0(ChannelHandlerContext ctx, RakPing msg) {
            long guid = ctx.channel().config().getOption(RakChannelOption.RAK_GUID);
            InetSocketAddress client = ((RakServerChannel) ctx.channel()).getClientAddress(msg.getSender());
            BedrockPong pong = responder.onQuery(guid, client, null).ipv4Port(port).ipv6Port(port);
            RakPong reply = msg.reply(guid, pong.toByteBuf());
            ctx.writeAndFlush(reply);
        }
    }
}
