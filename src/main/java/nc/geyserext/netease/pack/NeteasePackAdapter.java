package nc.geyserext.netease.pack;

import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import nc.geyserext.netease.NeteaseExtension;
import org.geysermc.geyser.api.pack.PackCodec;
import org.geysermc.geyser.pack.ResourcePackHolder;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.*;

/**
 * Serves every resource pack a NetEase client gets (Geyser packs folder, URL/CDN packs, packs other
 * extensions register through SessionLoadResourcePacksEvent, Geyser's integrated pack) as a patched copy
 * the 1.21.x NetEase client accepts:
 *  - manifest format_version 3 is rewritten to 2 (version strings become [x,y,z] arrays);
 *  - min_engine_version newer than the client is clamped to the client's version;
 *  - URL packs are sent through chunk transfer (cdnUrl cleared), so the patched copy is what loads.
 * Flags: -DGeyserNetease.PackPatch=false (serve packs untouched), -DGeyserNetease.PackCdn=keep (keep URLs).
 */
public final class NeteasePackAdapter {
    public static final boolean PATCH = !"false".equalsIgnoreCase(System.getProperty("GeyserNetease.PackPatch"));
    public static final boolean KEEP_CDN = "keep".equalsIgnoreCase(System.getProperty("GeyserNetease.PackCdn"));

    /** Adds N to each pack's patch version so NetEase clients ignore a stale cached copy and download again. 0 = off. */
    public static final int BUMP = Integer.getInteger("GeyserNetease.PackBump", 1);
    /** Comma-separated UUID prefixes of packs to leave out for NetEase clients (to find the pack that fails to load). */
    public static final java.util.List<String> SKIP = java.util.Arrays.stream(System.getProperty("GeyserNetease.PackSkip", "").split(","))
            .map(String::trim).map(String::toLowerCase).filter(x -> !x.isEmpty()).toList();

    public static boolean skipped(java.util.UUID id) {
        String s = id.toString().toLowerCase();
        for (String p : SKIP) if (s.startsWith(p)) return true;
        return false;
    }

    /** "1.0.0" -> "1.0.1" when BUMP=1. */
    public static String bumped(String version) {
        if (BUMP <= 0 || version == null) return version;
        int[] v = parseVersion(version);
        return v[0] + "." + v[1] + "." + (v[2] + BUMP);
    }

    public record Patched(byte[] data, byte[] sha256) {}

    private static final Map<String, Patched> CACHE = new ConcurrentHashMap<>();

    private NeteasePackAdapter() {}

    public static int[] parseVersion(String v) {
        int[] out = {1, 21, 0};
        if (v == null) return out;
        String[] p = v.split("\\.");
        for (int i = 0; i < 3 && i < p.length; i++) {
            try { out[i] = Integer.parseInt(p[i].replaceAll("[^0-9].*$", "")); } catch (NumberFormatException ignored) {}
        }
        return out;
    }

    /** Returns the patched copy for this pack and client, or null when the pack cannot be read. */
    public static Patched get(ResourcePackHolder holder, int[] client) {
        PackCodec codec = holder.codec();
        String key;
        try {
            key = holder.uuid() + "_" + holder.version() + "_" + HexFormat.of().formatHex(codec.sha256()) + "_" + Arrays.toString(client) + "_b" + BUMP;
        } catch (Throwable t) {
            key = holder.uuid() + "_" + holder.version() + "_" + Arrays.toString(client) + "_b" + BUMP;
        }
        Patched cached = CACHE.get(key);
        if (cached != null) return cached;
        try {
            byte[] original = readAll(codec);
            byte[] data = (PATCH || BUMP > 0) ? patchZip(original, client, holder.uuid().toString()) : original;
            Patched p = new Patched(data, MessageDigest.getInstance("SHA-256").digest(data));
            CACHE.put(key, p);
            return p;
        } catch (Throwable t) {
            NeteaseExtension.LOG.error("[GeyserNetease] 资源包 " + holder.uuid() + " 读取/适配失败，按原样发送: " + t);
            return null;
        }
    }

    private static byte[] readAll(PackCodec codec) throws IOException {
        long size = codec.size();
        if (size > Integer.MAX_VALUE - 16) throw new IOException("pack too large: " + size);
        byte[] buf = new byte[(int) size];
        try (SeekableByteChannel ch = codec.serialize()) {
            ByteBuffer bb = ByteBuffer.wrap(buf);
            while (bb.hasRemaining()) { if (ch.read(bb) < 0) break; }
        }
        return buf;
    }

