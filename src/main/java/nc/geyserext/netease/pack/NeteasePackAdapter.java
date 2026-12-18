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

    /**
     * Packs whose ui/ folder is dropped for NetEase clients (-DGeyserNetease.PackStripUi, comma-separated UUID
     * prefixes; "all" = every pack, "none" = keep). NetEase's HUD/scoreboard JSON UI differs from vanilla, and
     * overrides written for vanilla (Geyser's integrated pack edits hud_screen/scoreboards) break the sidebar
     * and boss bar there. Default: Geyser's integrated pack only.
     */
    public static final String STRIP_UI_RAW = System.getProperty("GeyserNetease.PackStripUi", "2254393d").trim().toLowerCase(Locale.ROOT);

    /**
     * Extra files to drop for NetEase clients: comma-separated "uuidPrefix:pathPrefix" (path inside the pack,
     * e.g. "33373de8:textures/ui/boss" or "*:textures/ui/boss_bar"). -DGeyserNetease.PackStripPaths
     */
    public static final String STRIP_PATHS_RAW = System.getProperty("GeyserNetease.PackStripPaths", "").trim();

    static List<String> stripPathsFor(String id) {
        List<String> out = new ArrayList<>();
        String s = id.toLowerCase(Locale.ROOT);
        for (String rule : STRIP_PATHS_RAW.split(",")) {
            rule = rule.trim();
            int c = rule.indexOf(':');
            if (c <= 0 || c == rule.length() - 1) continue;
            String pre = rule.substring(0, c).trim().toLowerCase(Locale.ROOT);
            if (pre.equals("*") || s.startsWith(pre)) out.add(rule.substring(c + 1).trim().replaceFirst("^/+", ""));
        }
        return out;
    }

    static boolean stripUi(String id) {
        if (STRIP_UI_RAW.isEmpty() || STRIP_UI_RAW.equals("none") || STRIP_UI_RAW.equals("false")) return false;
        if (STRIP_UI_RAW.equals("all")) return true;
        String s = id.toLowerCase(Locale.ROOT);
        for (String p : STRIP_UI_RAW.split(",")) { p = p.trim(); if (!p.isEmpty() && s.startsWith(p)) return true; }
        return false;
    }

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
            key = holder.uuid() + "_" + holder.version() + "_" + HexFormat.of().formatHex(codec.sha256()) + "_" + Arrays.toString(client) + "_b" + BUMP + "_u" + STRIP_UI_RAW + "_p" + STRIP_PATHS_RAW;
        } catch (Throwable t) {
            key = holder.uuid() + "_" + holder.version() + "_" + Arrays.toString(client) + "_b" + BUMP + "_u" + STRIP_UI_RAW + "_p" + STRIP_PATHS_RAW;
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

    /** Files whose path inside the pack is longer than this are renamed for NetEase (-DGeyserNetease.PackMaxPath, 0 = off). */
    public static final int MAX_PATH = Integer.getInteger("GeyserNetease.PackMaxPath", 64);

    private static String extOf(String fileName) {
        if (fileName.endsWith(".texture_set.json")) return ".texture_set.json";
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(dot) : "";
    }

    private static boolean isText(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".json") || n.endsWith(".material") || n.endsWith(".lang");
    }

    private static byte[] patchZip(byte[] zip, int[] client, String id) throws IOException {
        // read everything first: renaming needs the whole file list before any JSON is rewritten
        LinkedHashMap<String, byte[]> files = new LinkedHashMap<>();
        Map<String, Long> times = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                if (files.containsKey(e.getName())) continue;
                files.put(e.getName(), e.isDirectory() ? null : in.readAllBytes());
                if (e.getTime() > 0) times.put(e.getName(), e.getTime());
            }
        }
        boolean changed = false;

        // pack root: "" or "folder/" when the manifest sits in one top-level folder
        String root = "";
        for (String n : files.keySet()) {
            if (n.matches("[^/]+/manifest\\.json") && !files.containsKey("manifest.json")) { root = n.substring(0, n.indexOf('/') + 1); break; }
        }

        // 0) UI overrides: vanilla JSON UI edits break NetEase's own HUD (scoreboard sidebar, boss bar)
        {
            List<String> ui = new ArrayList<>();
            for (String n : files.keySet()) if (n.startsWith(root + "ui/") && !n.equals(root + "ui/")) ui.add(n);
            if (!ui.isEmpty()) {
                if (stripUi(id)) {
                    for (String n : ui) files.remove(n);
                    files.remove(root + "ui/");
                    changed = true;
                    NeteaseExtension.LOG.info("[GeyserNetease] 资源包适配 " + id + ": 去掉 " + ui.size() + " 个 ui/ 界面文件（网易 HUD 与原版不同，PackStripUi）");
                } else {
                    NeteaseExtension.LOG.info("[GeyserNetease] 资源包 " + id + " 含 " + ui.size() + " 个 ui/ 界面文件；若网易端计分板/Boss 栏异常，可加入 -DGeyserNetease.PackStripUi");
                }
            }
        }

        // 0b) HUD texture overrides (boss bar, scoreboard, hotbar...) are logged so a pack that hides them is easy to spot
        {
            List<String> hud = new ArrayList<>();
            for (String n : files.keySet()) {
                if (files.get(n) == null || !n.startsWith(root + "textures/ui/")) continue;
                String low = n.toLowerCase(Locale.ROOT);
                if (low.contains("boss") || low.contains("progress_bar") || low.contains("scoreboard") || low.contains("sidebar")) hud.add(n.substring(root.length()));
            }
            if (!hud.isEmpty()) {
                NeteaseExtension.LOG.info("[GeyserNetease] 资源包 " + id + " 覆盖了 HUD 贴图: " + String.join(", ", hud.subList(0, Math.min(12, hud.size())))
                        + (hud.size() > 12 ? " …共 " + hud.size() + " 个" : "") + "（可用 -DGeyserNetease.PackStripPaths=" + id.substring(0, 8) + ":textures/ui/ 去掉）");
            }
            List<String> strip = stripPathsFor(id);
            if (!strip.isEmpty()) {
                int removed = 0;
                for (Iterator<String> it = files.keySet().iterator(); it.hasNext(); ) {
                    String n = it.next();
                    String rel = n.startsWith(root) ? n.substring(root.length()) : n;
                    for (String pfx : strip) if (!pfx.isEmpty() && rel.startsWith(pfx)) { it.remove(); removed++; break; }
                }
                if (removed > 0) {
                    changed = true;
                    NeteaseExtension.LOG.info("[GeyserNetease] 资源包适配 " + id + ": 按 PackStripPaths 去掉 " + removed + " 个文件 " + strip);
                }
            }
        }

        // 1) shorten long paths (NetEase/Bedrock rejects packs with paths over ~80 characters)
        Map<String, String> refs = new HashMap<>(); // old reference -> new reference (with and without extension)
        if (MAX_PATH > 0) {
            LinkedHashMap<String, byte[]> renamed = new LinkedHashMap<>();
            int count = 0;
            for (Map.Entry<String, byte[]> en : files.entrySet()) {
                String name = en.getKey();
                byte[] body = en.getValue();
                if (body == null) { // directory entries are optional in a zip; drop the long ones
                    if (name.length() - root.length() > MAX_PATH) { changed = true; continue; }
                    renamed.put(name, null); continue;
                }
                String rel = name.startsWith(root) ? name.substring(root.length()) : name;
                if (rel.length() <= MAX_PATH || !rel.contains("/")) { renamed.put(name, body); continue; }
                String fileName = rel.substring(rel.lastIndexOf('/') + 1);
                String ext = extOf(fileName);
                String noExt = rel.substring(0, rel.length() - ext.length());
                String top = rel.substring(0, rel.indexOf('/'));
                String hash;
                try {
                    byte[] d = MessageDigest.getInstance("SHA-1").digest(noExt.getBytes(StandardCharsets.UTF_8));
                    hash = HexFormat.of().formatHex(d).substring(0, 16);
                } catch (Exception ex) { hash = Integer.toHexString(noExt.hashCode()); }
                String newNoExt = top + "/ng/" + hash;
                String newRel = newNoExt + ext;
                refs.put(noExt, newNoExt);
                refs.put(rel, newRel);
                renamed.put(root + newRel, body);
                count++;
                changed = true;
            }
            if (count > 0) {
                NeteaseExtension.LOG.info("[GeyserNetease] 资源包适配 " + id + ": " + count + " 个文件路径超过 " + MAX_PATH + " 字符，已改短并同步改引用");
            }
            files = renamed;
        }

        // 2) rewrite references in text files (exact JSON string tokens only), 3) manifest patch
        ByteArrayOutputStream bos = new ByteArrayOutputStream(zip.length + 1024);
        int rewritten = 0;
        try (ZipOutputStream out = new ZipOutputStream(bos)) {
            for (Map.Entry<String, byte[]> en : files.entrySet()) {
                String name = en.getKey();
                byte[] body = en.getValue();
                if (body != null && name.equals(root + "manifest.json")) {
                    byte[] patched = patchManifest(body, client, id + ":" + name);
                    if (patched != body) { body = patched; changed = true; }
                } else if (body != null && !refs.isEmpty() && isText(name)) {
                    byte[] r = rewriteRefs(body, refs);
                    if (r != body) { body = r; rewritten++; }
                }
                ZipEntry ne = new ZipEntry(name);
                Long t = times.get(name);
                if (t != null) ne.setTime(t);
                out.putNextEntry(ne);
                if (body != null) out.write(body);
                out.closeEntry();
            }
        }
        if (rewritten > 0) NeteaseExtension.LOG.info("[GeyserNetease] 资源包适配 " + id + ": 改写了 " + rewritten + " 个文件里的路径引用");
        return changed || rewritten > 0 ? bos.toByteArray() : zip;
    }

    // Hand-written scanner: java.util.regex alternation recursion overflows the stack on long JSON strings (r10 StackOverflowError).
    static byte[] rewriteRefs(byte[] body, Map<String, String> refs) {
        String text = new String(body, StandardCharsets.UTF_8);
        StringBuilder sb = null;
        int n = text.length(), last = 0, i = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c != '"') { i++; continue; }
            int j = i + 1;
            while (j < n) {
                char d = text.charAt(j);
                if (d == '\\') { j += 2; continue; }
                if (d == '"') break;
                j++;
            }
            if (j >= n) break;
            String raw = text.substring(i + 1, j);
            if (raw.length() <= 4096) {
                String v = raw.replace("\\/", "/");
                String lead = v.startsWith("./") ? "./" : (v.startsWith("/") ? "/" : "");
                String rep = refs.get(v.substring(lead.length()));
                if (rep != null) {
                    if (sb == null) sb = new StringBuilder(n + 64);
                    sb.append(text, last, i).append('"').append(lead).append(rep).append('"');
                    last = j + 1;
                }
            }
            i = j + 1;
        }
        if (sb == null) return body;
        sb.append(text, last, n);
        return sb.toString().getBytes(StandardCharsets.UTF_8);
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
