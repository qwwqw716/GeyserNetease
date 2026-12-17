package nc.geyserext.netease.session;

import nc.geyserext.netease.NeteaseExtension;
import org.geysermc.geyser.session.auth.BedrockClientData;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

/**
 * NetEase clients often send no usable skin in their client data (empty, wrong size, fully transparent),
 * so Geyser/Floodgate have no profile texture and the player shows up skinless. This puts the default
 * Steve skin (wide arms, geometry.humanoid.custom) in its place.
 * -DGeyserNetease.Skin=auto (default: Steve only when the skin is unusable) | steve (always Steve) | keep (never touch).
 */
public final class NeteaseSkinFallback {
    private static final String MODE = System.getProperty("GeyserNetease.Skin", "auto").toLowerCase();
    private static final int STEVE_INDEX = 15; // ProvidedSkins order: slim alex..zuri (0-8), wide alex..zuri (9-17); wide/steve = 15
    private static volatile byte[] steve;

    private NeteaseSkinFallback() {}

    public static void apply(BedrockClientData data, String who) {
        if (data == null || "keep".equals(MODE)) return;
        String reason = "steve".equals(MODE) ? "已设置全部使用史蒂夫" : unusable(data);
        if (reason == null) return;
        byte[] img = steveSkin();
        if (img == null) {
            NeteaseExtension.LOG.warning("[GeyserNetease] " + who + " 皮肤不可用（" + reason + "），但取不到史蒂夫默认皮肤");
            return;
        }
        try {
            set(data, "skinId", "Standard_Steve");
            set(data, "skinData", img);
            set(data, "skinImageWidth", 64);
            set(data, "skinImageHeight", 64);
            set(data, "geometryName", "{\"geometry\":{\"default\":\"geometry.humanoid.custom\"}}".getBytes(StandardCharsets.UTF_8));
            set(data, "geometryData", new byte[0]);
            set(data, "armSize", "wide");
            set(data, "personaSkin", false);
            set(data, "premiumSkin", false);
            set(data, "skinAnimationData", "");
            NeteaseExtension.LOG.info("[GeyserNetease] " + who + " 皮肤不可用（" + reason + "），改用史蒂夫");
        } catch (Throwable t) {
            NeteaseExtension.LOG.warning("[GeyserNetease] " + who + " 设置史蒂夫皮肤失败: " + t);
        }
    }

    /** Null when the skin looks usable, otherwise why not. */
    static String unusable(BedrockClientData d) {
        byte[] s = d.getSkinData();
        if (s == null || s.length == 0) return "没有皮肤数据";
        int w = d.getSkinImageWidth(), h = d.getSkinImageHeight();
        if (w <= 0 || h <= 0 || (long) w * h * 4 != s.length) return "尺寸不对 " + w + "x" + h + " / " + s.length + " 字节";
        for (int i = 3; i < s.length; i += 4) if (s[i] != 0) return null;
        return "整张皮肤透明";
    }

    private static byte[] steveSkin() {
        byte[] cached = steve;
        if (cached != null) return cached;
        try {
            Field f = org.geysermc.geyser.skin.ProvidedSkins.class.getDeclaredField("PROVIDED_SKINS");
            f.setAccessible(true);
            Object[] skins = (Object[]) f.get(null);
            Object skin = skins[STEVE_INDEX];
            var data = (org.geysermc.geyser.api.skin.Skin) skin.getClass().getMethod("getData").invoke(skin);
            byte[] b = data.skinData();
            if (b != null && b.length == 64 * 64 * 4) { steve = b; return b; }
            NeteaseExtension.LOG.warning("[GeyserNetease] 史蒂夫默认皮肤大小异常: " + (b == null ? "null" : b.length));
        } catch (Throwable t) {
            NeteaseExtension.LOG.warning("[GeyserNetease] 读取 Geyser 默认皮肤失败: " + t);
        }
        return null;
    }

    private static void set(Object o, String field, Object value) throws ReflectiveOperationException {
        Field f = BedrockClientData.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(o, value);
    }
}
