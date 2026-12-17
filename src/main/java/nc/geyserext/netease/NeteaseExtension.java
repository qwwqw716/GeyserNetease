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
    public static final String BUILD_TAG = "geyser2.12.1-b1325-20261217";

    /** 诊断日志开关：-DGeyserNetease.Debug=true 打开（默认关闭）。 */
    public static final boolean DEBUG =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.Debug", "false"));

    public static ExtensionLogger LOG;
    public static NeteaseConfig CONFIG;

    /** 诊断日志：仅在 DEBUG 打开时输出。 */
    public static void debug(String message) {
        if (DEBUG && LOG != null) LOG.info(message);
    }

    /** debug 是否生效：系统属性 -DGeyserNetease.Debug=true 或配置文件 debug-mode: true。 */
    public static boolean debugEnabled() {
        return DEBUG || (CONFIG != null && CONFIG.debugMode());
    }

    @Subscribe
    public void onPostInit(GeyserPostInitializeEvent event) {
        LOG = logger();
        if (DEBUG) LOG.info("NetEase Extension build: " + BUILD_TAG);
        LOG.info("NetEase Extension starting...");

        CONFIG = NeteaseConfigLoader.load(this, NeteaseExtension.class);

        if (CONFIG == null) {
            LOG.error("NetEase Extension: config.yml could not be loaded; not starting the NetEase listener.");
            return;
        }
        try {
            NeteaseRakListener.start(CONFIG);
            LOG.info("NetEase Extension initialized — RakNet v8 clients supported.");
        } catch (Throwable e) { LOG.error("Init failed", e); }
    }

    @Subscribe
    public void onShutdown(GeyserShutdownEvent event) {
        NeteaseRakListener.stop();
    }
}
