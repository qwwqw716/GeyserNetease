/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 *
 * Uses runtime_item_states.1_21_130.json / item_components.1_21_130.nbt from mc-dreamland/Geyser
 * (branch netease/1.21.130, MIT License, Copyright (c) 2019-2025 GeyserMC); see
 * src/main/resources/netease/bedrock/NOTICE.md. The stand-in ("fallback identifier") idea for items a
 * NetEase client does not have follows mc-dreamland's Conversion827_819_netease#remapItem.
 */

package nc.geyserext.netease.item;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import nc.geyserext.netease.NeteaseExtension;
import nc.geyserext.netease.util.BlockHashUtils;
import org.cloudburstmc.nbt.NBTInputStream;
import org.cloudburstmc.nbt.NbtList;
import org.cloudburstmc.nbt.NbtMap;
import org.cloudburstmc.nbt.NbtMapBuilder;
import org.cloudburstmc.nbt.NbtType;
import org.cloudburstmc.nbt.NbtUtils;
import org.cloudburstmc.protocol.bedrock.codec.netease.NeteaseItemTranslator;
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.definitions.SimpleItemDefinition;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData;
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemVersion;
import org.cloudburstmc.protocol.common.DefinitionRegistry;
import org.geysermc.geyser.registry.type.GeyserBedrockBlock;
import org.geysermc.geyser.registry.type.ItemMappings;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Item runtime-ID translation between Geyser's palette (26.40 for Geyser 2.12.1, used by the spoofed
 * protocol) and the 1.21.130 palette of NetEase protocol-898 clients.
 *
 * <p>Without it every item reaches the client with a 26.40 runtime ID. 584 items that both palettes share
 * have different IDs and 81 items of 26.40 do not exist in 1.21.130 at all, so the client draws them as
 * nothing (the "transparent items" bug).</p>
 *
 * <ul>
 *   <li>Outgoing: every ItemData, recipe descriptor and potion mix uses 1.21.130 IDs; the ItemComponent
 *       (item registry) packet carries the 1.21.130 vanilla list plus Geyser's custom items on IDs above
 *       the 1.21.130 range; block definitions inside items are hashed like world blocks.</li>
 *   <li>Items missing from 1.21.130 are dropped from creative content and recipes; in inventories they are
 *       shown as a similar existing item (or paper) labelled with the real item's name.</li>
 *   <li>Incoming: 1.21.130 IDs resolve to Geyser's own definition objects (identity is preserved, which
 *       Geyser's inventory code relies on).</li>
 * </ul>
 *
 * <p>One instance per Geyser {@link ItemMappings} (they are shared by every NetEase session on the same
 * spoofed protocol); it is immutable after construction and safe to share across sessions.</p>
 */
public final class NeteaseItemRemap implements NeteaseItemTranslator {

    private static final String STATES_RESOURCE = "netease/bedrock/runtime_item_states.1_21_130.json";
    private static final String COMPONENTS_RESOURCE = "netease/bedrock/item_components.1_21_130.nbt";

    /** Missing-item stand-in mode: similar (default) = closest existing item, paper = always paper. */
    private static final String FALLBACK_MODE = System.getProperty("GeyserNetease.MissingItemFallback", "similar").trim().toLowerCase();
    /** Adds the real item name as custom name + a lore line to stand-ins (default true). */
    private static final boolean LABEL_MISSING = Boolean.parseBoolean(System.getProperty("GeyserNetease.MissingItemLabel", "true"));
    /**
     * Geyser 2.12.1 turns cake, armor_stand and firework_rocket into data-driven items with its own components
     * (stack size, client-side firework boost disabled). Keep those overrides on the client by default;
     * -DGeyserNetease.ItemOverrides=false sends the plain 1.21.130 vanilla definitions instead.
     */
    private static final boolean KEEP_GEYSER_OVERRIDES = Boolean.parseBoolean(System.getProperty("GeyserNetease.ItemOverrides", "true"));
    private static final Set<String> GEYSER_OVERRIDDEN = Set.of("minecraft:cake", "minecraft:armor_stand", "minecraft:firework_rocket");

    private static final Map<ItemMappings, NeteaseItemRemap> CACHE = new WeakHashMap<>();
    private static volatile ClientPalette PALETTE;

