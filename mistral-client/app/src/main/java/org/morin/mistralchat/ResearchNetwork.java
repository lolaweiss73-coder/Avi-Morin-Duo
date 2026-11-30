package org.morin.mistralchat;

import android.content.Context;
import android.util.Xml;
import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

final class ResearchNetwork {
    private static final long MAX_FILE = 2L * 1024 * 1024 * 1024;
    private static final long MAX_BATCH = 12L * 1024 * 1024 * 1024;
    private final Set<String> discoveredFeeds = new HashSet<>();
    interface Progress { void update(int complete, int failed, int total); }
    private final Context context;
    private final Progress progress;
    private long remaining = MAX_BATCH;

    ResearchNetwork(Context context, Progress progress) {
        this.context = context.getApplicationContext();
        this.progress = progress;
    }

    static File directory(Context context) throws IOException {
        File base = context.getExternalFilesDir(null);
        if (base == null) throw new IOException("Local storage unavailable");
        File dir = new File(base, "Research");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot open research storage");
        return dir;
    }

    private static HttpURLConnection connect(String address, long offset, String validator) throws Exception {
        for (int redirects = 0; redirects <= 5; redirects++) {
            URL url = ApiImportActivity.validate(address);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestProperty("User-Agent", "MistralResearch/1.5");
            connection.setRequestProperty("Accept-Encoding", "identity");
            if (offset > 0) {
                connection.setRequestProperty("Range", "bytes=" + offset + "-");
                connection.setRequestProperty("If-Range", validator);
            }
            boolean returnConnection = false;
            try {
                int status = connection.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Redirect without destination");
                    address = new URL(url, location).toString();
                    continue;
                }
                returnConnection = true;
                return connection;
            } finally {
                if (!returnConnection) connection.disconnect();
            }
        }
        throw new IOException("Too many redirects");
    }

    private static byte[] read(String url, int limit) throws Exception {
        HttpURLConnection connection = connect(url, 0, "");
        try {
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("HTTP " + status);
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if (out.size() + n > limit) throw new IOException("Response exceeds preview limit");
                    out.write(buffer, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }

    JSONObject findPodcasts(String query) throws Exception {
        String encoded = URLEncoder.encode(query.trim(), "UTF-8");
        String source = "https://itunes.apple.com/search?media=podcast&entity=podcast&country=IL&limit=8&term=" + encoded;
        JSONArray results = new JSONObject(new String(read(source, 524288), StandardCharsets.UTF_8)).getJSONArray("results");
        JSONArray feeds = new JSONArray();
        for (int i = 0; i < results.length(); i++) {
            JSONObject entry = results.getJSONObject(i);
            String feed = entry.optString("feedUrl");
            if (!feed.startsWith("https://")) continue;
            discoveredFeeds.add(feed);
            feeds.put(new JSONObject().put("title", entry.optString("collectionName"))
                .put("publisher", entry.optString("artistName")).put("feed", feed));
        }
        return new JSONObject().put("source", source).put("feeds", feeds);
    }

    JSONObject webSearch(String query) throws Exception {
        String url = "https://www.bing.com/search?format=rss&q=" + URLEncoder.encode(query.trim(), "UTF-8");
        XmlPullParser parser = xml(read(url, 524288));
        JSONArray results = new JSONArray();
        JSONObject item = null;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            String tag = parser.getName();
            if (event == XmlPullParser.START_TAG && "item".equals(tag)) item = new JSONObject();
            if (event == XmlPullParser.START_TAG && item != null &&
                ("title".equals(tag) || "link".equals(tag) || "description".equals(tag))) {
                item.put(tag, clip(parser.nextText(), 600));
            }
            if (event == XmlPullParser.END_TAG && "item".equals(tag) && item != null) {
                results.put(item);
                item = null;
                if (results.length() == 10) break;
            }
        }
        return new JSONObject().put("source", url).put("results", results);
    }

    JSONObject preview(String url) throws Exception {
        String content = new String(read(url, 2 * 1024 * 1024), StandardCharsets.UTF_8);
        return new JSONObject().put("source", url).put("preview", clip(content, 18000))
            .put("truncated", content.length() > 18000);
    }

    private static String clip(String text, int max) {
        return text.substring(0, Math.min(text.length(), max));
    }

    private static XmlPullParser xml(byte[] bytes) throws Exception {
        XmlPullParser parser = Xml.newPullParser();
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        parser.setInput(new ByteArrayInputStream(bytes), null);
        return parser;
    }

    JSONObject downloadPodcast(String feed) throws Exception {
        if (!discoveredFeeds.contains(feed)) throw new IOException("Find the publisher feed with podcast_search first");
        XmlPullParser parser = xml(read(feed, 8 * 1024 * 1024));
        Map<String, String> episodes = new LinkedHashMap<>();
        String title = null;
        String enclosure = null;
        boolean inItem = false;
        for (int event = parser.getEventType(); event != XmlPullParser.END_DOCUMENT; event = parser.next()) {
            String tag = parser.getName();
            if (event == XmlPullParser.START_TAG && "item".equals(tag)) {
                inItem = true;
                title = null;
                enclosure = null;
            } else if (inItem && event == XmlPullParser.START_TAG && "title".equals(tag)) {
                title = parser.nextText();
            } else if (inItem && event == XmlPullParser.START_TAG && "enclosure".equals(tag)) {
                String type = parser.getAttributeValue(null, "type");
                if ("audio/mpeg".equals(type) || "audio/mp3".equals(type)) enclosure = parser.getAttributeValue(null, "url");
            } else if (event == XmlPullParser.END_TAG && "item".equals(tag)) {
                if (enclosure != null && enclosure.startsWith("https://")) episodes.put(enclosure, title == null ? "Episode" : title);
                inItem = false;
            }
        }
        int complete = 0;
        int failed = 0;
        JSONArray errors = new JSONArray();
        for (Map.Entry<String, String> episode : episodes.entrySet()) {
            if (Thread.currentThread().isInterrupted()) break;
            try {
                download(episode.getKey(), episode.getValue(), ".mp3", true);
                complete++;
            } catch (Exception error) {
                failed++;
                if (errors.length() < 5) errors.put(episode.getValue() + ": " + error.getMessage());
                if (failed >= 5 && complete == 0) break;
            }
            progress.update(complete, failed, episodes.size());
        }
        return new JSONObject().put("feed", feed).put("found", episodes.size()).put("complete", complete)
            .put("failed", failed).put("unattempted", episodes.size() - complete - failed).put("errors", errors);
    }

    synchronized JSONObject download(String url, String title, String extension, boolean audio) throws Exception {
        if (!extension.matches("\\.[a-z0-9]{1,8}")) throw new IOException("Invalid file extension");
        String hash = android.util.Base64.encodeToString(MessageDigest.getInstance("SHA-256")
            .digest(url.getBytes(StandardCharsets.UTF_8)), android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
        String prefix = hash.substring(0, 24) + "-";
        File dir = directory(context);
        File[] matches = dir.listFiles(file -> file.getName().startsWith(prefix) && !file.getName().endsWith(".resume"));
        if (matches == null) throw new IOException("Cannot list research storage");
        String name = prefix + clip(title.replaceAll("[^\\p{L}\\p{N} _.-]", "_"), 55).trim() + extension;
        for (File match : matches) {
            String existing = match.getName();
            name = existing.endsWith(".part") ? existing.substring(0, existing.length() - 5) : existing;
            if (!existing.endsWith(".part")) break;
        }
        File target = new File(dir, name);
        if (!target.isFile()) {
            File partial = new File(target.getPath() + ".part");
            File metadata = new File(target.getPath() + ".resume");
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    transfer(url, partial, metadata, audio);
                    if (!partial.renameTo(target)) throw new IOException("Could not finalize download");
                    metadata.delete();
                    break;
                } catch (SocketTimeoutException | Retryable error) {
                    if (attempt == 2) throw error;
                    Thread.sleep(error instanceof Retryable ? ((Retryable) error).delay : 2000L * (attempt + 1));
                }
            }
        }
        return new JSONObject().put("file", target.getName()).put("bytes", target.length());
    }

    private void transfer(String url, File partial, File metadata, boolean audio) throws Exception {
        String validator = "";
        if (metadata.isFile()) {
            try (BufferedReader reader = new BufferedReader(new FileReader(metadata))) {
                String value = reader.readLine();
                if (value != null) validator = value;
            }
        }
        long offset = validator.isEmpty() ? 0 : partial.length();
        HttpURLConnection connection = connect(url, offset, validator);
        try {
            int status = connection.getResponseCode();
            if (status == 429 || status == 503) {
                String retry = connection.getHeaderField("Retry-After");
                long seconds = 3;
                if (retry != null) {
                    try { seconds = Long.parseLong(retry); }
                    catch (NumberFormatException error) { throw new IOException("HTTP " + status + "; retry later"); }
                }
                if (seconds > 30) throw new IOException("HTTP " + status + "; retry after " + seconds + " seconds");
                throw new Retryable("HTTP " + status, Math.max(1, seconds) * 1000);
            }
            if (status == 416 && offset > 0) {
                if (!metadata.delete()) throw new IOException("Could not reset interrupted transfer");
                throw new Retryable("Remote file size changed", 1);
            }
            if (status != 200 && status != 206) throw new IOException("HTTP " + status);
            String type = connection.getContentType();
            if (audio && (type == null || !(type.startsWith("audio/") || type.startsWith("application/octet-stream")))) {
                throw new IOException("Feed enclosure did not return audio");
            }
            long total = -1;
            if (status == 206) {
                String range = connection.getHeaderField("Content-Range");
                if (offset == 0 || range == null || !range.matches("bytes " + offset + "-[0-9]+/[0-9]+")) {
                    throw new IOException("Invalid resume response");
                }
                total = Long.parseLong(range.substring(range.lastIndexOf('/') + 1));
            } else {
                offset = 0;
                String length = connection.getHeaderField("Content-Length");
                if (length != null) total = Long.parseLong(length);
                // Clear stale bytes before recording the replacement validator.
                try (FileOutputStream ignored = new FileOutputStream(partial)) {}
                String etag = connection.getHeaderField("ETag");
                if (etag == null || etag.startsWith("W/")) etag = connection.getHeaderField("Last-Modified");
                try (FileWriter out = new FileWriter(metadata)) { if (etag != null) out.write(etag); }
            }
            if (total > MAX_FILE || total >= 0 && total - offset > remaining) throw new IOException("Download limit reached");
            if (total >= 0 && total - offset > partial.getParentFile().getUsableSpace()) throw new IOException("Insufficient storage");
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(partial, offset > 0)) {
                byte[] buffer = new byte[65536];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Download interrupted");
                    if (offset + n > MAX_FILE || n > remaining || total >= 0 && offset + n > total) {
                        throw new IOException("Download exceeds size limit");
                    }
                    out.write(buffer, 0, n);
                    offset += n;
                    remaining -= n;
                }
            }
            if (total >= 0 && offset != total) throw new Retryable("Incomplete download", 1500);
            if (offset == 0) throw new IOException("Empty response");
        } finally {
            connection.disconnect();
        }
    }

    private static final class Retryable extends IOException {
        final long delay;
        Retryable(String message, long delay) { super(message); this.delay = delay; }
    }
}
