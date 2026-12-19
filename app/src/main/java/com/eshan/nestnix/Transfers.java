package com.eshan.nestnix;

import java.util.ArrayList;
import java.util.List;

/**
 * In-process registry of file transfers (uploads, offline/export
 * downloads, auto-backup uploads) so the Transfers screen can show
 * live speed/ETA and pause/resume/cancel per item. Entries are
 * created by MainActivity/AutoBackup and updated from TDLib file
 * updates. Pause/resume/cancel actions are supplied by the owner,
 * which knows how to stop/restart that specific transfer.
 */
public class Transfers {
    public static final int ACTIVE = 0, QUEUED = 1, PAUSED = 2,
            DONE = 3, FAILED = 4, CANCELLED = 5;

    public static class Entry {
        public final long id;
        public String name;
        public String kind;          // upload | download | offline | backup
        public long total = 0;       // bytes, 0 = unknown
        public long done = 0;        // bytes transferred
        public double bps = 0;       // live speed
        public int state = ACTIVE;
        public int fileId = 0;       // TDLib file id when known
        public Runnable onPause, onResume, onCancel;
        long lastDone = 0, lastTime = 0;

        Entry(long id, String name, String kind, long total) {
            this.id = id; this.name = name; this.kind = kind; this.total = total;
        }
        public int percent() {
            return total > 0 ? (int) Math.min(100, done * 100 / total) : -1;
        }
        public long etaSeconds() {
            if (bps < 1024 || total <= 0 || done >= total) return 0;
            return (long) ((total - done) / bps);
        }
        public String stateLabel() {
            switch (state) {
                case ACTIVE: return "▶ চলছে";
                case QUEUED: return "⏳ Queue-তে";
                case PAUSED: return "⏸ Pause";
                case DONE: return "✅ শেষ";
                case FAILED: return "❌ Failed";
                default: return "⛔ Cancelled";
            }
        }
    }

    private static final List<Entry> LIST = new ArrayList<>();
    private static long nextId = 1;

    public static synchronized Entry add(String name, String kind, long total) {
        Entry e = new Entry(nextId++, name, kind, total);
        LIST.add(0, e);
        // Keep the list bounded; drop oldest finished entries.
        while (LIST.size() > 60) {
            Entry last = LIST.get(LIST.size() - 1);
            if (last.state == ACTIVE || last.state == QUEUED || last.state == PAUSED)
                break;
            LIST.remove(LIST.size() - 1);
        }
        return e;
    }
    public static synchronized List<Entry> all() {
        return new ArrayList<>(LIST);
    }
    public static synchronized Entry byFileId(int fileId) {
        if (fileId == 0) return null;
        for (Entry e : LIST)
            if (e.fileId == fileId && (e.state == ACTIVE || e.state == QUEUED))
                return e;
        return null;
    }
    /** Update progress; computes live speed from byte deltas. */
    public static void progress(Entry e, long doneBytes) {
        if (e == null) return;
        long now = System.currentTimeMillis();
        if (e.lastTime > 0 && now > e.lastTime && doneBytes > e.lastDone) {
            double inst = (doneBytes - e.lastDone) * 1000.0 / (now - e.lastTime);
            e.bps = e.bps == 0 ? inst : e.bps * 0.6 + inst * 0.4;
        }
        e.lastDone = doneBytes;
        e.lastTime = now;
        e.done = doneBytes;
        if (e.state == QUEUED) e.state = ACTIVE;
    }
    public static void finish(Entry e, int state) {
        if (e == null) return;
        e.state = state;
        e.bps = 0;
        if (state == DONE && e.total > 0) e.done = e.total;
    }
    public static synchronized int activeCount() {
        int n = 0;
        for (Entry e : LIST)
            if (e.state == ACTIVE || e.state == QUEUED) n++;
        return n;
    }
    public static synchronized void clearFinished() {
        LIST.removeIf(e -> e.state == DONE || e.state == FAILED
                || e.state == CANCELLED);
    }
}