    private static byte[] patchZip(byte[] zip, int[] client, String id) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(zip.length + 1024);
        boolean changed = false;
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip));
             ZipOutputStream out = new ZipOutputStream(bos)) {
            ZipEntry e;
            Set<String> seen = new HashSet<>();
            while ((e = in.getNextEntry()) != null) {
                if (!seen.add(e.getName())) continue;
                byte[] body = in.readAllBytes();
                String name = e.getName();
                // manifest.json at the root or in a single top-level folder
                if (!e.isDirectory() && (name.equals("manifest.json") || name.matches("[^/]+/manifest\\.json"))) {
                    byte[] patched = patchManifest(body, client, id + ":" + name);
                    if (patched != body) { body = patched; changed = true; }
                }
                ZipEntry ne = new ZipEntry(name);
                if (e.getTime() > 0) ne.setTime(e.getTime());
                out.putNextEntry(ne);
                if (!e.isDirectory()) out.write(body);
                out.closeEntry();
            }
        }
        return changed ? bos.toByteArray() : zip;
    }

    static byte[] patchManifest(byte[] body, int[] client, String where) {
        try {
            JsonReader r = new JsonReader(new InputStreamReader(new ByteArrayInputStream(body), StandardCharsets.UTF_8));
            r.setLenient(true); // manifests may carry comments
            JsonObject m = JsonParser.parseReader(r).getAsJsonObject();
            List<String> notes = new ArrayList<>();

            int fmt = m.has("format_version") ? m.get("format_version").getAsInt() : 2;
            if (PATCH && fmt >= 3) {
                m.addProperty("format_version", 2);
                notes.add("format_version " + fmt + "->2");
                toArrays(m.getAsJsonObject("header"), "version");
                if (m.has("modules")) for (JsonElement mod : m.getAsJsonArray("modules")) toArrays(mod.getAsJsonObject(), "version");
                if (m.has("dependencies")) for (JsonElement d : m.getAsJsonArray("dependencies")) {
                    JsonObject dep = d.getAsJsonObject();
                    if (dep.has("uuid")) toArrays(dep, "version"); else dep.remove("version"); // module_name deps are script-only
                }
            }
            JsonObject header = m.getAsJsonObject("header");
            if (header != null && BUMP > 0 && header.has("version")) {
                int[] hv = versionOf(header.get("version"));
                if (hv != null) {
                    int[] nv = {hv[0], hv[1], hv[2] + BUMP};
                    if (header.get("version").isJsonArray()) header.add("version", array(nv));
                    else header.addProperty("version", nv[0] + "." + nv[1] + "." + nv[2]);
                    notes.add("version " + Arrays.toString(hv) + "->" + Arrays.toString(nv) + "（刷新客户端缓存）");
                }
            }
            if (PATCH && header != null) {
                if (header.has("min_engine_version")) {
                    int[] v = versionOf(header.get("min_engine_version"));
                    if (v == null || compare(v, client) > 0) {
                        notes.add("min_engine_version " + (v == null ? header.get("min_engine_version") : Arrays.toString(v)) + "->" + Arrays.toString(client));
                        header.add("min_engine_version", array(client));
                    } else if (!header.get("min_engine_version").isJsonArray()) {
                        header.add("min_engine_version", array(v));
                    }
                }
            }
            if (notes.isEmpty()) return body;
            NeteaseExtension.LOG.info("[GeyserNetease] 资源包适配 " + where + ": " + String.join(", ", notes));
            return new GsonBuilder().create().toJson(m).getBytes(StandardCharsets.UTF_8);
        } catch (Throwable t) {
            NeteaseExtension.LOG.warning("[GeyserNetease] 解析 " + where + " 失败，保持原样: " + t);
            return body;
        }
    }

    private static void toArrays(JsonObject o, String field) {
        if (o == null || !o.has(field)) return;
        int[] v = versionOf(o.get(field));
        if (v != null) o.add(field, array(v));
    }

    private static int[] versionOf(JsonElement e) {
        try {
            if (e.isJsonArray()) {
                JsonArray a = e.getAsJsonArray();
                int[] v = new int[3];
                for (int i = 0; i < 3 && i < a.size(); i++) v[i] = a.get(i).getAsInt();
                return v;
            }
            if (e.isJsonPrimitive()) return parseVersion(e.getAsString());
        } catch (Throwable ignored) {}
        return null;
    }

    private static JsonArray array(int[] v) {
        JsonArray a = new JsonArray();
        for (int i : v) a.add(i);
        return a;
    }

    private static int compare(int[] a, int[] b) {
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        return 0;
    }
}
