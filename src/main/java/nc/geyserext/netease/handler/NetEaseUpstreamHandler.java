/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.handler;

import nc.geyserext.netease.NeteaseExtension;
import nc.geyserext.netease.session.NeteaseSession;
import nc.geyserext.netease.util.protocol.NeteaseCodecRegistry;
import org.cloudburstmc.math.vector.Vector3i;
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption;
import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec;
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm;
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryActionData;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventorySource;
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType;
import org.cloudburstmc.protocol.bedrock.netty.codec.compression.*;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.cloudburstmc.protocol.bedrock.util.*;
import org.cloudburstmc.protocol.common.PacketSignal;
import org.geysermc.geyser.GeyserImpl;
import org.geysermc.geyser.api.event.bedrock.SessionInitializeEvent;
import org.geysermc.geyser.event.type.SessionLoadResourcePacksEventImpl;
import org.geysermc.geyser.network.bedrock.GameProtocol;
import org.geysermc.geyser.registry.BlockRegistries;
import org.geysermc.geyser.registry.Registries;
import org.geysermc.geyser.session.GeyserSession;
import org.geysermc.geyser.api.network.AuthType;
import org.geysermc.geyser.session.auth.*;
import org.geysermc.geyser.text.GeyserLocale;
import org.geysermc.mcprotocollib.protocol.data.game.entity.object.Direction;
import org.geysermc.mcprotocollib.protocol.data.game.entity.player.PlayerAction;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.player.ServerboundPlayerActionPacket;

import javax.crypto.SecretKey;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.*;

public class NetEaseUpstreamHandler extends UpstreamHandlerBase {

    /**
     * 网易局域网客户端的客户端数据里 ServerAddress 常为 ":0" 或含 '|' 的非法值
     * （形如 "host|port"）。GeyserSession.joinAddress() 会原样取用，
     * forward-hostname=true 时 java 握手就带着这个非法 hostname 发给 Velocity，
     * Velocity 在登录阶段直接静默掐断连接（前线处理器不打日志）。
     */
    private static final String FORCED_SERVER_ADDRESS =
        System.getProperty("GeyserNetease.ServerAddress", "example.com:19132");

    private static void patchServerAddress(BedrockClientData bcd) {
        if (bcd == null) return;
        try {
            String cur = bcd.getServerAddress();
            NeteaseExtension.LOG.info("[GeyserNetease] 客户端 ServerAddress=" + (cur == null ? "null" : "\"" + cur + "\""));
            if (cur != null && !cur.isEmpty() && !cur.startsWith(":") && !cur.contains("|")) return;
            boolean ok = false;
            try {
                java.lang.reflect.Method m = BedrockClientData.class.getDeclaredMethod("setServerAddress", String.class);
                m.setAccessible(true); m.invoke(bcd, FORCED_SERVER_ADDRESS); ok = true;
            } catch (Throwable ignored) {}
            if (!ok) {
                java.lang.reflect.Field fl = BedrockClientData.class.getDeclaredField("serverAddress");
                fl.setAccessible(true); fl.set(bcd, FORCED_SERVER_ADDRESS);
            }
            NeteaseExtension.LOG.info("[GeyserNetease] 已修正 ServerAddress -> \"" + FORCED_SERVER_ADDRESS + "\"（java 握手 hostname 依赖它）");
        } catch (Throwable e) {
            NeteaseExtension.LOG.error("[GeyserNetease] 修正 ServerAddress 失败: " + e);
        }
    }

    /**
     * Geyser 2.12.x only ships registries (block palette, items, tags) for Bedrock 26.40+ (protocol 2168+),
     * while NetEase clients are on Bedrock 1.21.x (protocol 630..898). Geyser's {@code VersionedRegistry.forVersion}
     * throws for anything older than its oldest palette, so the NetEase session is mapped onto one Geyser
     * protocol version: by default the OLDEST one Geyser supports (closest in content to 1.21.x, and keeps
     * Geyser's "26.50+ only" feature checks off). Override with -DGeyserNetease.SpoofedProtocol=&lt;protocol&gt;.
     */
    static int spoofedProtocolVersion() {
        java.util.List<Integer> supported = supportedBedrockProtocols();
        Integer forced = Integer.getInteger("GeyserNetease.SpoofedProtocol");
        if (forced != null && (supported.isEmpty() || supported.contains(forced))) return forced;
        if (supported.isEmpty()) return GameProtocol.DEFAULT_BEDROCK_PROTOCOL;
        return java.util.Collections.min(supported);
    }

    private static volatile java.util.List<Integer> SUPPORTED_CACHE;

