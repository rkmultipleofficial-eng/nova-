package com.bulbuli.browser.engine;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Own on-device store for history, bookmarks, downloads, site-permission
 * decisions and the tab session. Plain JSON in the app's private files
 * directory; nothing leaves the phone. Incognito data is never written here.
 */
final class BrowserStore {

    static final class Entry {
        String url = "";
        String title = "";
        long time;
    }

    static final class Download {
        String name = "";
        String uri = "";      // content:// URI of the saved file
        String mime = "";
        String sourceUrl = "";
        long size;
        long time;
        String status = "downloading"; // downloading | done | failed
    }

    static final class SavedTab {
        String url = "";
        String title = "";
        String state = "";    // GeckoSession.SessionState string, may be empty
        boolean desktop;
        boolean pinned;
    }

    private static final int HISTORY_CAP = 500;

    private final File file;
    /** Disk writes run here, never on the UI thread (slow-load fix). */
    private final ExecutorService writer =
            Executors.newSingleThreadExecutor();
    private boolean writeQueued;
    final List<Entry> history = new ArrayList<>();
    final List<Entry> bookmarks = new ArrayList<>();
    final List<Entry> readingList = new ArrayList<>();
    final List<Download> downloads = new ArrayList<>();
    /** key "origin|permission" -> Boolean allow. Non-private only. */
    final Map<String, Boolean> permissions = new HashMap<>();
    final List<SavedTab> savedTabs = new ArrayList<>();
    int savedCurrentTab = 0;
    /** Strict enhanced tracking protection; on unless the user turns it off. */
    boolean trackingStrict = true;

    BrowserStore(Context context) {
        file = new File(context.getFilesDir(), "browser_store.json");
        load();
    }

    // ------------------------------------------------------------ history

