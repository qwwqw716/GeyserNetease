/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.session;

import nc.geyserext.netease.NeteaseExtension;
import nc.geyserext.netease.util.BlockHashUtils;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.protocol.bedrock.BedrockServerSession;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.skin.SerializedSkin;
import org.cloudburstmc.protocol.bedrock.packet.*;
import org.geysermc.geyser.registry.type.BlockMappings;
import org.geysermc.geyser.registry.type.GeyserBedrockBlock;
import org.geysermc.geyser.session.UpstreamSession;
import sun.misc.Unsafe;
import java.lang.reflect.Field;
import java.util.*;

public class SpoofedUpstream extends UpstreamSession {

    /** Geyser 扩展命令的根命令名；网易客户端会把命令补全渲染成 "geyser:xxx" 提示，需要从下发的命令表里剔除。 */
    private static final String GEYSER_COMMAND_ROOT = "geyser";

    /**
     * Geyser 用 TIP 类型的 TextPacket 向客户端"隐藏"地传 JSON UI 数据（<code>GeyserSession#sendJsonUIData</code>
     * 拼出 "geyseropt:cooldown:non"），依赖 Geyser 集成资源包里改过的 hud_screen.json 把它解析成冷却指示器。
     * 网易客户端不加载 / 不认这套 JSON UI 补丁，会把这串文本直接显示在屏幕上，因此在下发前丢弃。
     */
    private static final String GEYSER_UI_TEXT_PREFIX = "geyseropt:";

    private final UpstreamSession real;
    private final int[] rtToHash;
    private final boolean[] hValid;
    private final boolean hashing;
    private final long neteaseUid;
    /** The Geyser protocol version whose registries this NetEase session uses (see NetEaseUpstreamHandler#spoofedProtocolVersion). */
    private final int spoofedProtocol;
    /**
     * Resolves hashed block network IDs. Geyser's startGame() installs the (index-based) BlockMappings into the
     * codec helper right before StartGame; with hashed IDs the codec then rejects blocks as "not registered".
     * Re-installed when StartGame goes out (idea from Celraw/GeyserNetease geyser-2.12-compat).
     */
    private final org.cloudburstmc.protocol.common.DefinitionRegistry<BlockDefinition> hashAwareBlocks;
    private boolean skinConfirmed;
    /** 物品 ID 映射（26.40 -> 1.21.130），仅 protocol 898 会话使用；null 表示不做物品改号。 */
    private volatile nc.geyserext.netease.item.NeteaseItemRemap itemRemap;
    /** 已经警告过的“当前 codec 不认识的包类型”，避免同类包把日志刷爆。 */
    private final Set<Class<?>> unknownPacketWarned = new HashSet<>();

    /**
     * 玩家列表去重：HyperZoneLogin 之类的登录插件会在登录后改掉 Java UUID，服务器再用新 UUID 发本人的
     * PlayerInfo，Geyser 认不出是自己，就多加一个同名条目（列表里出现两个自己）。这里记住本人在 Bedrock
     * 玩家列表里的 UUID 和名字，丢掉“同名但 UUID 不同”的条目。-DGeyserNetease.DedupSelfTab=false 关闭。
     */
    private static final boolean DEDUP_SELF_TAB =
        !"false".equalsIgnoreCase(System.getProperty("GeyserNetease.DedupSelfTab", "true"));
    private volatile UUID selfTabUuid;
    private final Set<String> selfNames = new HashSet<>();
    private boolean dedupLogged;

    public SpoofedUpstream(UpstreamSession real, BedrockServerSession s,
            int[] rt, boolean[] hv, boolean hashing, long neteaseUid, int spoofedProtocol,
            org.cloudburstmc.protocol.common.DefinitionRegistry<BlockDefinition> hashAwareBlocks) {
        super(s);
        this.real = real;
        this.rtToHash = rt;
        this.hValid = hv;
        this.hashing = hashing;
        this.neteaseUid = neteaseUid;
        this.spoofedProtocol = spoofedProtocol;
        this.hashAwareBlocks = hashAwareBlocks;
    }

