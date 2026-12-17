/*
 * Copyright (c) 2026 EiluDick/ZDarkZ
 * Released under the MIT License.
 */

package nc.geyserext.netease.util;

import org.cloudburstmc.nbt.NbtMap; import org.cloudburstmc.nbt.NbtUtils;
import java.io.*;

public final class BlockHashUtils {
    private static final int FNV1_32_INIT = 0x811c9dc5, FNV1_PRIME_32 = 0x01000193;
    private BlockHashUtils() {}

    /**
     * NetEase clients (1.21.93+ palettes) carry an extra block state {@code custom_appearance} (byte, 0 for the
     * vanilla look) on crafting tables and furnaces, so the hashed network ID the client expects includes it.
     * Ported from mc-dreamland/Geyser (MIT, Copyright (c) 2019-2025 GeyserMC):
     * registry/populator/conversion/ConversionHelper#addNeteaseCustomAppearance, applied by
     * Conversion860_netease / Conversion827_819_netease. Disable with -DGeyserNetease.CustomAppearance=false.
     */
    private static final boolean CUSTOM_APPEARANCE =
        Boolean.parseBoolean(System.getProperty("GeyserNetease.CustomAppearance", "true"));
    private static final java.util.Set<String> NETEASE_CUSTOM_APPEARANCE_BLOCKS =
        java.util.Set.of("minecraft:crafting_table", "minecraft:furnace", "minecraft:lit_furnace");

    @SuppressWarnings("unchecked")
    public static int fnv1a32Nbt(NbtMap tag) {
        try (var baos = new ByteArrayOutputStream(); var w = NbtUtils.createWriterLE(baos)) {
            String name = tag.getString("name", "minecraft:unknown");
            if (name.equals("minecraft:unknown")) return -2;

            NbtMap states = tag.getCompound("states");

            java.util.TreeMap<String, Object> sorted = new java.util.TreeMap<>();
            if (states != null) sorted.putAll(states);
            if (CUSTOM_APPEARANCE && NETEASE_CUSTOM_APPEARANCE_BLOCKS.contains(name)) {
                sorted.putIfAbsent("custom_appearance", (byte) 0);
            }

            NbtMap stripped = NbtMap.builder()
                    .putString("name", name)
                    .putCompound("states", NbtMap.fromMap(sorted))
                    .build();
            w.writeTag(stripped);
            return fnv1a32(baos.toByteArray());
        } catch (IOException e) { throw new RuntimeException(e); }
    }
    public static int fnv1a32(byte[] data) {
        int h = FNV1_32_INIT; for (byte b : data) { h ^= (b & 0xff); h *= FNV1_PRIME_32; } return h;
    }
}