    synchronized void recordHistory(String url, String title) {
        if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) {
            return;
        }
        if (!history.isEmpty() && history.get(0).url.equals(url)) {
            Entry top = history.get(0);
            top.time = System.currentTimeMillis();
            if (title != null && !title.isEmpty()) top.title = title;
        } else {
            Entry e = new Entry();
            e.url = url;
            e.title = title == null ? "" : title;
            e.time = System.currentTimeMillis();
            history.add(0, e);
            while (history.size() > HISTORY_CAP) {
                history.remove(history.size() - 1);
            }
        }
        save();
    }

    synchronized void updateHistoryTitle(String url, String title) {
        if (url == null || title == null || title.isEmpty()) return;
        for (Entry e : history) {
            if (e.url.equals(url)) {
                if (!title.equals(e.title)) {
                    e.title = title;
                    save();
                }
                return;
            }
        }
    }

    synchronized boolean hasVisited(String url) {
        for (Entry e : history) {
            if (e.url.equals(url)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------- bookmarks

    synchronized boolean isBookmarked(String url) {
        if (url == null) return false;
        for (Entry e : bookmarks) {
            if (e.url.equals(url)) return true;
        }
        return false;
    }

    synchronized void addBookmark(String url, String title) {
        if (url == null || url.isEmpty() || isBookmarked(url)) return;
        Entry e = new Entry();
        e.url = url;
        e.title = title == null ? "" : title;
        e.time = System.currentTimeMillis();
        bookmarks.add(0, e);
        save();
    }

    synchronized void removeBookmark(String url) {
        bookmarks.removeIf(e -> e.url.equals(url));
        save();
    }

    // -------------------------------------------------------- reading list

    synchronized boolean isInReadingList(String url) {
        if (url == null) return false;
        for (Entry e : readingList) {
            if (e.url.equals(url)) return true;
        }
        return false;
    }

    synchronized void addToReadingList(String url, String title) {
        if (url == null || url.isEmpty() || isInReadingList(url)) return;
        Entry e = new Entry();
        e.url = url;
        e.title = title == null ? "" : title;
        e.time = System.currentTimeMillis();
        readingList.add(0, e);
        save();
    }

    synchronized void removeFromReadingList(String url) {
        readingList.removeIf(e -> e.url.equals(url));
        save();
    }

    synchronized void setTrackingStrict(boolean strict) {
        trackingStrict = strict;
        save();
    }

    // ---------------------------------------------------------- downloads

    synchronized void addDownload(Download d) {
        downloads.add(0, d);
        save();
    }

    synchronized void updateDownload(Download d) {
        save();
    }

    synchronized void removeDownload(Download d) {
        downloads.remove(d);
        save();
    }

    // --------------------------------------------------------- permissions

    synchronized Boolean permissionDecision(String key) {
        return permissions.get(key);
    }

    synchronized void setPermissionDecision(String key, boolean allow) {
        permissions.put(key, allow);
        save();
    }

    synchronized void clearPermissions() {
        permissions.clear();
        save();
    }

    // ------------------------------------------------------------- session

    synchronized void saveSession(List<SavedTab> tabs, int current) {
        savedTabs.clear();
        savedTabs.addAll(tabs);
        savedCurrentTab = current;
        save();
    }

    // --------------------------------------------------------- persistence

    private void load() {
        try {
            if (!file.exists()) return;
            byte[] bytes;
            try (FileInputStream in = new FileInputStream(file)) {
                bytes = in.readAllBytes();
            }
            JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            JSONArray h = root.optJSONArray("history");
            if (h != null) {
                for (int i = 0; i < h.length(); i++) {
                    JSONObject o = h.getJSONObject(i);
                    Entry e = new Entry();
                    e.url = o.optString("url");
                    e.title = o.optString("title");
                    e.time = o.optLong("time");
                    if (!e.url.isEmpty()) history.add(e);
                }
            }
            JSONArray b = root.optJSONArray("bookmarks");
            if (b != null) {
                for (int i = 0; i < b.length(); i++) {
                    JSONObject o = b.getJSONObject(i);
                    Entry e = new Entry();
                    e.url = o.optString("url");
                    e.title = o.optString("title");
                    e.time = o.optLong("time");
                    if (!e.url.isEmpty()) bookmarks.add(e);
                }
            }
            JSONArray r = root.optJSONArray("readingList");
            if (r != null) {
                for (int i = 0; i < r.length(); i++) {
                    JSONObject o = r.getJSONObject(i);
                    Entry e = new Entry();
                    e.url = o.optString("url");
                    e.title = o.optString("title");
                    e.time = o.optLong("time");
                    if (!e.url.isEmpty()) readingList.add(e);
                }
            }
            JSONArray d = root.optJSONArray("downloads");
            if (d != null) {
                for (int i = 0; i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    Download dl = new Download();
                    dl.name = o.optString("name");
                    dl.uri = o.optString("uri");
                    dl.mime = o.optString("mime");
                    dl.sourceUrl = o.optString("sourceUrl");
                    dl.size = o.optLong("size");
                    dl.time = o.optLong("time");
                    dl.status = o.optString("status", "done");
                    if ("downloading".equals(dl.status)) {
                        // App died mid-download; it did not finish.
                        dl.status = "failed";
                    }
                    downloads.add(dl);
                }
            }
            JSONObject p = root.optJSONObject("permissions");
            if (p != null) {
                JSONArray names = p.names();
                if (names != null) {
                    for (int i = 0; i < names.length(); i++) {
                        String key = names.getString(i);
                        permissions.put(key, p.optBoolean(key));
                    }
                }
            }
            JSONArray t = root.optJSONArray("tabs");
            if (t != null) {
                for (int i = 0; i < t.length(); i++) {
                    JSONObject o = t.getJSONObject(i);
                    SavedTab st = new SavedTab();
                    st.url = o.optString("url");
                    st.title = o.optString("title");
                    st.state = o.optString("state");
                    st.desktop = o.optBoolean("desktop");
                    st.pinned = o.optBoolean("pinned");
                    if (!st.url.isEmpty()) savedTabs.add(st);
                }
            }
            savedCurrentTab = root.optInt("currentTab", 0);
            trackingStrict = root.optBoolean("trackingStrict", true);
        } catch (Exception ignored) {
            // Corrupt store must not stop the browser from opening.
        }
    }

    /**
     * Queue a disk write in the background, coalescing bursts (page
     * load fires many history/session events; writing the whole JSON
     * synchronously for each one stalled the UI and slowed loading).
     */
    synchronized void save() {
        if (writeQueued) return;
        writeQueued = true;
        writer.execute(() -> {
            synchronized (BrowserStore.this) {
                writeQueued = false;
                writeNow();
            }
        });
    }

    /** Write immediately (app pausing); still off the caller's path. */
    synchronized void flush() {
        writer.execute(() -> {
            synchronized (BrowserStore.this) {
                writeQueued = false;
                writeNow();
            }
        });
    }

    private void writeNow() {
        try {
            JSONObject root = new JSONObject();
            JSONArray h = new JSONArray();
            for (Entry e : history) {
                h.put(new JSONObject().put("url", e.url)
                        .put("title", e.title).put("time", e.time));
            }
            root.put("history", h);
            JSONArray b = new JSONArray();
            for (Entry e : bookmarks) {
                b.put(new JSONObject().put("url", e.url)
                        .put("title", e.title).put("time", e.time));
            }
            root.put("bookmarks", b);
            JSONArray r = new JSONArray();
            for (Entry e : readingList) {
                r.put(new JSONObject().put("url", e.url)
                        .put("title", e.title).put("time", e.time));
            }
            root.put("readingList", r);
            JSONArray d = new JSONArray();
            for (Download dl : downloads) {
                d.put(new JSONObject().put("name", dl.name).put("uri", dl.uri)
                        .put("mime", dl.mime).put("sourceUrl", dl.sourceUrl)
                        .put("size", dl.size).put("time", dl.time)
                        .put("status", dl.status));
            }
            root.put("downloads", d);
            JSONObject p = new JSONObject();
            for (Map.Entry<String, Boolean> e : permissions.entrySet()) {
                p.put(e.getKey(), e.getValue());
            }
            root.put("permissions", p);
            JSONArray t = new JSONArray();
            for (SavedTab st : savedTabs) {
                t.put(new JSONObject().put("url", st.url).put("title", st.title)
                        .put("state", st.state).put("desktop", st.desktop)
                        .put("pinned", st.pinned));
            }
            root.put("tabs", t);
            root.put("currentTab", savedCurrentTab);
            root.put("trackingStrict", trackingStrict);

            File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(root.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
        } catch (Exception ignored) {
            // Best effort; browsing must continue even if the store fails.
        }
    }
}