    /** Proxy (Geyser) runtime ID -> client definition, for items the client has. */
    private final Int2ObjectMap<ItemDefinition> outById = new Int2ObjectOpenHashMap<>();
    /** Proxy identifier -> client definition (for definitions not found by runtime ID). */
    private final Map<String, ItemDefinition> outByName = new HashMap<>();
    /** Proxy runtime ID -> stand-in client definition, for items the client does not have. */
    private final Int2ObjectMap<ItemDefinition> standInById = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectMap<String> missingNames = new Int2ObjectOpenHashMap<>();
    private final Set<String> missingIdentifiers = new HashSet<>();
    /** Client runtime ID -> Geyser's own definition object. */
    private final Int2ObjectMap<ItemDefinition> inById = new Int2ObjectOpenHashMap<>();
    /** The item registry the client gets (ItemComponentPacket). */
    private final List<ItemDefinition> clientRegistry;
    private final boolean hashBlocks;
    private final Map<GeyserBedrockBlock, BlockDefinition> blockCache = new ConcurrentHashMap<>();
    private final Set<String> warnedUnknown = ConcurrentHashMap.newKeySet();

    /**
     * Returns the remap for this Geyser item registry, building it on first use.
     *
     * @param hashBlocks whether block runtime IDs inside items must be rewritten to NetEase block hashes
     *                   (true when the session's block mappings were patched to hashed IDs)
     */
    public static NeteaseItemRemap forMappings(ItemMappings mappings, boolean hashBlocks) {
        synchronized (CACHE) {
            NeteaseItemRemap remap = CACHE.get(mappings);
            if (remap == null || remap.hashBlocks != hashBlocks) {
                remap = new NeteaseItemRemap(mappings, hashBlocks);
                CACHE.put(mappings, remap);
            }
            return remap;
        }
    }

    /**
     * Geyser platform jars relocate fastutil, so ItemMappings#getItemDefinitions() has a different return
     * type at runtime than at compile time. Call it reflectively and read it as a plain java.util.Map.
     */
    @SuppressWarnings("unchecked")
    private static java.util.Collection<ItemDefinition> itemDefinitionsOf(ItemMappings mappings) {
        try {
            Object r = ItemMappings.class.getMethod("getItemDefinitions").invoke(mappings);
            if (r instanceof Map<?, ?> m) return (java.util.Collection<ItemDefinition>) m.values();
        } catch (ReflectiveOperationException ignored) {}
        // Fallback: walk definitions by ID through the DefinitionRegistry interface.
        List<ItemDefinition> out = new ArrayList<>();
        for (int id = -4096; id <= 8192; id++) {
            ItemDefinition d = mappings.getDefinition(id);
            if (d != null && d.getRuntimeId() == id) out.add(d);
        }
        return out;
    }