    /**
     * Reads Geyser's supported Bedrock protocol list by reflection. The field's type changes between Geyser
     * builds (IntList, List&lt;Integer&gt;, List&lt;BedrockCodec&gt;, int[], SUPPORTED_BEDROCK_CODECS ...), and a
     * direct reference fails with NoSuchFieldError on builds other than the one we compiled against.
     */
    static java.util.List<Integer> supportedBedrockProtocols() {
        java.util.List<Integer> cached = SUPPORTED_CACHE;
        if (cached != null) return cached;
        java.util.List<Integer> out = new java.util.ArrayList<>();
        for (String name : new String[]{"SUPPORTED_BEDROCK_PROTOCOLS", "SUPPORTED_BEDROCK_CODECS"}) {
            try {
                java.lang.reflect.Field f = GameProtocol.class.getDeclaredField(name);
                f.setAccessible(true);
                Object v = f.get(null);
                if (v instanceof int[] arr) { for (int i : arr) out.add(i); }
                else if (v instanceof Iterable<?> it) {
                    for (Object o : it) {
                        if (o instanceof Number n) out.add(n.intValue());
                        else if (o instanceof BedrockCodec c) out.add(c.getProtocolVersion());
                        else if (o != null) {
                            try { out.add(((Number) o.getClass().getMethod("getProtocolVersion").invoke(o)).intValue()); }
                            catch (Throwable ignored) {}
                        }
                    }
                }
                if (!out.isEmpty()) break;
            } catch (Throwable ignored) {}
        }
        if (out.isEmpty()) {
            NeteaseExtension.LOG.warning("[GeyserNetease] 读不到 Geyser 支持的协议列表，改用默认协议 " + GameProtocol.DEFAULT_BEDROCK_PROTOCOL);
        }
        SUPPORTED_CACHE = java.util.Collections.unmodifiableList(out);
        return SUPPORTED_CACHE;
    }

    private NeteaseSession neteaseSession;
    private final java.util.Map<java.util.UUID, nc.geyserext.netease.pack.NeteasePackAdapter.Patched> patchedPacks = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * NetEase (local room) clients answer ResourcePacksInfo with HAVE_ALL_PACKS/COMPLETED without asking for the packs.
     * Force mode pushes every pack anyway: the first such answer is treated as SEND_PACKS for all packs, and the
     * stack is sent after the last chunk if the client does not ask for it. -DGeyserNetease.PackForce=false turns it off.
     */
    private static final boolean PACK_FORCE = Boolean.parseBoolean(System.getProperty("GeyserNetease.PackForce", "true"));
    /** In force mode, advertise an empty pack list in ResourcePacksInfo (as other NetEase servers do). */
    private static final boolean PACK_FORCE_EMPTY_INFO = Boolean.parseBoolean(System.getProperty("GeyserNetease.PackForceEmptyInfo", "true"));
    private final java.util.List<String> forcedPackIds = new java.util.ArrayList<>();
    private boolean forceStarted = false;
    private volatile boolean stackSent = false;
    private boolean trustedCache = false;

    private String cachePlayerKey() {
        var a = session.getAuthData();
        if (a == null) return "?";
        String x = a.xuid();
        return (x != null && !x.isEmpty() && !"0".equals(x)) ? "x" + x : "n" + a.name();
    }