    /**
     * Geyser uses this both for feature gates and for {@code Registries.X.forVersion(...)} lookups, which throw
     * for the real NetEase protocol (older than any Geyser 2.12 palette). The wire codec is still the
     * NetEase one ({@link #getSession()}{@code .getCodec()}); packets it cannot encode are skipped below.
     */
    @Override public int getProtocolVersion() { return spoofedProtocol; }
    @Override public void disconnect(String r) { real.disconnect(r); }
    @Override public BedrockServerSession getSession() { return real.getSession(); }
    @Override public boolean isClosed() { return real.isClosed(); }
    @Override public void sendPacket(BedrockPacket p) {
        if (skipUnknownPacket(p)) return;
        if (dropGeyserUiText(p)) return;
        if (dedupSelfTab(p)) return;
        if (dropByType(p)) return;
        if (filterUnlockedRecipes(p)) return;
        stripGeyserCommands(p);
        record(p);
        BedrockPacket out = rewrite(p);
        noteCraftingData(out);
        real.sendPacket(out);
        hook(p, false);
    }
    @Override public void sendPacketImmediately(BedrockPacket p) {
        if (skipUnknownPacket(p)) return;
        if (dropGeyserUiText(p)) return;
        if (dedupSelfTab(p)) return;
        if (dropByType(p)) return;
        if (filterUnlockedRecipes(p)) return;
        stripGeyserCommands(p);
        record(p);
        BedrockPacket out = rewrite(p);
        noteCraftingData(out);
        real.sendPacketImmediately(out);
        hook(p, true);
    }

    /**
     * 双保险：正常情况下 {@link #getProtocolVersion()} 直接取真实 codec 版本，Geyser 不会发当前
     * codec 里没有的包。但若将来 Geyser 换版本、或某个包没在网易 codec 中注册，
     * 编码阶段会抛 {@code NullPointerException: getPacketDefinition(...) is null} 并直接踢掉玩家
     * （表现为 “Exception caught in session of ...”，随后与 Java 服断开）。
     * 这类包不能硬发，只能跳过并记一条日志，保证玩家还能继续游玩。
     */
    private boolean skipUnknownPacket(BedrockPacket p) {
        BedrockServerSession s = real.getSession();
        if (s == null) return false;
        var codec = s.getCodec();
        if (codec == null || codec.getPacketDefinition(p.getClass()) != null) return false;
        if (unknownPacketWarned.add(p.getClass())) {
            NeteaseExtension.LOG.warning("[netease] 当前 codec(v" + codec.getProtocolVersion()
                + ") 未注册包 " + p.getClass().getSimpleName()
                + "，已跳过（Geyser 版本与本扩展的 bedrock-codec 版本可能不一致）");
        }
        return true;
    }

    /**
     * 网易客户端不使用标准 Bedrock 的命令补全表：<code>AvailableCommandsPacket</code> 里由
     * Geyser 扩展导出的 <code>geyser</code> 根命令（help/list/quickactions 等）会在玩家点击屏幕时
     * 以 "geyser:xxx" 的形式弹在聊天栏下方。这里在下发前把该根命令剔除，Java 服务器的原生命令保持不变。
     */
    private static void stripGeyserCommands(BedrockPacket p) {
        if (p instanceof AvailableCommandsPacket available) {
            available.getCommands().removeIf(command -> GEYSER_COMMAND_ROOT.equals(command.getName()));
        }
    }

    /**
     * 丢弃 Geyser 用来驱动 JSON UI 的 TIP 文本（如 <code>geyseropt:cooldown:non</code>）。
     * 网易客户端会把这些文本原样渲染出来（表现为屏幕下方出现 "geyser:cooldown:non" 之类的提示）。
     */
    private static boolean dropGeyserUiText(BedrockPacket p) {
        if (!(p instanceof TextPacket text)) return false;
        if (text.getType() != TextPacket.Type.TIP) return false;
        CharSequence message = text.getMessage();
        if (message == null || !message.toString().startsWith(GEYSER_UI_TEXT_PREFIX)) return false;
        return true;
    }