    private NeteaseItemRemap(ItemMappings mappings, boolean hashBlocks) {
        this.hashBlocks = hashBlocks;
        ClientPalette palette = palette();

        Map<String, ItemDefinition> proxyByName = new LinkedHashMap<>();
        for (ItemDefinition def : itemDefinitionsOf(mappings)) {
            if (def != null && def.getIdentifier() != null) proxyByName.putIfAbsent(def.getIdentifier(), def);
        }

        // 1. The 1.21.130 vanilla registry; shared items keep Geyser's definition object on the inbound side.
        Map<String, ItemDefinition> clientByName = new HashMap<>();
        List<ItemDefinition> registry = new ArrayList<>(palette.entries.size() + 64);
        int shared = 0, renumbered = 0;
        for (PaletteEntry e : palette.entries) {
            ItemDefinition proxy = proxyByName.get(e.name);
            ItemDefinition client;
            if (proxy != null && KEEP_GEYSER_OVERRIDES && GEYSER_OVERRIDDEN.contains(e.name)) {
                client = new SimpleItemDefinition(e.name, e.id, proxy.getVersion(), proxy.isComponentBased(), proxy.getComponentData());
            } else {
                NbtMap components = palette.components.getCompound(e.name);
                if (components == null && e.componentBased) components = NbtMap.EMPTY;
                client = new SimpleItemDefinition(e.name, e.id, ItemVersion.from(e.version), e.componentBased, components);
            }
            registry.add(client);
            clientByName.put(e.name, client);
            if (proxy != null) {
                shared++;
                if (proxy.getRuntimeId() != e.id) renumbered++;
                outById.put(proxy.getRuntimeId(), client);
                outByName.put(e.name, client);
                inById.put(e.id, proxy);
            } else if (e.name.startsWith("minecraft:item.")) {
                // 1.21.130 still lists "minecraft:item.<x>_door" twins of the door items; 26.40 dropped them.
                ItemDefinition twin = proxyByName.get("minecraft:" + e.name.substring("minecraft:item.".length()));
                if (twin != null) inById.put(e.id, twin);
            }
        }

        // 2. Items 26.40 has and 1.21.130 lacks: vanilla ones get a stand-in, custom ones a fresh ID.
        ItemDefinition paper = clientByName.get("minecraft:paper");
        int nextId = palette.maxId + 1;
        int missing = 0, custom = 0;
        List<ItemDefinition> extra = new ArrayList<>();
        for (ItemDefinition proxy : proxyByName.values()) {
            String name = proxy.getIdentifier();
            if (clientByName.containsKey(name) || outByName.containsKey(name)) continue;
            if (name.startsWith("minecraft:")) {
                ItemDefinition standIn = null;
                if (!"paper".equals(FALLBACK_MODE)) {
                    String fallback = fallbackFor(name, clientByName.keySet());
                    if (fallback != null) standIn = clientByName.get(fallback);
                }
                if (standIn == null) standIn = paper;
                standInById.put(proxy.getRuntimeId(), standIn);
                missingNames.put(proxy.getRuntimeId(), name);
                missingIdentifiers.add(name);
                missing++;
            } else {
                extra.add(proxy);
            }
        }
        extra.sort((a, b) -> Integer.compare(a.getRuntimeId(), b.getRuntimeId()));
        for (ItemDefinition proxy : extra) {
            ItemDefinition client = new SimpleItemDefinition(proxy.getIdentifier(), nextId++, proxy.getVersion(),
                proxy.isComponentBased(), proxy.getComponentData());
            registry.add(client);
            outById.put(proxy.getRuntimeId(), client);
            outByName.put(proxy.getIdentifier(), client);
            inById.put(client.getRuntimeId(), proxy);
            custom++;
        }
        this.clientRegistry = Collections.unmodifiableList(registry);

        NeteaseExtension.LOG.info("[GeyserNetease] 物品 ID 映射 (Geyser " + proxyByName.size() + " 个 -> 网易 1.21.130 "
            + palette.entries.size() + " 个): 共有 " + shared + "（其中改号 " + renumbered + "），1.21.130 缺失 " + missing
            + "（用替身物品显示，模式=" + FALLBACK_MODE + "），自定义物品 " + custom + "（新 ID 从 " + (palette.maxId + 1)
            + " 起），方块 ID 哈希=" + hashBlocks);
    }

    // ------------------------------------------------------------------ outgoing

    @Override
    public ItemData toClient(ItemData item) {
        ItemDefinition def = item.getDefinition();
        if (def == null || def.getRuntimeId() == 0) return item;
        int id = def.getRuntimeId();

        ItemDefinition standIn = standInById.get(id);
        if (standIn != null && !outById.containsKey(id)) {
            return standIn(item, standIn, missingNames.get(id));
        }
        ItemDefinition client = outById.get(id);
        if (client == null || !client.getIdentifier().equals(def.getIdentifier())) {
            ItemDefinition byName = outByName.get(def.getIdentifier());
            if (byName != null) {
                client = byName;
            } else if (missingIdentifiers.contains(def.getIdentifier())) {
                return standIn(item, standInFor(def.getIdentifier()), def.getIdentifier());
            } else {
                warnUnknown(def);
                client = def;
            }
        }
        BlockDefinition block = item.getBlockDefinition();
        BlockDefinition clientBlock = toClientBlock(block);
        if (client == def && clientBlock == block) return item;
        return item.toBuilder().definition(client).blockDefinition(clientBlock).build();
    }

    @Override
    public ItemDefinition toClient(ItemDefinition def) {
        if (def == null || def.getRuntimeId() == 0) return def;
        ItemDefinition client = outById.get(def.getRuntimeId());
        if (client != null && client.getIdentifier().equals(def.getIdentifier())) return client;
        client = outByName.get(def.getIdentifier());
        if (client != null) return client;
        ItemDefinition standIn = standInById.get(def.getRuntimeId());
        if (standIn != null) return standIn;
        warnUnknown(def);
        return def;
    }