    /** One key per forced pack: id_version plus the sha256 of the bytes we serve, so any content change re-downloads. */
    private java.util.List<String> cacheKeys() {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String id : forcedPackIds) {
            String sha = "";
            try {
                var p = patchedPacks.get(java.util.UUID.fromString(id.split("_")[0]));
                if (p != null) sha = java.util.HexFormat.of().formatHex(p.sha256()).substring(0, 16);
                else {
                    var h = this.resourcePackLoadEvent.getPacks().get(java.util.UUID.fromString(id.split("_")[0]));
                    if (h != null) sha = java.util.HexFormat.of().formatHex(h.codec().sha256()).substring(0, 16);
                }
            } catch (Throwable ignored) { }
            out.add(id + "_" + sha);
        }
        return out;
    }

    @Override
    protected nc.geyserext.netease.pack.NeteasePackAdapter.Patched patchedPack(java.util.UUID packId) {
        return patchedPacks.get(packId);
    }

    /** Builds the ResourcePacksInfo for a NetEase client: every pack patched for its engine version, URL packs sent by chunks. */
    private ResourcePacksInfoPacket buildPacksInfo() {
        ResourcePacksInfoPacket rpi = new ResourcePacksInfoPacket();
        String gameVersion = session.getClientData() != null ? session.getClientData().getGameVersion() : null;
        int[] client = nc.geyserext.netease.pack.NeteasePackAdapter.parseVersion(gameVersion);
        for (var e : this.resourcePackLoadEvent.infoPacketEntries()) {
            if (nc.geyserext.netease.pack.NeteasePackAdapter.skipped(e.getPackId())) {
                NeteaseExtension.LOG.info("[GeyserNetease] 跳过资源包 " + e.getPackId() + "（PackSkip）");
                continue;
            }
            var holder = this.resourcePackLoadEvent.getPacks().get(e.getPackId());
            if (holder != null) {
                var p = nc.geyserext.netease.pack.NeteasePackAdapter.get(holder, client);
                if (p != null) {
                    patchedPacks.put(e.getPackId(), p);
                    e.setPackVersion(nc.geyserext.netease.pack.NeteasePackAdapter.bumped(e.getPackVersion()));
                    e.setPackSize(p.data().length);
                    if (!nc.geyserext.netease.pack.NeteasePackAdapter.KEEP_CDN && e.getCdnUrl() != null && !e.getCdnUrl().isEmpty()) {
                        NeteaseExtension.LOG.info("[GeyserNetease] 资源包 " + e.getPackId() + " 改为直接分块发送（原 URL " + e.getCdnUrl() + "）");
                        e.setCdnUrl("");
                    }
                }
            }
            rpi.getResourcePackInfos().add(e);
        }
        forcedPackIds.clear();
        for (var e : rpi.getResourcePackInfos()) forcedPackIds.add(e.getPackId() + "_" + e.getPackVersion());
        rpi.setVibrantVisualsForceDisabled(!session.isAllowVibrantVisuals());
        rpi.setForcedToAccept(geyser.config().gameplay().forceResourcePacks() || resourcePackLoadEvent.isIntegratedPackActive());
        rpi.setWorldTemplateId(java.util.UUID.randomUUID());
        rpi.setWorldTemplateVersion("*");
        NeteaseExtension.LOG.info("[GeyserNetease] 下发资源包 " + rpi.getResourcePackInfos().size() + " 个（客户端 " + gameVersion + "），强制=" + rpi.isForcedToAccept());
        for (var e : rpi.getResourcePackInfos()) {
            NeteaseExtension.LOG.info("[GeyserNetease]   包 " + e.getPackId() + " v" + e.getPackVersion() + " 大小=" + e.getPackSize() + (patchedPacks.containsKey(e.getPackId()) ? "" : "（未适配）"));
        }
        if (PACK_FORCE && !forcedPackIds.isEmpty()) {
            NeteaseExtension.LOG.info("[GeyserNetease] 强制推送模式: 客户端回应后主动下发 " + forcedPackIds.size() + " 个包" + (PACK_FORCE_EMPTY_INFO ? "（ResourcePacksInfo 列表留空）" : ""));
            if (PACK_FORCE_EMPTY_INFO) rpi.getResourcePackInfos().clear();
        }
        return rpi;
    }
    public NetEaseUpstreamHandler(GeyserImpl geyser, GeyserSession session) {
        super(geyser, session);
    }

    @Override
    public PacketSignal handle(RequestNetworkSettingsPacket packet) {
        Integer rakVer = getRakVersion();
        boolean isNetEase = rakVer != null && rakVer == 8;
        if (!isNetEase) return super.handle(packet);

        BedrockCodec codec = NeteaseCodecRegistry.getCodec(packet.getProtocolVersion());
        if (codec == null) return super.handle(packet);

        session.getUpstream().getSession().setCodec(codec);
        neteaseSession = new NeteaseSession(session, packet.getProtocolVersion(), codec);

        NetworkSettingsPacket resp = new NetworkSettingsPacket();
        resp.setCompressionAlgorithm(PacketCompressionAlgorithm.ZLIB);
        resp.setCompressionThreshold(512);
        session.sendUpstreamPacketImmediately(resp);

        NetEaseCompression nc = new NetEaseCompression();
        nc.setLevel(geyser.config().advanced().bedrock().compressionLevel());
        session.getUpstream().getSession().getPeer().setCompression(new SimpleCompressionStrategy(nc));

        networkSettingsRequested = true;
        return PacketSignal.HANDLED;
    }

    @Override
    public PacketSignal handle(LoginPacket packet) {
        if (neteaseSession == null) return super.handle(packet);
        if (!networkSettingsRequested) { session.disconnect("Protocol error"); return PacketSignal.HANDLED; }
        if (receivedLoginPacket) { session.disconnect("Duplicate login"); session.forciblyCloseUpstream(); return PacketSignal.HANDLED; }
        receivedLoginPacket = true;

        try {
            if (packet.getAuthPayload() instanceof CertificateChainPayload chain) {
                ChainValidationResult result = NetEaseEncryptionUtils.validateChain(chain);
                var extra = result.identityClaims().extraData;
                String name = extra.displayName != null ? extra.displayName : "NetEasePlayer";
                Long iat = (Long) result.rawIdentityClaims().get("iat");

                long neteaseUid = 0;
                Object red = result.rawIdentityClaims().get("extraData");
                if (red instanceof Map) {
                    Object u = ((Map<?, ?>) red).get("uid");
                    if (u instanceof Number) neteaseUid = ((Number) u).longValue();
                }
                if (neteaseUid == 0) neteaseUid = Math.abs(name.hashCode());
                neteaseSession.setUid(neteaseUid);

                String rawId = extra.identity != null ? extra.identity.toString() : null;
                UUID javaUuid = toStableUUID(rawId, neteaseUid);

                String xuid = String.valueOf(neteaseUid);

                String javaName = toJavaSafeName(name, neteaseUid);
                if (!javaName.equals(name)) {
                    NeteaseExtension.LOG.info("[GeyserNetease] 网易昵称 \"" + name + "\" 含 Java 不允许的字符，进服用户名改为 " + javaName);
                    name = javaName;
                }

                session.setAuthData(new AuthData(name, javaUuid, xuid, iat != null ? iat : -1, extra.minecraftId != null ? extra.minecraftId : ""));
                session.setCertChainData(chain.getChain());

                if (packet.getClientJwt() != null && !packet.getClientJwt().isEmpty()) {
                    try {
                        byte[] cd = EncryptionUtils.verifyClientData(packet.getClientJwt(), result.identityClaims().parsedIdentityPublicKey());
                        if (cd != null) { BedrockClientData bcd = GeyserImpl.GSON.fromJson(new String(cd), BedrockClientData.class); bcd.setOriginalString(packet.getClientJwt()); session.setClientData(bcd); }
                    } catch (Exception ignored) {}
                }
                if (session.getClientData() == null)
                    session.setClientData(buildFakeClientData(name));
                patchServerAddress(session.getClientData());
                nc.geyserext.netease.session.NeteaseSkinFallback.apply(session.getClientData(), name);

                neteaseSession.setLoginDeferred(false);
                NeteaseExtension.LOG.info("[GeyserNetease] 已跳过 ServerToClientHandshake（网易客户端收到该包会静默忽略并超时）");
            }
        } catch (Exception e) { session.disconnect("disconnectionScreen.internalError.cantConnect"); NeteaseExtension.LOG.error("NetEase auth failed", e); return PacketSignal.HANDLED; }

        int spoofedVersion = spoofedProtocolVersion();
        NeteaseExtension.debug("[GeyserNetease] NetEase protocol v" + neteaseSession.codec().getProtocolVersion() + " -> Geyser registries v" + spoofedVersion);
        var shared = BlockRegistries.BLOCKS.forVersion(spoofedVersion);
        var blockMappings = shared;
        try { blockMappings = nc.geyserext.netease.session.SpoofedUpstream.cloneBlockMappings(shared); }
        catch (Throwable e) { NeteaseExtension.LOG.error("BlockMappings clone failed, using shared: " + e.getMessage()); }
        session.setBlockMappings(blockMappings);
        session.setItemMappings(Registries.ITEMS.forVersion(spoofedVersion));

        boolean patched = false;
        try { patched = nc.geyserext.netease.session.SpoofedUpstream.patchAll(blockMappings); }
        catch (Throwable e) { NeteaseExtension.LOG.error("BlockMappings Unsafe: " + e.getMessage()); }

        int maxId = 0;
        for (int i = 0; blockMappings.getDefinition(i) != null; i++) maxId = i;
        int[] rtToHash = new int[maxId + 1];
        boolean[] hValid = new boolean[maxId + 1];
        java.util.Map<Integer, org.geysermc.geyser.registry.type.GeyserBedrockBlock> byHash = new java.util.HashMap<>();
        try {
            for (int i = 0; i <= maxId; i++) {
                var block = blockMappings.getDefinition(i);
                if (block instanceof org.geysermc.geyser.registry.type.GeyserBedrockBlock) {
                    var gb = (org.geysermc.geyser.registry.type.GeyserBedrockBlock) block;
                    if (gb.getState() != null) {
                        rtToHash[i] = nc.geyserext.netease.util.BlockHashUtils.fnv1a32Nbt(gb.getState());
                        hValid[i] = true;
                        byHash.put(rtToHash[i], gb);
                    }
                }
            }
        } catch (Throwable t) {
            // 单个方块定义异常不应影响整局游戏，保留已构建的部分哈希表。
            NeteaseExtension.LOG.error("Block hash table build failed", t);
        }

        nc.geyserext.netease.session.SpoofedUpstream spoofed = null;
        try {
            spoofed = new nc.geyserext.netease.session.SpoofedUpstream(
                session.getUpstream(), session.getUpstream().getSession(), rtToHash, hValid, patched, neteaseSession.uid(), spoofedVersion,
                patched ? new nc.geyserext.netease.util.HashAwareBlockRegistry(byHash, blockMappings) : null);
            java.lang.reflect.Field upF = org.geysermc.geyser.session.GeyserSession.class.getDeclaredField("upstream");
            upF.setAccessible(true); upF.set(session, spoofed);
            if (session.getAuthData() != null) spoofed.setSelf(session.getAuthData().uuid(), session.getAuthData().name());
        } catch (Exception e) { NeteaseExtension.LOG.error("SpoofedUpstream inject failed: " + e.getMessage()); spoofed = null; }
        installItemRemap(spoofed, patched);

        geyser.getSessionManager().addPendingSession(session);
        geyser.eventBus().fire(new SessionInitializeEvent(session));
        this.resourcePackLoadEvent = new SessionLoadResourcePacksEventImpl(session);
        this.geyser.eventBus().fireEventElseKick(this.resourcePackLoadEvent, session);
        if (session.isClosed()) return PacketSignal.HANDLED;
        session.integratedPackActive(resourcePackLoadEvent.isIntegratedPackActive());
        PlayStatusPacket ps = new PlayStatusPacket();
        ps.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
        session.sendUpstreamPacket(ps);

        ResourcePacksInfoPacket rpi = buildPacksInfo();
        session.sendUpstreamPacket(rpi);

        if (SNIFF_ENABLED) startJavaSniffer();
        GeyserLocale.loadGeyserLocale(session.locale());
        return PacketSignal.HANDLED;
    }

    /** Item runtime-ID remap 26.40 -> 1.21.130 for protocol-898 sessions; -DGeyserNetease.ItemRemap=false turns it off. */
    private static final boolean ITEM_REMAP =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.ItemRemap", "true"));

    private void installItemRemap(nc.geyserext.netease.session.SpoofedUpstream spoofed, boolean hashedBlocks) {
        if (!ITEM_REMAP || spoofed == null) return;
        try {
            var helper = session.getUpstream().getSession().getPeer().getCodecHelper();
            if (!(helper instanceof org.cloudburstmc.protocol.bedrock.codec.v898_netease.BedrockCodecHelper_v898_NetEase neHelper)) {
                NeteaseExtension.debug("[GeyserNetease] 协议 v" + neteaseSession.codec().getProtocolVersion() + " 没有物品 ID 映射表，物品按 Geyser 原 ID 发送");
                return;
            }
            var remap = nc.geyserext.netease.item.NeteaseItemRemap.forMappings(session.getItemMappings(), hashedBlocks);
            neHelper.setItemTranslator(remap);
            spoofed.setItemRemap(remap);
        } catch (Throwable t) {
            NeteaseExtension.LOG.error("[GeyserNetease] 物品 ID 映射安装失败，物品将按 Geyser 原 ID 发送（客户端可能显示为透明）", t);
        }
    }

    /**
     * mc-dreamland/Geyser (BedrockSetLocalPlayerAsInitializedTranslator) sends NetEase's SET_ENTITY_GRAVITY event
     * (-0.08, vanilla player gravity) on the NetEase JSON channel (packet 203) once the local player is initialized
     * and logged in. -DGeyserNetease.InitGravity=false turns it off.
     */
    private static final boolean INIT_GRAVITY =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.InitGravity", "true"));

    @Override
    public PacketSignal handle(SetLocalPlayerAsInitializedPacket packet) {
        boolean wasInitialized = session.getUpstream().isInitialized();
        PacketSignal signal = super.handle(packet);
        try {
            if (neteaseSession != null && INIT_GRAVITY && !wasInitialized && session.getUpstream().isInitialized()
                    && session.isLoggedIn() && session.getPlayerEntity() != null
                    && session.getPlayerEntity().geyserId() == packet.getRuntimeEntityId()) {
                NetEaseJsonPacket json = new NetEaseJsonPacket();
                json.setJson("{\"entityId\":" + session.getPlayerEntity().geyserId()
                    + ",\"eventName\":\"SET_ENTITY_GRAVITY\",\"gravity\":-0.08}");
                session.sendUpstreamPacket(json);
                NeteaseExtension.debug("[GeyserNetease] 已发送网易 SET_ENTITY_GRAVITY(-0.08)");
            }
        } catch (Throwable t) {
            NeteaseExtension.LOG.error("[GeyserNetease] 发送网易重力事件失败", t);
        }
        return signal;
    }

    @Override
    public PacketSignal handle(PlayerAuthInputPacket packet) {
        return defaultHandler(packet);
    }

    @Override
    public PacketSignal handle(ClientToServerHandshakePacket packet) {
        if (neteaseSession != null && neteaseSession.loginDeferred()) {
            neteaseSession.setLoginDeferred(false);
            PlayStatusPacket ps = new PlayStatusPacket();
            ps.setStatus(PlayStatusPacket.Status.LOGIN_SUCCESS);
            session.sendUpstreamPacket(ps);
            if (this.resourcePackLoadEvent == null) {
                this.resourcePackLoadEvent = new org.geysermc.geyser.event.type.SessionLoadResourcePacksEventImpl(session);
                this.geyser.eventBus().fireEventElseKick(this.resourcePackLoadEvent, session);
            }
            if (session.isClosed()) return PacketSignal.HANDLED;
            session.integratedPackActive(resourcePackLoadEvent.isIntegratedPackActive());
            session.sendUpstreamPacket(buildPacksInfo());
            return PacketSignal.HANDLED;
        }
        return super.handle(packet);
    }

    @Override
    public PacketSignal handle(ResourcePackClientResponsePacket packet) {
        if (neteaseSession == null) return super.handle(packet);
        if (session.getUpstream().isClosed() || session.isClosed()) return PacketSignal.HANDLED;
        if (finishedResourcePackSending) return PacketSignal.HANDLED;
        NeteaseExtension.LOG.info("[GeyserNetease] 客户端资源包回应: " + packet.getStatus() + " " + packet.getPackIds());

        if (PACK_FORCE && !forceStarted && !forcedPackIds.isEmpty()
                && packet.getStatus() != ResourcePackClientResponsePacket.Status.SEND_PACKS
                && nc.geyserext.netease.pack.PackCacheStore.ENABLED
                && nc.geyserext.netease.pack.PackCacheStore.hasAll(cachePlayerKey(), cacheKeys())) {
            forceStarted = true;
            trustedCache = true;
            NeteaseExtension.LOG.info("[GeyserNetease] PackTrustCache: " + session.getAuthData().name() + " 之前已完整下载过这些包，跳过推送，直接发资源包栈");
            sendPackStack();
            return PacketSignal.HANDLED;
        }
        if (PACK_FORCE && !forceStarted && !forcedPackIds.isEmpty()
                && packet.getStatus() != ResourcePackClientResponsePacket.Status.SEND_PACKS) {
            forceStarted = true;
            NeteaseExtension.LOG.info("[GeyserNetease] 改写为 SEND_PACKS，主动推送: " + forcedPackIds);
            packsToSend.addAll(forcedPackIds);
            sendPackDataInfo(packsToSend.pop());
            return PacketSignal.HANDLED;
        }

        switch (packet.getStatus()) {
            case COMPLETED -> {
                finishedResourcePackSending = true;
                if (forceStarted && !trustedCache) {
                    try { nc.geyserext.netease.pack.PackCacheStore.record(cachePlayerKey(), cacheKeys()); } catch (Throwable ignored) { }
                }
                if (geyser.config().java().authType() != AuthType.ONLINE) {
                    session.authenticate(session.getAuthData().name());
                } else if (!couldLoginUserByName(session.getAuthData().name())) {
                    session.connect();
                }
                neteaseSession.setAuthenticated(true);
            }
            case SEND_PACKS -> { if (!packet.getPackIds().isEmpty()) { forceStarted = true; packsToSend.addAll(packet.getPackIds()); sendPackDataInfo(packsToSend.pop()); } return PacketSignal.HANDLED; }
            case HAVE_ALL_PACKS -> sendPackStack();
            case REFUSED -> session.disconnect("disconnectionScreen.resourcePack");
            default -> session.disconnect("disconnectionScreen.resourcePack");
        }
        return PacketSignal.HANDLED;
    }

    @Override
    protected void onLastPackChunkSent() {
        if (neteaseSession == null || !forceStarted) return;
        long total = 0;
        try {
            for (var h : this.resourcePackLoadEvent.getPacks().values()) {
                var pt = patchedPack(h.uuid());
                total += pt != null ? pt.data().length : h.codec().size();
            }
        } catch (Throwable ignored) {}
        // the client may still be receiving/importing the packs (NetEase relays through its room servers);
        // a stack that arrives too early makes it fail with "资源包加载失败"
        long delayMs = Long.getLong("GeyserNetease.PackStackDelayMs", -1L);
        if (delayMs < 0 && !Boolean.parseBoolean(System.getProperty("GeyserNetease.PackStackWait", "false"))) {
            NeteaseExtension.LOG.info("[GeyserNetease] 资源包已全部发完（共 " + total + " 字节），PackStackWait=false，立即发资源包栈");
            sendPackStack();
            return;
        }
        if (delayMs < 0) {
            long kbps = Math.max(16L, Long.getLong("GeyserNetease.PackStackKBps", 256L));
            delayMs = 3000L + total / kbps; // bytes / (KB/s) ~= ms
            delayMs = Math.min(delayMs, Long.getLong("GeyserNetease.PackStackMaxMs", 45000L));
        }
        NeteaseExtension.LOG.info("[GeyserNetease] 资源包已全部发完（共 " + total + " 字节），" + (delayMs / 1000.0) + " 秒内客户端没回应就主动发资源包栈");
        session.scheduleInEventLoop(() -> {
            if (!stackSent && !session.isClosed()) {
                NeteaseExtension.LOG.info("[GeyserNetease] 客户端未回 HAVE_ALL_PACKS，主动发资源包栈");
                sendPackStack();
            }
        }, delayMs, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private synchronized void sendPackStack() {
        if (stackSent) return;
        stackSent = true;
        {
            {
                ResourcePackStackPacket sp = new ResourcePackStackPacket();
                sp.setExperimentsPreviouslyToggled(false); sp.setForcedToAccept(true);
                sp.setGameVersion(session.getClientData() != null ? session.getClientData().getGameVersion() : "1.21.40");
                for (var en : this.resourcePackLoadEvent.orderedPacks()) {
                    java.util.UUID id;
                    try { id = java.util.UUID.fromString(en.getPackId()); } catch (IllegalArgumentException ex) { sp.getResourcePacks().add(en); continue; }
                    if (nc.geyserext.netease.pack.NeteasePackAdapter.skipped(id)) continue;
                    String ver = patchedPacks.containsKey(id) ? nc.geyserext.netease.pack.NeteasePackAdapter.bumped(en.getPackVersion()) : en.getPackVersion();
                    sp.getResourcePacks().add(new ResourcePackStackPacket.Entry(en.getPackId(), ver, en.getSubPackName()));
                }
                NeteaseExtension.LOG.info("[GeyserNetease] 资源包栈: " + sp.getResourcePacks());
                session.sendUpstreamPacket(sp);
            }
        }
    }

    public PacketSignal handle(NetEaseJsonPacket p)  { return PacketSignal.HANDLED; }
    public PacketSignal handle(PyRpcPacket p)         { return PacketSignal.HANDLED; }
    public PacketSignal handle(StoreBuySuccessPacket p) { return PacketSignal.HANDLED; }
    public PacketSignal handle(ConfirmSkinPacket p)   { return PacketSignal.HANDLED; }

    public PacketSignal handle(InventoryTransactionPacket packet) {
        if (neteaseSession != null && packet.getTransactionType() == InventoryTransactionType.NORMAL
                && packet.getActions().size() == 2) {
            List<InventoryActionData> actions = packet.getActions();
            InventoryActionData action0 = actions.get(0);
            InventoryActionData action1 = actions.get(1);
            // source / toItem 都由客户端数据构造，畸形包可能为 null，先判空再取字段。
            InventorySource source0 = action0.getSource();
            InventorySource source1 = action1.getSource();
            if (source0 == null || source1 == null) return defaultHandler(packet);
            InventoryActionData worldAction = source0.getType() == InventorySource.Type.WORLD_INTERACTION ? action0 : action1;
            InventoryActionData containerAction = (worldAction == action0) ? action1 : action0;
            if (worldAction.getSource().getType() != InventorySource.Type.WORLD_INTERACTION
                    || containerAction.getSource().getType() != InventorySource.Type.CONTAINER)
                return defaultHandler(packet);

            if (worldAction.getToItem() == null) return defaultHandler(packet);
            boolean dropAll = worldAction.getToItem().getCount() > 1;
            var inventory = session.getPlayerInventory();
            if (inventory == null || inventory.getItemInHand() == null || inventory.getItemInHand().isEmpty())
                return PacketSignal.HANDLED;

            session.sendDownstreamGamePacket(new ServerboundPlayerActionPacket(
                dropAll ? PlayerAction.DROP_ITEM_STACK : PlayerAction.DROP_ITEM, Vector3i.ZERO, Direction.DOWN, 0));

            if (dropAll) inventory.setItemInHand(org.geysermc.geyser.inventory.GeyserItemStack.EMPTY);
            else inventory.getItemInHand().sub(1);

            return PacketSignal.HANDLED;
        }
        return defaultHandler(packet);
    }

    private static void startEncryptionHandshake(GeyserSession session, PublicKey clientKey) throws Exception {
        KeyPair serverKeyPair = EncryptionUtils.createKeyPair();
        byte[] token = EncryptionUtils.generateRandomToken();

        ServerToClientHandshakePacket handshake = new ServerToClientHandshakePacket();
        handshake.setJwt(EncryptionUtils.createHandshakeJwt(serverKeyPair, token));
        session.sendUpstreamPacketImmediately(handshake);

        SecretKey encryptionKey = EncryptionUtils.getSecretKey(serverKeyPair.getPrivate(), clientKey, token);
        session.getUpstream().getSession().enableEncryption(encryptionKey);
    }

    private Integer getRakVersion() {
        try { return session.getUpstream().getSession().getPeer().getChannel().config().getOption(RakChannelOption.RAK_PROTOCOL_VERSION); }
        catch (Exception e) { return null; }
    }
    private boolean couldLoginUserByName(String name) {
        if (geyser.config().savedUserLogins().contains(name)) {
            String chain = geyser.authChainFor(name);
            if (chain != null) { session.authenticateWithAuthChain(chain); return true; }
        }
        return false;
    }

    public NeteaseSession neteaseSession() { return neteaseSession; }

    // ==================== Java 侧嗅探（诊断用，-DGeyserNetease.Sniff=true 开启）====================
    private static final boolean SNIFF_ENABLED =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.Sniff", "false"));
    private static volatile java.io.PrintWriter SNIFF_OUT;
    private static final java.util.concurrent.atomic.AtomicInteger SNIFF_TRIES =
        new java.util.concurrent.atomic.AtomicInteger();
    private static final java.util.concurrent.atomic.AtomicInteger SNIFF_CONSOLE =
        new java.util.concurrent.atomic.AtomicInteger();

    /** 反射取值，成员不存在/抛错都只返回标记，绝不影响主流程。 */
    private static String refl(Object target, String method) {
        try { return String.valueOf(target.getClass().getMethod(method).invoke(target)); }
        catch (Throwable e) { return "<" + e.getClass().getSimpleName() + ">"; }
    }

    private void startJavaSniffer() {
        if (!SNIFF_ENABLED) return;
        NeteaseExtension.LOG.info("[GeyserNetease][JSniff] 诊断: forwardHostname=" + refl(geyser.config().java(), "forwardHostname")
            + " joinAddress=" + refl(session, "joinAddress")
            + " remoteServer=" + refl(session, "remoteServer")
            + " clientData.ServerAddress=" + refl(session.getClientData(), "getServerAddress")
            + " 强制地址=" + FORCED_SERVER_ADDRESS);
        session.scheduleInEventLoop(this::attachJavaSniffer, 20, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private void attachJavaSniffer() {
        if (!SNIFF_ENABLED) return;
        try {
            if (session.getDownstream() == null || session.getDownstream().getSession() == null) {
                if (SNIFF_TRIES.incrementAndGet() < 300) {
                    session.scheduleInEventLoop(this::attachJavaSniffer, 20, java.util.concurrent.TimeUnit.MILLISECONDS);
                } else {
                    NeteaseExtension.LOG.info("[GeyserNetease][JSniff] downstream 始终未创建，放弃");
                }
                return;
            }
            try {
                java.io.File ff = new java.io.File("geyser-netease-java.log");
                SNIFF_OUT = new java.io.PrintWriter(new java.io.FileWriter(ff, true), true);
                sniff("===== 嗅探启动 path=" + ff.getAbsolutePath(), null);
            } catch (Throwable ignored) {}

            var javaSession = session.getDownstream().getSession();
            sniff("downstream=" + javaSession.getClass().getName()
                + " forwardHostname=" + refl(geyser.config().java(), "forwardHostname")
                + " joinAddress=" + refl(session, "joinAddress")
                + " clientData.ServerAddress=" + refl(session.getClientData(), "getServerAddress"), null);

            javaSession.addListener(new org.geysermc.mcprotocollib.network.event.session.SessionAdapter() {
                @Override
                public void connected(org.geysermc.mcprotocollib.network.event.session.ConnectedEvent event) {
                    sniff("== Java 通道建立 ==", null);
                }

                @Override
                public void packetSending(org.geysermc.mcprotocollib.network.event.session.PacketSendingEvent event) {
                    Object p = event.getPacket();
                    String n = p.getClass().getSimpleName();
                    boolean key = n.contains("Intention") || n.contains("Hello") || n.contains("LoginSuccess")
                        || n.contains("Disconnect") || n.contains("Finished") || n.contains("Compression")
                        || n.contains("Acknowledged") || n.contains("CustomQuery");
                    sniff("出-> " + n + (key ? " " + p : ""), null);
                }

                @Override
                public void packetReceived(org.geysermc.mcprotocollib.network.Session s,
                                           org.geysermc.mcprotocollib.network.packet.Packet p) {
                    sniff("入<- " + p.getClass().getSimpleName() + " " + p, null);
                }

                @Override
                public void packetError(org.geysermc.mcprotocollib.network.event.session.PacketErrorEvent event) {
                    sniff("!! 包错误: " + event.getCause() + " packet=" + event.getPacketClass(), null);
                }

                @Override
                public void disconnecting(org.geysermc.mcprotocollib.network.event.session.DisconnectingEvent event) {
                    sniff("== 正在断开: reason=" + event.getReason() + " cause=" + event.getCause(), null);
                }

                @Override
                public void disconnected(org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent event) {
                    sniff("== 已断开: reason=" + event.getReason() + " cause=" + event.getCause(), null);
                }
            });
            sniff("已挂载 Java 会话监听器（监听器数=" + javaSession.getListeners().size() + "）", null);
        } catch (Throwable e) {
            NeteaseExtension.LOG.error("[GeyserNetease][JSniff] 嗅探器挂载失败", e);
        }
    }

    private static void sniff(String tag, byte[] raw) {
        String line = "[" + java.time.LocalTime.now().withNano(0) + "] " + tag;
        java.io.PrintWriter out = SNIFF_OUT;
        if (out != null) out.println(line);
        if (SNIFF_CONSOLE.incrementAndGet() <= 150) {
            NeteaseExtension.LOG.info("[GeyserNetease][JSniff] " + line);
        }
    }

    private static BedrockClientData buildFakeClientData(String name) {
        return GeyserImpl.GSON.fromJson(
            "{\"GameVersion\":\"1.21.40\",\"LanguageCode\":\"en_us\",\"DeviceOS\":1," +
            "\"DeviceModel\":\"NetEase\",\"ThirdPartyName\":\"" + name + "\"," +
            "\"SkinId\":\"\",\"SkinData\":\"\",\"SkinImageWidth\":64,\"SkinImageHeight\":64," +
            "\"CapeId\":\"\",\"CapeData\":\"\",\"CapeImageWidth\":64,\"CapeImageHeight\":32," +
            "\"SkinGeometryData\":\"\",\"SkinResourcePatch\":\"\"," +
            "\"SkinGeometryDataEngineVersion\":\"\",\"PlayFabId\":\"\"," +
            "\"PersonaSkin\":false,\"PremiumSkin\":false,\"IsEditorMode\":false," +
            "\"SkinColor\":\"#0\",\"ArmSize\":\"wide\",\"PersonaPieces\":[],\"PieceTintColors\":[]}",
            BedrockClientData.class);
    }

    /**
     * Java 版用户名只允许 [A-Za-z0-9_] 且最长 16 位。网易昵称常含中文，直接转发会被
     * Velocity/Paper 或名字过滤插件拒绝。合法则原样保留，否则换成 前缀+网易uid。
     * 前缀用 -DGeyserNetease.NamePrefix=xxx 改（默认 NE_）；
     * 默认 keep：保留网易昵称原样（服务器已允许中文名）。=auto 只给不合法昵称改成 前缀+uid，=uid 则所有网易玩家都用 前缀+uid。
     */
    static String toJavaSafeName(String name, long uid) {
        String mode = System.getProperty("GeyserNetease.NameMode", "keep").trim().toLowerCase();
        if (mode.equals("keep")) return name;
        boolean valid = name != null && name.matches("[A-Za-z0-9_]{3,16}");
        if (valid && !mode.equals("uid")) return name;
        String prefix = System.getProperty("GeyserNetease.NamePrefix", "NE_").replaceAll("[^A-Za-z0-9_]", "");
        String n = prefix + Long.toString(Math.abs(uid));
        if (n.length() > 16) n = n.substring(0, 16);
        return n;
    }


    private static UUID toStableUUID(String rawIdentity, long neteaseUid) {
        if (rawIdentity != null && !rawIdentity.isEmpty()) {
            String hex = rawIdentity.replace("-", "");
            if (hex.length() == 32) {
                try {
                    return UUID.fromString(
                        hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-"
                        + hex.substring(16, 20) + "-" + hex.substring(20));
                } catch (IllegalArgumentException ignored) {}
            }
        }
        String seed = "netease:player:" + neteaseUid;
        return UUID.nameUUIDFromBytes(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
