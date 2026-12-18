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
        if (itemEntityFilter(p)) return;
        if (dropGeyserUiText(p)) return;
        stripGeyserCommands(p);
        record(p);
        real.sendPacket(rewrite(p));
        hook(p, false);
    }
    @Override public void sendPacketImmediately(BedrockPacket p) {
        if (skipUnknownPacket(p)) return;
        if (itemEntityFilter(p)) return;
        if (dropGeyserUiText(p)) return;
        stripGeyserCommands(p);
        record(p);
        real.sendPacketImmediately(rewrite(p));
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

    public void setItemRemap(nc.geyserext.netease.item.NeteaseItemRemap remap) { this.itemRemap = remap; }

    private BedrockPacket rewrite(BedrockPacket p) {
        nc.geyserext.netease.item.NeteaseItemRemap remap = this.itemRemap;
        if (remap != null) rewriteItems(p, remap);
        filterAttributes(p);
        if (!hashing) return p;
        if (p instanceof UpdateBlockPacket ub) ub.setDefinition(wrapDef(ub.getDefinition()));
        else if (p instanceof LevelEventPacket le) rewriteLevelEvent(le);
        else if (p instanceof LevelSoundEventPacket ls) rewriteLevelSound(ls);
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
     * r16: with hashed block IDs, block runtime IDs carried inside LevelEvent data (destroy / break / crack
     * particles) and LevelSoundEvent extraData (break, place, hit, step, land sounds) must be hashed too,
     * like UpdateBlockPacket. Otherwise the NetEase client gets an ID it does not know.
     * -DGeyserNetease.HashParticles=false turns this off.
     */
    private static final boolean HASH_PARTICLES = Boolean.parseBoolean(System.getProperty("GeyserNetease.HashParticles", "false"));
    private static final Set<String> BLOCK_SOUNDS = Set.of("BREAK", "PLACE", "HIT", "LAND", "STEP", "ITEM_USE_ON", "BREAK_BLOCK", "HEAVY_STEP");

    private int hashRuntimeId(int id) {
        if (id >= 0 && id < hValid.length && hValid[id]) return rtToHash[id];
        return id;
    }

    private void rewriteLevelEvent(LevelEventPacket le) {
        if (!HASH_PARTICLES || !(le.getType() instanceof org.cloudburstmc.protocol.bedrock.data.LevelEvent type)) return;
        String n = type.name();
        if (n.startsWith("PARTICLE_DESTROY_BLOCK") || n.startsWith("PARTICLE_BREAK_BLOCK_")) {
            le.setData(hashRuntimeId(le.getData()));
        } else if (type == org.cloudburstmc.protocol.bedrock.data.LevelEvent.PARTICLE_CRACK_BLOCK) {
            // data = runtimeId | (face << 24); a 32-bit hash does not fit next to the face, so send the hash alone.
            le.setData(hashRuntimeId(le.getData() & 0xFFFFFF));
        }
    }

    private void rewriteLevelSound(LevelSoundEventPacket ls) {
        if (!HASH_PARTICLES || ls.getSound() == null || !BLOCK_SOUNDS.contains(ls.getSound().name())) return;
        ls.setExtraData(hashRuntimeId(ls.getExtraData()));
    }

    /**
     * r16 diagnostics for dropped-item crashes: -DGeyserNetease.ItemEntityMode=
     * normal (default) | log (log every AddItemEntity) | plain (send items without NBT / can-place / can-break)
     * | nometa (send item entities with empty entity data) | drop (do not send item entities at all).
     */
    private static final String ITEM_ENTITY_MODE = System.getProperty("GeyserNetease.ItemEntityMode", "normal").toLowerCase(Locale.ROOT);

    /**
     * r16: NetEase clients crash when an item is picked up right after it spawns (TakeItemEntity for a freshly
     * added item entity). -DGeyserNetease.TakeItemMode=normal | log | drop (default drop: skip the pickup
     * animation packet; RemoveEntity still removes the item and the inventory update still arrives).
     */
    private static final String TAKE_ITEM_MODE = System.getProperty("GeyserNetease.TakeItemMode", "drop").toLowerCase(Locale.ROOT);

    private boolean itemEntityFilter(BedrockPacket p) {
        if (p instanceof TakeItemEntityPacket take) {
            if ("normal".equals(TAKE_ITEM_MODE)) return false;
            if ("log".equals(TAKE_ITEM_MODE)) {
                NeteaseExtension.LOG.info("[GeyserNetease] 拾取 item#" + take.getItemRuntimeEntityId() + " by#" + take.getRuntimeEntityId());
                return false;
            }
            return true;
        }
        if (!(p instanceof AddItemEntityPacket ai) || "normal".equals(ITEM_ENTITY_MODE)) return false;
        if ("drop".equals(ITEM_ENTITY_MODE)) return true;
        var item = ai.getItemInHand();
        if (item != null && "plain".equals(ITEM_ENTITY_MODE)) {
            ai.setItemInHand(item.toBuilder().tag(null).canPlace(new String[0]).canBreak(new String[0]).blockingTicks(0).build());
        } else if ("nometa".equals(ITEM_ENTITY_MODE)) {
            ai.getMetadata().clear();
        }
        try {
            item = ai.getItemInHand();
            var def = item == null ? null : item.getDefinition();
            var remap = this.itemRemap;
            var client = remap != null && item != null ? remap.toClient(item) : item;
            NeteaseExtension.LOG.info("[GeyserNetease] 掉落物 #" + ai.getRuntimeEntityId() + " " + (def == null ? "null" : def.getIdentifier())
                + " proxyId=" + (def == null ? -1 : def.getRuntimeId())
                + " clientId=" + (client == null || client.getDefinition() == null ? -1 : client.getDefinition().getRuntimeId())
                + " clientIdent=" + (client == null || client.getDefinition() == null ? "null" : client.getDefinition().getIdentifier())
                + " count=" + (item == null ? 0 : item.getCount()) + " damage=" + (item == null ? 0 : item.getDamage())
                + " block=" + (client == null || client.getBlockDefinition() == null ? "null" : client.getBlockDefinition().getRuntimeId())
                + " nbt=" + (item == null || item.getTag() == null ? "null" : item.getTag().keySet())
                + " meta=" + ai.getMetadata().keySet() + " mode=" + ITEM_ENTITY_MODE);
        } catch (Throwable t) {
            NeteaseExtension.LOG.warning("[GeyserNetease] 掉落物日志失败: " + t);
        }
        return false;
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
            if (p instanceof UpdateAttributesPacket u) {
                StringBuilder b = new StringBuilder("#" + u.getRuntimeEntityId());
                for (var a : u.getAttributes()) b.append(' ').append(a.getName()).append('=').append(a.getValue());
                return b.toString();
            }
        } catch (Throwable ignored) { }
        return "";
    }

    private synchronized void record(BedrockPacket p) {
        if (DUMP_LINES <= 0) return;
        String name = p.getClass().getSimpleName();
        String d = detail(p);
        String[] last = recent.peekLast();
        if (last != null && last[1].equals(name) && d.isEmpty() && last[2].isEmpty()) {
            last[3] = String.valueOf(Integer.parseInt(last[3]) + 1);
            return;
        }
        recent.addLast(new String[]{String.valueOf(System.currentTimeMillis()), name, d, "1"});
        while (recent.size() > DUMP_LINES) recent.removeFirst();
    }

    public synchronized void dumpRecent(CharSequence reason) {
        if (DUMP_LINES <= 0 || recent.isEmpty()) return;
        long end = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder("[GeyserNetease] 客户端断开（" + reason + "），断开前最后发出的包（毫秒为距断开时间）：");
        for (String[] r : recent) {
            sb.append("\n  -").append(end - Long.parseLong(r[0])).append("ms ").append(r[1]);
            if (!r[2].isEmpty()) sb.append(' ').append(r[2]);
            if (!"1".equals(r[3])) sb.append(" x").append(r[3]);
        }
        NeteaseExtension.LOG.info(sb.toString());
        recent.clear();
    }

    /**
     * r18: Geyser for Java 26.x sends entity attributes the NetEase 1.21.130 client does not know
     * (minecraft:friction_modifier, minecraft:bounciness, minecraft:air_drag_modifier). Keep only attributes the
     * client has. -DGeyserNetease.AttrFilter=false sends everything.
     */
    private static final boolean ATTR_FILTER = Boolean.parseBoolean(System.getProperty("GeyserNetease.AttrFilter", "false"));
    private static final Set<String> CLIENT_ATTRIBUTES = Set.of(
        "minecraft:health", "minecraft:absorption", "minecraft:movement", "minecraft:underwater_movement",
        "minecraft:lava_movement", "minecraft:follow_range", "minecraft:knockback_resistance", "minecraft:attack_damage",
        "minecraft:luck", "minecraft:fall_damage", "minecraft:jump_strength", "minecraft:horse.jump_strength",
        "minecraft:player.hunger", "minecraft:player.saturation", "minecraft:player.exhaustion",
        "minecraft:player.level", "minecraft:player.experience", "minecraft:zombie.spawn_reinforcements");
    private static final Set<String> ATTR_WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void filterAttributes(BedrockPacket p) {
        if (!ATTR_FILTER) return;
        List<org.cloudburstmc.protocol.bedrock.data.AttributeData> list;
        if (p instanceof UpdateAttributesPacket u) list = u.getAttributes();
        else if (p instanceof AddEntityPacket a) list = a.getAttributes();
        else return;
        if (list == null || list.isEmpty()) return;
        try {
            boolean drop = false;
            for (org.cloudburstmc.protocol.bedrock.data.AttributeData a : list) {
                if (a.getName() != null && !CLIENT_ATTRIBUTES.contains(a.getName())) { drop = true; break; }
            }
            if (!drop) return;
            // r19: Geyser often passes immutable lists (Collections.singletonList), so build a new list instead of removeIf.
            List<org.cloudburstmc.protocol.bedrock.data.AttributeData> kept = new java.util.ArrayList<>(list.size());
            for (org.cloudburstmc.protocol.bedrock.data.AttributeData a : list) {
                if (a.getName() == null || CLIENT_ATTRIBUTES.contains(a.getName())) { kept.add(a); continue; }
                if (ATTR_WARNED.add(a.getName())) NeteaseExtension.LOG.info("[GeyserNetease] 去掉网易客户端没有的实体属性 " + a.getName());
            }
            if (p instanceof UpdateAttributesPacket u) u.setAttributes(kept);
            else ((AddEntityPacket) p).setAttributes(kept);
        } catch (Throwable t) {
            NeteaseExtension.LOG.warning("[GeyserNetease] AttrFilter 出错，原样发送: " + t);
        }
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