    /** Client runtime ID for a proxy runtime ID, or -1 when the client does not have that item. */
    public int toClientId(int proxyId) {
        if (proxyId == 0) return 0;
        ItemDefinition client = outById.get(proxyId);
        return client != null ? client.getRuntimeId() : -1;
    }

    /** True when the client has no such item (recipes / creative entries using it are dropped). */
    public boolean isMissing(ItemDefinition def) {
        if (def == null || def.getRuntimeId() == 0) return false;
        if (outById.containsKey(def.getRuntimeId())) {
            ItemDefinition c = outById.get(def.getRuntimeId());
            if (c.getIdentifier().equals(def.getIdentifier())) return false;
        }
        if (outByName.containsKey(def.getIdentifier())) return false;
        return missingIdentifiers.contains(def.getIdentifier()) || standInById.containsKey(def.getRuntimeId());
    }

    /** The item registry for the client's ItemComponentPacket. */
    public List<ItemDefinition> clientRegistry() {
        return clientRegistry;
    }

    private ItemDefinition standInFor(String identifier) {
        for (Int2ObjectMap.Entry<String> e : missingNames.int2ObjectEntrySet()) {
            if (e.getValue().equals(identifier)) return standInById.get(e.getIntKey());
        }
        return standInById.values().iterator().next();
    }

    private ItemData standIn(ItemData item, ItemDefinition standIn, String realName) {
        ItemData.Builder b = item.toBuilder().definition(standIn).blockDefinition(null).damage(0);
        if (LABEL_MISSING && realName != null) b.tag(label(item.getTag(), realName));
        return b.build();
    }

    private static NbtMap label(NbtMap tag, String realName) {
        NbtMapBuilder root = tag == null ? NbtMap.builder() : tag.toBuilder();
        Object displayObj = tag == null ? null : tag.get("display");
        NbtMap display = displayObj instanceof NbtMap m ? m : NbtMap.EMPTY;
        NbtMapBuilder db = display.toBuilder();
        if (!display.containsKey("Name")) {
            db.putString("Name", "§r" + prettyName(realName));
        }
        if (!display.containsKey("Lore")) {
            db.putList("Lore", NbtType.STRING, new ArrayList<>(List.of("§8" + realName, "§8(此物品在当前网易客户端版本中不存在)")));
        }
        root.putCompound("display", db.build());
        return root.build();
    }