    public void setSelf(UUID tabUuid, String name) {
        this.selfTabUuid = tabUuid;
        if (name != null && !name.isEmpty()) synchronized (selfNames) { selfNames.add(name.toLowerCase(Locale.ROOT)); }
    }

    /** @return true 表示整个包都被去重掉了，不再发送。 */
    private boolean dedupSelfTab(BedrockPacket p) {
        if (!DEDUP_SELF_TAB || !(p instanceof PlayerListPacket pl) || pl.getAction() != PlayerListPacket.Action.ADD) return false;
        UUID self = selfTabUuid;
        if (self == null) return false;
        try {
            List<PlayerListPacket.Entry> entries = pl.getEntries();
            synchronized (selfNames) {
                for (PlayerListPacket.Entry e : entries) {
                    if (self.equals(e.getUuid()) && e.getName() != null && !e.getName().isEmpty()) {
                        selfNames.add(e.getName().toLowerCase(Locale.ROOT));
                    }
                }
                List<PlayerListPacket.Entry> dup = new ArrayList<>();
                for (PlayerListPacket.Entry e : entries) {
                    if (e.getUuid() != null && !self.equals(e.getUuid()) && e.getName() != null
                            && selfNames.contains(e.getName().toLowerCase(Locale.ROOT))) {
                        dup.add(e);
                    }
                }
                if (dup.isEmpty()) return false;
                if (!dedupLogged) {
                    dedupLogged = true;
                    NeteaseExtension.LOG.info("[netease] 玩家列表去重：丢掉与本人同名的条目 " + dup.get(0).getName()
                        + "（UUID " + dup.get(0).getUuid() + "，本人 " + self + "）");
                }
                if (dup.size() == entries.size()) return true;
                entries.removeAll(dup);
                return false;
            }
        } catch (Throwable t) {
            // 列表不可改等情况：原样发送，绝不吞包
            return false;
        }
    }

    public void setItemRemap(nc.geyserext.netease.item.NeteaseItemRemap remap) { this.itemRemap = remap; }

    private BedrockPacket rewrite(BedrockPacket p) {
        nc.geyserext.netease.item.NeteaseItemRemap remap = this.itemRemap;
        if (remap != null) rewriteItems(p, remap);
        if (!hashing) return p;
        if (p instanceof UpdateBlockPacket ub) ub.setDefinition(wrapDef(ub.getDefinition()));
        else if (p instanceof StartGamePacket sg) {
            rewriteStartGame(sg);
            if (hashAwareBlocks != null) {
                try { real.getCodecHelper().setBlockDefinitions(hashAwareBlocks); }
                catch (Throwable t) { NeteaseExtension.LOG.error("[netease] installing hash-aware block registry failed: " + t); }
            }
        }
        return p;
    }

