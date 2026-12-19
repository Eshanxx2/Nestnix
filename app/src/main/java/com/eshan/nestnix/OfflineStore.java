package com.eshan.nestnix;

import android.content.Context;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * In-app-only offline copies.
 *
 * Everything lives under getFilesDir()/offline — app-private internal
 * storage. It is never written to Downloads/ or MediaStore, so offline
 * files never appear in the phone gallery or any other app.
 */
public final class OfflineStore {
    public static class Entry {
        public String key;        // chatId_messageId
        public String name;
        public String kind;       // photo | video | audio | doc
        public long size;
        public int date;
        public String folderTitle;
        public String localName;  // file name inside offline dir
    }

    private OfflineStore() {}

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "offline");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static String key(long chatId, long messageId) {
        return chatId + "_" + messageId;
    }

    public static String localNameFor(String key, String name) {
        String safe = name == null ? "file" : name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.length() > 80) safe = safe.substring(safe.length() - 80);
        return key.replace('-', 'm') + "__" + safe;
    }

    private static File indexFile(Context ctx) {
        return new File(dir(ctx), "index.tsv");
    }

    public static synchronized List<Entry> list(Context ctx) {
        List<Entry> out = new ArrayList<>();
        File idx = indexFile(ctx);
        if (!idx.exists()) return out;
        try (BufferedReader r = new BufferedReader(new FileReader(idx))) {
            String line;
            while ((line = r.readLine()) != null) {
                String[] p = line.split("\t", -1);
                if (p.length < 7) continue;
                Entry e = new Entry();
                e.key = p[0];
                e.name = dec(p[1]);
                e.kind = p[2];
                e.size = parseLong(p[3]);
                e.date = (int) parseLong(p[4]);
                e.folderTitle = dec(p[5]);
                e.localName = p[6];
                // Drop index rows whose file vanished (e.g. storage cleared).
                if (new File(dir(ctx), e.localName).exists()) out.add(e);
            }
        } catch (Exception ignored) {}
        out.sort((a, b) -> Integer.compare(b.date, a.date));
        return out;
    }

    public static synchronized Entry get(Context ctx, String key) {
        for (Entry e : list(ctx)) if (e.key.equals(key)) return e;
        return null;
    }

    public static synchronized void put(Context ctx, Entry entry) {
        List<Entry> all = list(ctx);
        all.removeIf(e -> e.key.equals(entry.key));
        all.add(entry);
        save(ctx, all);
    }

    public static synchronized void remove(Context ctx, String key) {
        List<Entry> all = list(ctx);
        for (Entry e : all)
            if (e.key.equals(key)) {
                //noinspection ResultOfMethodCallIgnored
                new File(dir(ctx), e.localName).delete();
            }
        all.removeIf(e -> e.key.equals(key));
        save(ctx, all);
    }

    public static synchronized void clearAll(Context ctx) {
        for (Entry e : list(ctx)) {
            //noinspection ResultOfMethodCallIgnored
            new File(dir(ctx), e.localName).delete();
        }
        save(ctx, new ArrayList<>());
    }

    public static long totalSize(Context ctx) {
        long t = 0;
        for (Entry e : list(ctx)) {
            File f = new File(dir(ctx), e.localName);
            t += f.exists() ? f.length() : e.size;
        }
        return t;
    }

    public static File fileOf(Context ctx, Entry e) {
        return new File(dir(ctx), e.localName);
    }

    private static void save(Context ctx, List<Entry> all) {
        try (BufferedWriter w = new BufferedWriter(new FileWriter(indexFile(ctx)))) {
            for (Entry e : all) {
                w.write(e.key + "\t" + enc(e.name) + "\t" + e.kind + "\t" + e.size
                        + "\t" + e.date + "\t" + enc(e.folderTitle) + "\t" + e.localName);
                w.newLine();
            }
        } catch (Exception ignored) {}
    }

    private static String enc(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); }
        catch (Exception e) { return ""; }
    }
    private static String dec(String s) {
        try { return URLDecoder.decode(s, "UTF-8"); }
        catch (Exception e) { return s; }
    }
    private static long parseLong(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }
}
