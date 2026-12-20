package nc.geyserext.netease.pack;

import nc.geyserext.netease.NeteaseExtension;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * r27 PackTrustCache: remembers which (player, pack id/version/sha) a NetEase client fully downloaded and then
 * answered COMPLETED for. With -DGeyserNetease.PackTrustCache=true a returning player whose packs are all recorded
 * skips the forced push and gets the pack stack right away. Stored in pack-cache.txt in the extension folder;
 * delete that file to make everyone download again.
 */
public final class PackCacheStore {
    public static final boolean ENABLED = Boolean.parseBoolean(System.getProperty("GeyserNetease.PackTrustCache", "false"));
    private static final Set<String> SEEN = ConcurrentHashMap.newKeySet();
    private static volatile boolean loaded;

    private PackCacheStore() {}

    private static Path file() {
        Path d = NeteaseExtension.DATA_DIR;
        return d == null ? null : d.resolve("pack-cache.txt");
    }

    private static synchronized void load() {
        if (loaded) return;
        loaded = true;
        Path f = file();
        if (f == null || !Files.exists(f)) return;
        try { SEEN.addAll(Files.readAllLines(f, StandardCharsets.UTF_8)); }
        catch (Throwable t) { NeteaseExtension.LOG.warning("[GeyserNetease] 读取 pack-cache.txt 失败：" + t); }
    }

    public static boolean hasAll(String player, List<String> keys) {
        if (!ENABLED || keys.isEmpty()) return false;
        load();
        for (String k : keys) if (!SEEN.contains(player + " " + k)) return false;
        return true;
    }

    public static synchronized void record(String player, List<String> keys) {
        load();
        StringBuilder sb = new StringBuilder();
        for (String k : keys) { String line = player + " " + k; if (SEEN.add(line)) sb.append(line).append('\n'); }
        if (sb.length() == 0) return;
        Path f = file();
        if (f == null) return;
        try { Files.writeString(f, sb, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND); }
        catch (Throwable t) { NeteaseExtension.LOG.warning("[GeyserNetease] 写入 pack-cache.txt 失败：" + t); }
    }
}
