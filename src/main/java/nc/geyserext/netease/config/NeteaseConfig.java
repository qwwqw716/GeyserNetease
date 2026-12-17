/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.config;

import com.fasterxml.jackson.annotation.JsonProperty;

public final class NeteaseConfig {
    @JsonProperty("only-netease-clients")
    private boolean onlyNeteaseClients;
    @JsonProperty("debug-mode")
    private boolean debugMode;
    @JsonProperty("disconnect-message")
    private String disconnectMessage = "This server only accepts NetEase clients.";
    @JsonProperty("netease-address")
    private String neteaseAddress = "0.0.0.0";
    @JsonProperty("netease-port")
    private int neteasePort = 19133;

    public boolean onlyNeteaseClients() { return onlyNeteaseClients; }
    public boolean debugMode() { return debugMode; }
    public String disconnectMessage() { return disconnectMessage; }
    /** Bind address of the extension's own RakNet listener for NetEase clients. */
    public String neteaseAddress() { return neteaseAddress == null || neteaseAddress.isBlank() ? "0.0.0.0" : neteaseAddress; }
    /** UDP port of the extension's own RakNet listener (system property GeyserNetease.Port overrides it). */
    public int neteasePort() { return Integer.getInteger("GeyserNetease.Port", neteasePort); }
}