    private static String prettyName(String identifier) {
        String path = identifier.substring(identifier.indexOf(':') + 1);
        if (path.startsWith("item.")) path = path.substring(5);
        StringBuilder sb = new StringBuilder();
        for (String part : path.split("_")) {
            if (part.isEmpty()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    /** Block definitions inside items must use the same hashed IDs as world blocks (see SpoofedUpstream). */
    private BlockDefinition toClientBlock(BlockDefinition block) {
        if (!hashBlocks || !(block instanceof GeyserBedrockBlock gb) || gb.getState() == null) return block;
        return blockCache.computeIfAbsent(gb, b -> {
            int hash = BlockHashUtils.fnv1a32Nbt(b.getState());
            return hash == b.getRuntimeId() ? b : new GeyserBedrockBlock(hash, b.getState());
        });
    }

    private void warnUnknown(ItemDefinition def) {
        if (warnedUnknown.add(def.getIdentifier())) {
            NeteaseExtension.LOG.warning("[GeyserNetease] 物品 " + def.getIdentifier() + "（Geyser ID " + def.getRuntimeId()
                + "）不在 ID 映射表中，按原 ID 发送");
        }
    }

    // ------------------------------------------------------------------ incoming

    @Override
    public DefinitionRegistry<ItemDefinition> wrapInbound(DefinitionRegistry<ItemDefinition> proxyRegistry) {
        return new DefinitionRegistry<>() {
            @Override
            public ItemDefinition getDefinition(int clientId) {
                return inById.get(clientId);
            }

            @Override
            public boolean isRegistered(ItemDefinition definition) {
                return definition != null && (proxyRegistry.isRegistered(definition) || inById.get(definition.getRuntimeId()) == definition);
            }
        };
    }

    // ------------------------------------------------------------------ stand-ins

    /**
     * A similar 1.21.130 item for a 26.40-only item, or null. Every candidate is checked against the
     * 1.21.130 list, so anything that does not exist falls back to paper.
     */
    static String fallbackFor(String name, Set<String> clientNames) {
        String path = name.substring("minecraft:".length());
        List<String> candidates = new ArrayList<>();
        if (path.contains("poplar")) {
            if (path.endsWith("_poplar_leaves")) candidates.add("oak_leaves");
            switch (path) {
                case "poplar_button" -> candidates.add("wooden_button");
                case "poplar_door" -> candidates.add("wooden_door");
                case "poplar_pressure_plate" -> candidates.add("wooden_pressure_plate");
                case "poplar_trapdoor" -> candidates.add("trapdoor");
                case "poplar_fence_gate" -> candidates.add("fence_gate");
                case "poplar_standing_sign" -> candidates.add("standing_sign");
                case "poplar_wall_sign" -> candidates.add("wall_sign");
                case "poplar_fence" -> candidates.add("oak_fence");
                default -> { }
            }
            candidates.add(path.replace("poplar", "oak"));
        } else if (path.endsWith("_cushion")) {
            candidates.add(path.replace("_cushion", "_carpet"));
            candidates.add("white_carpet");
        } else if (path.contains("cinnabar") || path.contains("sulfur")) {
            switch (path) {
                case "sulfur" -> candidates.add("gunpowder");
                case "sulfur_spike" -> candidates.add("pointed_dripstone");
                case "sulfur_cube_bucket" -> candidates.add("bucket");
                case "sulfur_cube_spawn_egg" -> candidates.add("slime_spawn_egg");
                default -> { }
            }
            if (path.endsWith("_double_slab")) candidates.add("stone_brick_double_slab");
            else if (path.endsWith("_slab")) candidates.add("stone_brick_slab");
            else if (path.endsWith("_stairs")) candidates.add("stone_brick_stairs");
            else if (path.endsWith("_wall")) candidates.add("stone_brick_wall");
            else if (path.endsWith("_bricks")) candidates.add("stone_bricks");
            else if (path.startsWith("chiseled_")) candidates.add("chiseled_stone_bricks");
            candidates.add("stone");
        } else if (path.contains("straw_bed")) {
            candidates.add("hay_block");
        } else if (path.equals("golden_dandelion")) {
            candidates.add("dandelion");
            candidates.add("yellow_flower");
        } else if (path.startsWith("music_disc_")) {
            candidates.add("music_disc_chirp");
        }
        for (String c : candidates) {
            if (clientNames.contains("minecraft:" + c)) return "minecraft:" + c;
        }
        return null;
    }

    // ------------------------------------------------------------------ resources

    private record PaletteEntry(String name, int id, int version, boolean componentBased) {}

    private record ClientPalette(List<PaletteEntry> entries, NbtMap components, int maxId) {}

    private static ClientPalette palette() {
        ClientPalette p = PALETTE;
        if (p != null) return p;
        synchronized (NeteaseItemRemap.class) {
            if (PALETTE != null) return PALETTE;
            ClassLoader cl = NeteaseItemRemap.class.getClassLoader();
            List<PaletteEntry> entries = new ArrayList<>(2048);
            int maxId = 0;
            try (InputStream in = cl.getResourceAsStream(STATES_RESOURCE)) {
                if (in == null) throw new IllegalStateException("missing resource " + STATES_RESOURCE);
                JsonArray arr = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonArray();
                for (JsonElement el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    PaletteEntry e = new PaletteEntry(o.get("name").getAsString().intern(), o.get("id").getAsInt(),
                        o.has("version") ? o.get("version").getAsInt() : 0,
                        o.has("componentBased") && o.get("componentBased").getAsBoolean());
                    entries.add(e);
                    maxId = Math.max(maxId, e.id);
                }
            } catch (Exception e) {
                throw new IllegalStateException("Unable to load " + STATES_RESOURCE, e);
            }
            NbtMap components;
            try (InputStream in = cl.getResourceAsStream(COMPONENTS_RESOURCE)) {
                if (in == null) throw new IllegalStateException("missing resource " + COMPONENTS_RESOURCE);
                try (NBTInputStream nbt = NbtUtils.createGZIPReader(in, true, true)) {
                    components = (NbtMap) nbt.readTag();
                }
            } catch (Exception e) {
                throw new IllegalStateException("Unable to load " + COMPONENTS_RESOURCE, e);
            }
            PALETTE = new ClientPalette(Collections.unmodifiableList(entries), components, maxId);
            return PALETTE;
        }
    }
}
