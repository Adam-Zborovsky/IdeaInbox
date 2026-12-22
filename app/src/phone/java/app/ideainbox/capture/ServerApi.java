package app.ideainbox.capture;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

final class ServerApi {
    static final class StatusReport {
        final boolean ok;
        final String message;
        final long latencyMs;
        final int captures;
        final int unprocessed;
        final int openCards;
        final int clarifications;

        StatusReport(boolean ok, String message, long latencyMs,
                     int captures, int unprocessed, int openCards, int clarifications) {
            this.ok = ok;
            this.message = message;
            this.latencyMs = latencyMs;
            this.captures = captures;
            this.unprocessed = unprocessed;
            this.openCards = openCards;
            this.clarifications = clarifications;
        }
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > maxBytes) {
                throw new IOException("Response exceeded limit");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static JSONObject requestJson(String method, String url, String token, JSONObject body) throws Exception {
        HttpsURLConnection h = (HttpsURLConnection) new URL(url).openConnection();
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(12000);
            h.setReadTimeout(25000);
            h.setRequestMethod(method);
            h.setRequestProperty("Authorization", "Bearer " + token);
            h.setRequestProperty("Accept", "application/json");
            if (body != null) {
                byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
                h.setDoOutput(true);
                h.setFixedLengthStreamingMode(payload.length);
                h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = h.getOutputStream()) {
                    os.write(payload);
                }
            } else if ("POST".equals(method)) {
                h.setDoOutput(true);
                h.setFixedLengthStreamingMode(2);
                h.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = h.getOutputStream()) {
                    os.write("{}".getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = h.getResponseCode();
            InputStream stream = (code >= 200 && code < 300) ? h.getInputStream() : h.getErrorStream();
            String raw = stream != null
                    ? new String(readLimited(stream, 2 * 1024 * 1024), StandardCharsets.UTF_8)
                    : "{}";
            JSONObject parsed = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (code < 200 || code >= 300) {
                String err = parsed.optString("error", "HTTP " + code);
                throw new IOException(err + " (HTTP " + code + ")");
            }
            return parsed;
        } finally {
            h.disconnect();
        }
    }

    static StatusReport testConnection(Context c, String customBase, String customToken) {
        long t0 = System.currentTimeMillis();
        try {
            String base;
            String token;
            if (customBase != null && !customBase.isEmpty() && customToken != null && !customToken.isEmpty()) {
                Vault.validateBaseUrl(customBase);
                base = customBase.replaceFirst("/+$", "");
                token = customToken;
            } else if (Vault.hasConfig(c)) {
                String[] saved = Vault.read(c);
                base = (customBase != null && !customBase.isEmpty())
                        ? customBase.replaceFirst("/+$", "")
                        : saved[0];
                Vault.validateBaseUrl(base);
                token = saved[1];
            } else {
                return new StatusReport(false, "Enter HTTPS URL and token first", 0, 0, 0, 0, 0);
            }
            JSONObject res = requestJson("GET", base + "/v1/status", token, null);
            long elapsed = System.currentTimeMillis() - t0;
            JSONObject counts = res.optJSONObject("counts");
            int captures = counts != null ? counts.optInt("captures", 0) : 0;
            int unprocessed = counts != null ? counts.optInt("unprocessed", 0) : 0;
            int openCards = counts != null ? counts.optInt("open_cards", 0) : 0;
            int clarify = counts != null ? counts.optInt("clarifications", 0) : 0;
            return new StatusReport(
                    true,
                    "Connected (" + elapsed + " ms) · " + captures + " captures, " + openCards + " open cards",
                    elapsed, captures, unprocessed, openCards, clarify);
        } catch (Exception ex) {
            return new StatusReport(false, "Connection failed: " + ex.getMessage(),
                    System.currentTimeMillis() - t0, 0, 0, 0, 0);
        }
    }

    static String syncAll(Context c) throws Exception {
        if (!Vault.hasConfig(c)) {
            throw new IllegalStateException("Server not configured");
        }
        if (Vault.syncEnabled(c)) {
            Delivery.drainQueue(c, () -> false);
        }
        String[] cfg = Vault.read(c);
        JSONObject res = requestJson("GET", cfg[0] + "/v1/ideas?limit=200", cfg[1], null);
        JSONArray arr = res.optJSONArray("captures");
        if (arr != null) {
            InboxDb.get(c).mergeServerCaptures(c, arr);
        }
        InboxDb.get(c).reconcileLocalFiles(c);
        Vault.prefs(c).edit().putLong("last_sync_ms", System.currentTimeMillis()).apply();
        Delivery.message = "Synced";
        StateNotifier.notifyChanged(c);
        int count = arr != null ? arr.length() : 0;
        return "Synced " + count + " record" + (count == 1 ? "" : "s");
    }

    static void refreshCapture(Context c, String captureId) throws Exception {
        String[] cfg = Vault.read(c);
        JSONObject obj = requestJson("GET", cfg[0] + "/v1/ideas/" + captureId, cfg[1], null);
        InboxDb.get(c).mergeSingleCapture(c, obj);
        StateNotifier.notifyChanged(c);
    }

    static void retryTranscript(Context c, String captureId) throws Exception {
        String[] cfg = Vault.read(c);
        requestJson("POST", cfg[0] + "/v1/ideas/" + captureId + "/retry", cfg[1], null);
        refreshCapture(c, captureId);
    }

    static void cardAction(Context c, String cardId, String captureId, String action, String answerText)
            throws Exception {
        String[] cfg = Vault.read(c);
        JSONObject payload = null;
        if ("answer".equals(action)) {
            payload = new JSONObject();
            payload.put("answer", answerText);
        }
        requestJson("POST", cfg[0] + "/v1/cards/" + cardId + "/" + action, cfg[1], payload);
        refreshCapture(c, captureId);
    }

    static File ensureAudioFile(Context c, InboxDb.RecordingItem item) throws Exception {
        File existing = LocalArchive.findLocalAudio(c, item.id);
        if (existing != null && existing.exists()) {
            return existing;
        }
        if (!Vault.hasConfig(c)) {
            throw new IllegalStateException("Audio is not stored locally and server is not configured");
        }
        String[] cfg = Vault.read(c);
        File dest = LocalArchive.targetArchiveFile(c, item.capturedAtMs, item.source, item.id);
        File part = new File(LocalArchive.archiveDir(c), item.id + ".download.part");
        HttpsURLConnection h = (HttpsURLConnection) new URL(cfg[0] + "/v1/ideas/" + item.id + "/audio").openConnection();
        try {
            h.setInstanceFollowRedirects(false);
            h.setConnectTimeout(12000);
            h.setReadTimeout(30000);
            h.setRequestMethod("GET");
            h.setRequestProperty("Authorization", "Bearer " + cfg[1]);
            int code = h.getResponseCode();
            if (code != 200) {
                throw new IOException("Audio unavailable (HTTP " + code + ")");
            }
            try (InputStream in = h.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[8192];
                int total = 0, n;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > 10 * 1024 * 1024) throw new IOException("Audio exceeded 10 MiB");
                    out.write(buf, 0, n);
                }
                if (total == 0) throw new IOException("Empty audio response");
                out.getFD().sync();
            }
            if (dest.exists()) dest.delete();
            if (!part.renameTo(dest)) throw new IOException("Unable to cache downloaded audio");
            StateNotifier.notifyChanged(c);
            return dest;
        } finally {
            if (part.exists()) part.delete();
            h.disconnect();
        }
    }
}
