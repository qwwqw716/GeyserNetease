package nc.geyserext.netease.util.protocol;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodecHelper;
import org.cloudburstmc.protocol.bedrock.packet.*;

/**
 * Plain-main self test (no JUnit dependency): every NetEase codec must build against the bedrock-codec
 * version Geyser 2.12.1 ships, use RakNet v8, and carry the NetEase-only packets.
 * Run by the Gradle "neteaseCodecSelfTest" task (wired into "test").
 */
public final class NeteaseCodecRegistryTest {
    public static void main(String[] args) {
        int[] versions = {630, 686, 766, 819, 860, 898};
        for (int v : versions) {
            BedrockCodec c = NeteaseCodecRegistry.getCodec(v);
            check(c != null, "codec v" + v + " missing");
            check(c.getProtocolVersion() == v, "codec v" + v + " has protocol " + c.getProtocolVersion());
            check(c.getRaknetProtocolVersion() == 8, "codec v" + v + " raknet " + c.getRaknetProtocolVersion());
            check(c.getPacketDefinition(PyRpcPacket.class).getId() == 200, "PyRpc id v" + v);
            check(c.getPacketDefinition(StoreBuySuccessPacket.class).getId() == 202, "StoreBuySuccess id v" + v);
            check(c.getPacketDefinition(NetEaseJsonPacket.class).getId() == 203, "NetEaseJson id v" + v);
            check(c.getPacketDefinition(ConfirmSkinPacket.class).getId() == 228, "ConfirmSkin id v" + v);
            check(c.getPacketDefinition(TextPacket.class) != null, "TextPacket v" + v);

            // TextPacket CHAT round trip through the NetEase serializer (extra NetEase string field)
            BedrockCodecHelper h = c.createHelper();
            TextPacket t = new TextPacket();
            t.setType(TextPacket.Type.CHAT);
            t.setSourceName("src");
            t.setMessage("hello");
            t.setXuid("");
            t.setPlatformChatId("");
            t.setFilteredMessage("");
            ByteBuf buf = Unpooled.buffer();
            c.getPacketDefinition(TextPacket.class).getSerializer().serialize(buf, h, t);
            TextPacket back = new TextPacket();
            c.getPacketDefinition(TextPacket.class).getSerializer().deserialize(buf, h, back);
            check(back.getType() == TextPacket.Type.CHAT, "Text type v" + v);
            check("hello".equals(back.getMessage()), "Text message v" + v + " = " + back.getMessage());
            check(buf.readableBytes() == 0, "Text leftover bytes v" + v + " = " + buf.readableBytes());
            System.out.println("OK  NetEase codec v" + v + " (" + c.getMinecraftVersion() + ")");
        }
        System.out.println("All NetEase codecs OK");
    }

    private static void check(boolean ok, String msg) {
        if (!ok) throw new AssertionError(msg);
    }
}