    /**
     * Packet-level part of the item ID remap. ItemData / recipe descriptors are translated by the codec helper
     * ({@code BedrockCodecHelper_v898_NetEase}); here we only replace the item registry, drop creative entries
     * and recipes that use items the 1.21.130 client does not have, and renumber the raw int IDs of potion and
     * container mixes. Geyser builds a fresh packet (and list) per session, so editing them in place is safe.
     */
    private void rewriteItems(BedrockPacket p, nc.geyserext.netease.item.NeteaseItemRemap remap) {
        if (p instanceof ItemComponentPacket icp) {
            int before = icp.getItems().size();
            icp.getItems().clear();
            icp.getItems().addAll(remap.clientRegistry());
            NeteaseExtension.debug("[netease] ItemComponent: Geyser " + before + " 个物品定义 -> 网易 " + icp.getItems().size() + " 个");
        } else if (p instanceof CreativeContentPacket ccp) {
            int before = ccp.getContents().size();
            ccp.getContents().removeIf(c -> c.getItem() != null && remap.isMissing(c.getItem().getDefinition()));
            if (before != ccp.getContents().size()) {
                NeteaseExtension.debug("[netease] CreativeContent: 去掉 " + (before - ccp.getContents().size()) + " 个 1.21.130 没有的物品");
            }
        } else if (p instanceof CraftingDataPacket cdp) {
            int before = cdp.getCraftingData().size();
            cdp.getCraftingData().removeIf(r -> recipeUsesMissing(r, remap));
            java.util.List<org.cloudburstmc.protocol.bedrock.data.inventory.crafting.PotionMixData> mixes = new ArrayList<>();
            for (var m : cdp.getPotionMixData()) {
                int in = remap.toClientId(m.getInputId()), re = remap.toClientId(m.getReagentId()), out = remap.toClientId(m.getOutputId());
                if (in < 0 || re < 0 || out < 0) continue;
                mixes.add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.PotionMixData(
                    in, m.getInputMeta(), re, m.getReagentMeta(), out, m.getOutputMeta()));
            }
            cdp.getPotionMixData().clear();
            cdp.getPotionMixData().addAll(mixes);
            java.util.List<org.cloudburstmc.protocol.bedrock.data.inventory.crafting.ContainerMixData> cmixes = new ArrayList<>();
            for (var m : cdp.getContainerMixData()) {
                int in = remap.toClientId(m.getInputId()), re = remap.toClientId(m.getReagentId()), out = remap.toClientId(m.getOutputId());
                if (in < 0 || re < 0 || out < 0) continue;
                cmixes.add(new org.cloudburstmc.protocol.bedrock.data.inventory.crafting.ContainerMixData(in, re, out));
            }
            cdp.getContainerMixData().clear();
            cdp.getContainerMixData().addAll(cmixes);
            if (before != cdp.getCraftingData().size()) {
                NeteaseExtension.debug("[netease] CraftingData: 去掉 " + (before - cdp.getCraftingData().size()) + " 个用到 1.21.130 没有物品的配方");
            }
        }
    }

    private static boolean recipeUsesMissing(org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.RecipeData r,
                                             nc.geyserext.netease.item.NeteaseItemRemap remap) {
        if (r instanceof org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.CraftingRecipeData c) {
            if (c.getIngredients() != null) for (var d : c.getIngredients()) if (descriptorMissing(d, remap)) return true;
            if (c.getResults() != null) for (var i : c.getResults()) if (i != null && remap.isMissing(i.getDefinition())) return true;
        } else if (r instanceof org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.SmithingTransformRecipeData s) {
            return descriptorMissing(s.getTemplate(), remap) || descriptorMissing(s.getBase(), remap)
                || descriptorMissing(s.getAddition(), remap) || (s.getResult() != null && remap.isMissing(s.getResult().getDefinition()));
        } else if (r instanceof org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.SmithingTrimRecipeData t) {
            return descriptorMissing(t.getTemplate(), remap) || descriptorMissing(t.getBase(), remap) || descriptorMissing(t.getAddition(), remap);
        }
        return false;
    }

    private static boolean descriptorMissing(org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.ItemDescriptorWithCount d,
                                             nc.geyserext.netease.item.NeteaseItemRemap remap) {
        return d != null && d.getDescriptor() instanceof org.cloudburstmc.protocol.bedrock.data.inventory.descriptor.DefaultDescriptor dd
            && remap.isMissing(dd.getItemId());
    }

    private void hook(BedrockPacket p, boolean immediate) {
        if (!hashing) return;
        // 注意：这里刻意不再在 StartGame 时发“空占位”ConfirmSkin。
        // ConfirmSkinSerializer 会对 uuid / skinBytes / geoStr 做 checkNotNull，
        // 早期实现只填了 valid + uidStr，编码阶段必然抛异常，导致网易客户端等不到确认。
        // 本地玩家皮肤由随后的 PlayerSkinPacket 分支补发。
        if (p instanceof StartGamePacket) {
            skinConfirmed = true;
        } else if (p instanceof PlayerSkinPacket ps && ps.getSkin() != null) {
            sendSkinCsp(ps.getUuid(), ps.getSkin(), immediate);
        } else if (p instanceof PlayerListPacket pl && pl.getAction() == PlayerListPacket.Action.ADD) {
            for (PlayerListPacket.Entry entry : pl.getEntries()) {
                if (entry.getSkin() != null) {
                    sendSkinCsp(entry.getUuid(), entry.getSkin(), immediate);
                }
            }
        }
    }

    private void sendSkinCsp(UUID uuid, SerializedSkin skin, boolean immediate) {
        if (uuid == null) return;

        byte[] image = null;
        String geo = null;
        try {
            if (skin.getSkinData() != null) {
                image = skin.getSkinData().getImage();
            }
            geo = skin.getGeometryData();
        } catch (Throwable ignored) {
            // 老版本 / 异常皮肤数据，按“无皮肤图”处理
        }

        ConfirmSkinPacket csp = new ConfirmSkinPacket();
        ConfirmSkinPacket.SkinEntry e = new ConfirmSkinPacket.SkinEntry();
        e.setUuid(uuid);
        e.setUidStr(String.valueOf(Math.abs(uuid.toString().replace("-", "").hashCode())));

        if (image != null && image.length > 0) {
            e.setValid(true);
            e.setSkinBytes(image);
            e.setGeoStr(geo != null ? geo : "");
        } else {
            // Persona / 4D 皮肤没有 64x64 皮肤图。ConfirmSkinSerializer 对 null 字段会抛异常
            // （writeByteArray / writeString 内部 checkNotNull），必须显式发 valid=false 的空条目，
            // 让对端回退到默认皮肤，而不是一直等待一个永远发不出去的确认包。
            e.setValid(false);
            e.setSkinBytes(new byte[0]);
            e.setGeoStr("");
        }

        csp.getEntries().add(e);
        if (immediate) real.sendPacketImmediately(csp); else real.sendPacket(csp);
    }

    private void rewriteStartGame(StartGamePacket sg) {
        sg.setBlockNetworkIdsHashed(true);
        sg.setBlockRegistryChecksum(0L);
        List<NbtMap> pal = sg.getBlockPalette();
        if (pal == null || pal.isEmpty()) return;
        TreeMap<Integer, NbtMap> sorted = new TreeMap<>();
        int idx = 0;
        for (NbtMap e : pal) {
            if (idx < hValid.length && hValid[idx]) sorted.put(rtToHash[idx], e);
            else if (idx < rtToHash.length) sorted.put(idx, e);
            idx++;
        }
        pal.clear();
        sorted.values().forEach(pal::add);
    }

    /**
     * r17: keep the last outgoing packets (consecutive packets of one type folded into one line) and print them
     * when the client drops, to find what the NetEase client crashed on. -DGeyserNetease.DumpOnDisconnect=N
     * (lines kept, default 60, 0 = off).
     */
    private static final int DUMP_LINES = Integer.getInteger("GeyserNetease.DumpOnDisconnect", 60);
    private final ArrayDeque<String[]> recent = new ArrayDeque<>();
    private int recentRepeat;

    private static String detail(BedrockPacket p) {
        try {
            if (p instanceof AddItemEntityPacket a) return "#" + a.getRuntimeEntityId() + " " + (a.getItemInHand() == null || a.getItemInHand().getDefinition() == null ? "?" : a.getItemInHand().getDefinition().getIdentifier());
            if (p instanceof AddEntityPacket a) return "#" + a.getRuntimeEntityId() + " " + a.getIdentifier();
            if (p instanceof RemoveEntityPacket r) return "#" + r.getUniqueEntityId();
            if (p instanceof TakeItemEntityPacket t) return "item#" + t.getItemRuntimeEntityId();
            if (p instanceof SetEntityDataPacket d) return "#" + d.getRuntimeEntityId() + " " + d.getMetadata().keySet();
            if (p instanceof InventorySlotPacket i) return "c" + i.getContainerId() + " s" + i.getSlot() + " " + (i.getItem() == null || i.getItem().getDefinition() == null ? "?" : i.getItem().getDefinition().getIdentifier() + "x" + i.getItem().getCount());
            if (p instanceof LevelEventPacket l) return String.valueOf(l.getType()) + " " + l.getData();
            if (p instanceof LevelSoundEventPacket l) return l.getSound() + " " + l.getExtraData();
            if (p instanceof EntityEventPacket e) return "#" + e.getRuntimeEntityId() + " " + e.getType();
            if (p instanceof UpdateBlockPacket u) return u.getBlockPosition() + " " + (u.getDefinition() == null ? "?" : u.getDefinition().getRuntimeId());
            if (p instanceof TextPacket t) return String.valueOf(t.getType());
        } catch (Throwable ignored) { }
        return "";
    }

    /**
     * r25: the gateway only notices a crashed NetEase client ~10 s later, so "the last N packets before disconnect"
     * misses the crash. Keep ~40 s of outgoing packets with timestamps, remember when the client last sent us
     * anything, and on disconnect print what we sent in the 3 s before the client went silent.
     */
    private static final long KEEP_MS = 40_000L;
    private static final int KEEP_MAX = 6000;
    private volatile long lastInbound;
    private static final Set<String> MOVE_NOISE = Set.of("MoveEntityDeltaPacket", "SetEntityMotionPacket", "MoveEntityAbsolutePacket");

    public void noteInbound() { lastInbound = System.currentTimeMillis(); }

    private synchronized void record(BedrockPacket p) {
        if (DUMP_LINES <= 0) return;
        long now = System.currentTimeMillis();
        String name = p.getClass().getSimpleName();
        String d = detail(p);
        String[] last = recent.peekLast();
        if (last != null && last[1].equals(name) && d.isEmpty() && last[2].isEmpty() && now - Long.parseLong(last[4]) < 100) {
            last[3] = String.valueOf(Integer.parseInt(last[3]) + 1);
            last[4] = String.valueOf(now);
            return;
        }
        recent.addLast(new String[]{String.valueOf(now), name, d, "1", String.valueOf(now)});
        while (recent.size() > KEEP_MAX || (!recent.isEmpty() && now - Long.parseLong(recent.peekFirst()[0]) > KEEP_MS)) recent.removeFirst();
    }

    public synchronized void dumpRecent(CharSequence reason) {
        if (DUMP_LINES <= 0 || recent.isEmpty()) return;
        long end = System.currentTimeMillis();
        long li = lastInbound;
        java.util.List<String[]> sel = new java.util.ArrayList<>();
        String head;
        if (li > 0 && end - li > 2000) {
            long from = li - 3000, to = li + 1000;
            int moves = 0;
            for (String[] r : recent) {
                long t = Long.parseLong(r[0]);
                if (t < from || t > to) continue;
                if (r[2].isEmpty() && MOVE_NOISE.contains(r[1])) { moves += Integer.parseInt(r[3]); continue; }
                sel.add(r);
            }
            // r28: keep the lines closest to the moment the client went silent (the old cap cut the start)
            if (sel.size() > 400) {
                sel.sort(java.util.Comparator.comparingLong(r -> Math.abs(Long.parseLong(r[0]) - li)));
                sel = new java.util.ArrayList<>(sel.subList(0, 400));
                sel.sort(java.util.Comparator.comparingLong(r -> Long.parseLong(r[0])));
            }
            head = "[GeyserNetease] 客户端断开（" + reason + "）。客户端在断开前 " + (end - li) + "ms 就不再发包（推断此时已崩溃），以下是那之前 3 秒到之后 1 秒发出的包（毫秒为相对客户端最后一次发包的时间；省略了 " + moves + " 个实体移动包）：";
            StringBuilder sb = new StringBuilder(head);
            for (String[] r : sel) appendLine(sb, Long.parseLong(r[0]) - li, r);
            NeteaseExtension.LOG.info(sb.toString());
        } else {
            for (String[] r : recent) sel.add(r);
            while (sel.size() > DUMP_LINES) sel.remove(0);
            StringBuilder sb = new StringBuilder("[GeyserNetease] 客户端断开（" + reason + "），断开前最后发出的包（毫秒为相对断开的时间）：");
            for (String[] r : sel) appendLine(sb, Long.parseLong(r[0]) - end, r);
            NeteaseExtension.LOG.info(sb.toString());
        }
        recent.clear();
    }

    private static void appendLine(StringBuilder sb, long rel, String[] r) {
        sb.append("\n  ").append(rel >= 0 ? "+" : "").append(rel).append("ms ").append(r[1]);
        if (!r[2].isEmpty()) sb.append(' ').append(r[2]);
        if (!"1".equals(r[3])) sb.append(" x").append(r[3]);
    }

    /**
     * r22: suppress chosen outgoing packet types for NetEase clients, to bisect client crashes by type.
     * -DGeyserNetease.DropTypes=LevelSoundEventPacket,LevelEventPacket (simple class names, comma separated;
     * empty = off). Each suppressed type is logged once.
     */
    private static final Set<String> DROP_TYPES = parseDropTypes(System.getProperty("GeyserNetease.DropTypes", ""));
    private static final Set<String> DROP_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static Set<String> parseDropTypes(String v) {
        Set<String> out = new java.util.HashSet<>();
        for (String t : v.split(",")) { t = t.trim(); if (!t.isEmpty()) out.add(t); }
        if (!out.isEmpty()) NeteaseExtension.LOG.info("[GeyserNetease] DropTypes 已启用，网易客户端将收不到这些包：" + out);
        return java.util.Collections.unmodifiableSet(out);
    }

    private static boolean dropByType(BedrockPacket p) {
        if (DROP_TYPES.isEmpty()) return false;
        String n = p.getClass().getSimpleName();
        if (!DROP_TYPES.contains(n)) return false;
        if (DROP_LOGGED.add(n)) NeteaseExtension.LOG.info("[GeyserNetease] DropTypes 屏蔽了 " + n + "（仅首次记录）");
        return true;
    }

    /**
     * r26: we strip recipes that use items the 1.21.130 client lacks from CraftingDataPacket, but Geyser still
     * names them in UnlockedRecipesPacket (sent e.g. when picking up an item). The client looks each name up with
     * map::at, and an unknown one aborts it with std::out_of_range ("map::at: key not found") on the main thread.
     * Keep the set of recipe ids the client really received and drop the others from UnlockedRecipesPacket.
     */
    private final Set<String> sentRecipeIds = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile boolean sawCraftingData;
    private static final boolean FILTER_UNLOCKED = !"false".equalsIgnoreCase(System.getProperty("GeyserNetease.FilterUnlockedRecipes", "true"));
    private static final Set<String> UNLOCK_LOGGED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private void noteCraftingData(BedrockPacket p) {
        if (!(p instanceof CraftingDataPacket cdp)) return;
        if (cdp.isCleanRecipes()) sentRecipeIds.clear();
        for (var r : cdp.getCraftingData()) {
            if (r instanceof org.cloudburstmc.protocol.bedrock.data.inventory.crafting.recipe.IdentifiableRecipeData id && id.getId() != null) {
                sentRecipeIds.add(id.getId());
            }
        }
        sawCraftingData = true;
    }

    private boolean filterUnlockedRecipes(BedrockPacket p) {
        if (!FILTER_UNLOCKED || !sawCraftingData) return false;
        if (!(p instanceof org.cloudburstmc.protocol.bedrock.packet.UnlockedRecipesPacket u)) return false;
        java.util.List<String> bad = new ArrayList<>();
        u.getUnlockedRecipes().removeIf(n -> { if (sentRecipeIds.contains(n)) return false; bad.add(n); return true; });
        if (!bad.isEmpty()) {
            java.util.List<String> fresh = new ArrayList<>();
            for (String b : bad) if (UNLOCK_LOGGED.add(b)) fresh.add(b);
            if (!fresh.isEmpty()) {
                NeteaseExtension.LOG.info("[GeyserNetease] UnlockedRecipes 去掉 " + fresh.size() + " 个客户端没有的配方（防 map::at 崩溃）："
                    + (fresh.size() > 20 ? fresh.subList(0, 20) + " ..." : fresh));
            }
        }
        return u.getUnlockedRecipes().isEmpty();
    }

    private BlockDefinition wrapDef(BlockDefinition def) {
        if (def == null) return null;
        int id = def.getRuntimeId();
        if (id >= 0 && id < hValid.length && hValid[id]) {
            int h = rtToHash[id];
            return new BlockDefinition() { public int getRuntimeId() { return h; } };
        }
        return def;
    }

    private static final Unsafe U;
    static {
        try {
            Field f = Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            U = (Unsafe) f.get(null);
        } catch (Throwable e) { throw new ExceptionInInitializerError(e); }
    }

    public static boolean patchAll(BlockMappings orig) throws Throwable {
        boolean ok = patchOne(orig, "javaToBedrockBlocks");
        ok |= patchOne(orig, "bedrockRuntimeMap");
        ok |= patchOne(orig, "javaToVanillaBedrockBlocks");
        patchSingletonBlockDef(orig, "bedrockAir");
        patchSingletonBlockDef(orig, "bedrockWater");
        patchSingletonBlockDef(orig, "bedrockMovingBlock");
        return ok;
    }

    private static void patchSingletonBlockDef(BlockMappings orig, String fieldName) {
        try {
            Field f = BlockMappings.class.getDeclaredField(fieldName);
            long offset = U.objectFieldOffset(f);
            Object old = U.getObject(orig, offset);
            if (old instanceof GeyserBedrockBlock gb && gb.getState() != null) {
                U.putObject(orig, offset, new GeyserBedrockBlock(BlockHashUtils.fnv1a32Nbt(gb.getState()), gb.getState()));
            }
        } catch (Throwable ignored) {}
    }

    private static boolean patchOne(BlockMappings orig, String fieldName) {
        try {
            Field f = BlockMappings.class.getDeclaredField(fieldName);
            long offset = U.objectFieldOffset(f);
            GeyserBedrockBlock[] old = (GeyserBedrockBlock[]) U.getObject(orig, offset);
            if (old == null) return false;
            GeyserBedrockBlock[] rep = new GeyserBedrockBlock[old.length];
            for (int i = 0; i < old.length; i++) {
                GeyserBedrockBlock b = old[i];
                rep[i] = (b != null && b.getState() != null)
                    ? new GeyserBedrockBlock(BlockHashUtils.fnv1a32Nbt(b.getState()), b.getState())
                    : b;
            }
            U.putObject(orig, offset, rep);
            return true;
        } catch (Throwable e) { return false; }
    }

    public static BlockMappings cloneBlockMappings(BlockMappings orig) throws Throwable {
        BlockMappings copy = (BlockMappings) U.allocateInstance(BlockMappings.class);
        for (Field f : BlockMappings.class.getDeclaredFields()) {
            long off = U.objectFieldOffset(f);
            U.putObject(copy, off, U.getObject(orig, off));
        }
        for (String name : new String[]{"javaToBedrockBlocks", "bedrockRuntimeMap", "javaToVanillaBedrockBlocks"}) {
            Field f = BlockMappings.class.getDeclaredField(name);
            long off = U.objectFieldOffset(f);
            Object[] arr = (Object[]) U.getObject(orig, off);
            if (arr != null) U.putObject(copy, off, arr.clone());
        }
        return copy;
    }
}
