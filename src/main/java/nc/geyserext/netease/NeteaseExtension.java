/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease;

import nc.geyserext.netease.config.*;
import nc.geyserext.netease.util.*;
import org.geysermc.event.subscribe.Subscribe;
import org.geysermc.geyser.api.event.lifecycle.GeyserPostInitializeEvent;
import org.geysermc.geyser.api.event.lifecycle.GeyserShutdownEvent;
import org.geysermc.geyser.api.extension.*;

public class NeteaseExtension implements Extension {

    /** 构建标识：用于在服务器日志中确认运行的是哪个版本。 */
    public static final String BUILD_TAG = "geyser2.12.1-r27-20261220";

    /** 诊断日志开关：-DGeyserNetease.Debug=true 打开（默认关闭）。 */
    public static final boolean DEBUG =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.Debug", "false"));

    public static ExtensionLogger LOG;
    public static volatile java.nio.file.Path DATA_DIR;
    public static NeteaseConfig CONFIG;

    /** 诊断日志：仅在 DEBUG 打开时输出。 */
    public static void debug(String message) {
        if (debugEnabled() && LOG != null) LOG.info(message);
    }

    /** debug 是否生效：系统属性 -DGeyserNetease.Debug=true 或配置文件 debug-mode: true。 */
    public static boolean debugEnabled() {
        return DEBUG || Boolean.getBoolean("GeyserNetease.Debug") || (CONFIG != null && CONFIG.debugMode());
    }

    @Subscribe
    public void onPostInit(GeyserPostInitializeEvent event) {
        LOG = logger();
        LOG.info("NetEase Extension build: " + BUILD_TAG);
        LOG.info("NetEase Extension starting...");

        CONFIG = NeteaseConfigLoader.load(this, NeteaseExtension.class);

        if (CONFIG == null) {
            LOG.error("NetEase Extension: config.yml could not be loaded; not starting the NetEase listener.");
            return;
        }
        try { DATA_DIR = dataFolder(); } catch (Throwable ignored) { }
        applyOptions();
        try {
            NeteaseRakListener.start(CONFIG);
            LOG.info("NetEase Extension initialized — RakNet v8 clients supported.");
        } catch (Throwable e) { LOG.error("Init failed", e); }
    }

    @Subscribe
    public void onShutdown(GeyserShutdownEvent event) {
        NeteaseRakListener.stop();
    }

    /**
     * r22: config.yml "options:" map. Each key K is applied as -DGeyserNetease.K unless that system property
     * was already given on the command line (command line wins). Example: options: { DropTypes: LevelSoundEventPacket }
     */
    private void applyOptions() {
        try {
            java.io.File f = dataFolder().resolve("config.yml").toFile();
            com.fasterxml.jackson.databind.JsonNode root = new com.fasterxml.jackson.databind.ObjectMapper(
                    new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).readTree(f);
            if (root == null || !root.has("options")) {
                try (java.io.InputStream in = NeteaseExtension.class.getClassLoader().getResourceAsStream("options-template.yml")) {
                    if (in != null) {
                        java.nio.file.Files.write(f.toPath(), in.readAllBytes(), java.nio.file.StandardOpenOption.APPEND);
                        LOG.info("[GeyserNetease] 已在 config.yml 末尾追加 options 模板（值均为默认）");
                        root = new com.fasterxml.jackson.databind.ObjectMapper(new com.fasterxml.jackson.dataformat.yaml.YAMLFactory()).readTree(f);
                    }
                }
            }
            com.fasterxml.jackson.databind.JsonNode opts = root == null ? null : root.get("options");
            if (opts == null || !opts.isObject()) return;
            java.util.List<String> applied = new java.util.ArrayList<>();
            java.util.Iterator<java.util.Map.Entry<String, com.fasterxml.jackson.databind.JsonNode>> it = opts.fields();
            while (it.hasNext()) {
                java.util.Map.Entry<String, com.fasterxml.jackson.databind.JsonNode> e = it.next();
                String key = "GeyserNetease." + e.getKey();
                com.fasterxml.jackson.databind.JsonNode v = e.getValue();
                if (v == null || v.isNull()) continue;
                String val;
                if (v.isArray()) {
                    StringBuilder sb = new StringBuilder();
                    for (com.fasterxml.jackson.databind.JsonNode x : v) { if (sb.length() > 0) sb.append(','); sb.append(x.asText()); }
                    val = sb.toString();
                } else val = v.asText();
                if (System.getProperty(key) != null) { applied.add(e.getKey() + "(启动参数优先，忽略)"); continue; }
                System.setProperty(key, val);
                applied.add(e.getKey() + "=" + val);
            }
            if (!applied.isEmpty()) LOG.info("[GeyserNetease] config.yml options: " + applied);
        } catch (Throwable t) {
            LOG.warning("[GeyserNetease] 读取 config.yml 的 options 失败：" + t);
        }
    }
}
