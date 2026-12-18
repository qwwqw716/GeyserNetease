package nc.geyserext.netease.netty;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import nc.geyserext.netease.NeteaseExtension;
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper;

/**
 * Caps how much goes into one Bedrock batch for NetEase clients.
 *
 * <p>Sits between the packet codec and the batch encoder. When the packets queued since the last flush
 * would push the batch past {@link #LIMIT} bytes (uncompressed), it flushes first, so the batch encoder
 * closes the current batch and starts a new one. NetEase clients behind the room gateway crash or stall
 * on very large messages (the gateway notes crashes above the client's 262144-byte max-message-size);
 * Geyser otherwise packs a whole tick of chunk data into one batch.</p>
 *
 * <p>-DGeyserNetease.MaxBatchBytes (default 131072, 0 = off). A single packet larger than the limit still
 * goes out alone, and is logged once per packet type.</p>
 */
public final class NeteaseBatchLimiter extends ChannelDuplexHandler {
    public static final String NAME = "netease-batch-limiter";
    public static final int LIMIT = Integer.getInteger("GeyserNetease.MaxBatchBytes", 131072);
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private int pending;

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (LIMIT > 0 && msg instanceof BedrockPacketWrapper w && w.getPacketBuffer() != null) {
            int size = w.getPacketBuffer().readableBytes() + 5;
            if (pending > 0 && pending + size > LIMIT) {
                ctx.flush();
                pending = 0;
            }
            pending += size;
            if (size > 240 * 1024) {
                String name = w.getPacket() != null ? w.getPacket().getClass().getSimpleName() : ("id " + w.getPacketId());
                if (WARNED.add(name)) {
                    NeteaseExtension.LOG.warning("[GeyserNetease] 单个包 " + name + " 未压缩 " + size + " 字节，超过 240KB，无法再拆分（网易端可能因此不稳定）");
                }
            }
        }
        ctx.write(msg, promise);
    }

    @Override
    public void flush(ChannelHandlerContext ctx) throws Exception {
        pending = 0;
        ctx.flush();
    }
}
