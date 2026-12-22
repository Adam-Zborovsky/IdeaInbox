package app.ideainbox.capture;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.media.MediaMetadataRetriever;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

final class InboxDb extends SQLiteOpenHelper {
    private static InboxDb instance;

    static synchronized InboxDb get(Context c) {
        if (instance == null) {
            instance = new InboxDb(c.getApplicationContext());
        }
        return instance;
    }

    static final class CardItem {
        final String id;
        final String captureId;
        final String quote;
        final String title;
        final String mode;
        final String question;
        final String finding;
        final String plan;
        final String state;
        final boolean shared;
        long capturedAtMs;
        String source = "phone";

        CardItem(String id, String captureId, String quote, String title, String mode,
                 String question, String finding, String plan, String state, boolean shared) {
            this.id = id;
            this.captureId = captureId;
            this.quote = quote != null ? quote : "";
            this.title = title != null ? title : "";
            this.mode = mode != null ? mode : "investigate";
            this.question = question != null ? question : "";
            this.finding = finding != null ? finding : "";
            this.plan = plan != null ? plan : "";
            this.state = state != null ? state : "open";
            this.shared = shared;
        }

        boolean needsAnswer() {
            return "open".equals(state) && !question.trim().isEmpty();
        }
    }

    static final class RecordingItem {
        final String id;
        final String source;
        final long capturedAtMs;
        final String capturedAtIso;
        final long durationMs;
        final long audioBytes;
        final String syncStage;
        final String transcriptStatus;
        final String transcriptText;
        final String transcriptLang;
        final String errorKind;
        boolean hasLocalAudio;
        boolean isPendingUpload;
        final List<CardItem> cards = new ArrayList<>();

        RecordingItem(String id, String source, long capturedAtMs, String capturedAtIso,
                      long durationMs, long audioBytes, String syncStage,
                      String transcriptStatus, String transcriptText,
                      String transcriptLang, String errorKind) {
            this.id = id;
            this.source = source != null ? source : "phone";
            this.capturedAtMs = capturedAtMs;
            this.capturedAtIso = capturedAtIso != null ? capturedAtIso : "";
            this.durationMs = durationMs;
            this.audioBytes = audioBytes;
            this.syncStage = syncStage != null ? syncStage : "local_only";
            this.transcriptStatus = transcriptStatus != null ? transcriptStatus : "";
            this.transcriptText = transcriptText != null ? transcriptText : "";
            this.transcriptLang = transcriptLang != null ? transcriptLang : "";
            this.errorKind = errorKind != null ? errorKind : "";
        }

        String displayTitle() {
            if ("ignored".equals(syncStage)) {
                return "Accidental capture";
            }
            if (!cards.isEmpty()) {
                String first = cards.get(0).title.trim();
                if (!first.isEmpty()) {
                    return cards.size() > 1 ? first + " (+" + (cards.size() - 1) + ")" : first;
                }
            }
            String clean = transcriptText.trim();
            if (!clean.isEmpty()) {
                int dot = clean.indexOf('.');
                if (dot > 8 && dot < 68) return clean.substring(0, dot + 1);
                return clean.length() > 64 ? clean.substring(0, 62).trim() + "…" : clean;
            }
            return "watch".equals(source) ? "Watch voice capture" : "Phone voice capture";
        }
    }

    static final class Stats {
        int totalRecordings;
        int pendingUploads;
        int openCards;
        int clarificationsNeeded;
        int archivedAudioCount;
        long archivedAudioBytes;
    }

    private InboxDb(Context c) {
        super(c, "inbox_mobile.db", null, 1);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        ensureSchema(db);
    }

    private void ensureSchema(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS recordings ("
                + "id TEXT PRIMARY KEY,"
                + "source TEXT NOT NULL,"
                + "captured_at_ms INTEGER NOT NULL,"
                + "captured_at_iso TEXT,"
                + "duration_ms INTEGER NOT NULL DEFAULT 0,"
                + "audio_bytes INTEGER NOT NULL DEFAULT 0,"
                + "sync_stage TEXT NOT NULL,"
                + "transcript_status TEXT,"
                + "transcript_text TEXT,"
                + "transcript_lang TEXT,"
                + "error_kind TEXT,"
                + "updated_at_ms INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS cards ("
                + "id TEXT PRIMARY KEY,"
                + "capture_id TEXT NOT NULL,"
                + "quote TEXT,"
                + "title TEXT,"
                + "mode TEXT,"
                + "question TEXT,"
                + "finding TEXT,"
                + "plan TEXT,"
                + "state TEXT,"
                + "shared INTEGER NOT NULL DEFAULT 0,"
                + "sort_order INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_recordings_captured ON recordings(captured_at_ms DESC)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_cards_capture ON cards(capture_id, sort_order)");
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        ensureSchema(db);
    }

    private static long probeDurationMs(File f) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            String val = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return val != null ? Math.max(0L, Long.parseLong(val)) : 0L;
        } catch (Exception ex) {
            return 0L;
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    synchronized void reconcileLocalFiles(Context c) {
        SQLiteDatabase db = getWritableDatabase();
        ensureSchema(db);
        boolean canSync = Delivery.canDeliver(c);

        List<LocalArchive.ParsedFile> found = new ArrayList<>();
        Set<String> pendingIds = new HashSet<>();
        for (File f : Delivery.queue(c)) {
            LocalArchive.ParsedFile pf = LocalArchive.parsePending(f);
            if (pf != null) {
                found.add(pf);
                pendingIds.add(pf.id);
            }
        }
        File[] archived = LocalArchive.archiveDir(c).listFiles((d, n) -> n.endsWith(".m4a"));
        if (archived != null) {
            for (File f : archived) {
                LocalArchive.ParsedFile pf = LocalArchive.parseArchived(f);
                if (pf != null && !pendingIds.contains(pf.id)) {
                    found.add(pf);
                }
            }
        }

        db.beginTransaction();
        try {
            for (LocalArchive.ParsedFile pf : found) {
                long existingDuration = 0L;
                String existingStage = null;
                try (Cursor cur = db.rawQuery(
                        "SELECT duration_ms, sync_stage FROM recordings WHERE id = ?",
                        new String[]{pf.id})) {
                    if (cur.moveToFirst()) {
                        existingDuration = cur.getLong(0);
                        existingStage = cur.getString(1);
                    }
                }
                long dur = existingDuration > 0 ? existingDuration : probeDurationMs(pf.file);
                String targetStage;
                if (!pf.archived) {
                    targetStage = canSync ? "queued" : "local_only";
                } else if (existingStage == null || "local_only".equals(existingStage) || "queued".equals(existingStage)) {
                    targetStage = "uploaded";
                } else {
                    targetStage = existingStage;
                }

                if (existingStage == null) {
                    ContentValues cv = new ContentValues();
                    cv.put("id", pf.id);
                    cv.put("source", pf.source);
                    cv.put("captured_at_ms", pf.capturedAtMs);
                    cv.put("captured_at_iso", Instant.ofEpochMilli(pf.capturedAtMs).toString());
                    cv.put("duration_ms", dur);
                    cv.put("audio_bytes", pf.file.length());
                    cv.put("sync_stage", targetStage);
                    cv.put("updated_at_ms", System.currentTimeMillis());
                    db.insert("recordings", null, cv);
                } else {
                    ContentValues cv = new ContentValues();
                    if (dur > 0 && existingDuration == 0) cv.put("duration_ms", dur);
                    cv.put("audio_bytes", pf.file.length());
                    cv.put("sync_stage", targetStage);
                    db.update("recordings", cv, "id = ?", new String[]{pf.id});
                }
            }

            // Update any stale queued/local_only status if sync setting toggled or upload completed
            try (Cursor cur = db.rawQuery(
                    "SELECT id, sync_stage FROM recordings WHERE sync_stage IN ('local_only', 'queued')", null)) {
                while (cur.moveToNext()) {
                    String id = cur.getString(0);
                    String stage = cur.getString(1);
                    if (!pendingIds.contains(id)) {
                        ContentValues cv = new ContentValues();
                        cv.put("sync_stage", "uploaded");
                        db.update("recordings", cv, "id = ?", new String[]{id});
                    } else {
                        String desired = canSync ? "queued" : "local_only";
                        if (!desired.equals(stage)) {
                            ContentValues cv = new ContentValues();
                            cv.put("sync_stage", desired);
                            db.update("recordings", cv, "id = ?", new String[]{id});
                        }
                    }
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized void mergeServerCaptures(Context c, JSONArray captures) {
        SQLiteDatabase db = getWritableDatabase();
        ensureSchema(db);
        db.beginTransaction();
        try {
            for (int i = 0; i < captures.length(); i++) {
                JSONObject obj = captures.optJSONObject(i);
                if (obj == null) continue;
                mergeSingleCaptureLocked(c, db, obj);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    synchronized void mergeSingleCapture(Context c, JSONObject obj) {
        SQLiteDatabase db = getWritableDatabase();
        ensureSchema(db);
        db.beginTransaction();
        try {
            mergeSingleCaptureLocked(c, db, obj);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private void mergeSingleCaptureLocked(Context c, SQLiteDatabase db, JSONObject obj) {
        String id = obj.optString("id", "");
        if (id.isEmpty()) return;
        String source = obj.optString("source", "phone");
        String iso = obj.optString("captured_at", "");
        long tsMs = System.currentTimeMillis();
        try {
            if (!iso.isEmpty()) tsMs = Instant.parse(iso).toEpochMilli();
        } catch (Exception ignored) {
        }
        long existingDur = 0L;
        try (Cursor cur = db.rawQuery("SELECT duration_ms, captured_at_ms FROM recordings WHERE id = ?", new String[]{id})) {
            if (cur.moveToFirst()) {
                existingDur = cur.getLong(0);
                if (cur.getLong(1) > 0) tsMs = cur.getLong(1);
            }
        }
        if (existingDur == 0L) {
            File local = LocalArchive.findLocalAudio(c, id);
            if (local != null) existingDur = probeDurationMs(local);
        }

        String stage = obj.optString("stage", "received");
        long audioBytes = obj.optLong("audio_bytes", 0L);
        JSONObject tr = obj.optJSONObject("transcript");
        String tStatus = tr != null ? tr.optString("status", "") : "";
        String tText = tr != null ? tr.optString("text", "") : "";
        String tLang = (tr != null && !tr.isNull("language")) ? tr.optString("language", "") : "";
        String tErr = (tr != null && !tr.isNull("error_kind")) ? tr.optString("error_kind", "") : "";

        ContentValues cv = new ContentValues();
        cv.put("id", id);
        cv.put("source", source);
        cv.put("captured_at_ms", tsMs);
        cv.put("captured_at_iso", iso);
        cv.put("duration_ms", existingDur);
        cv.put("audio_bytes", audioBytes);
        cv.put("sync_stage", stage);
        cv.put("transcript_status", tStatus);
        cv.put("transcript_text", tText);
        cv.put("transcript_lang", tLang);
        cv.put("error_kind", tErr);
        cv.put("updated_at_ms", System.currentTimeMillis());
        db.insertWithOnConflict("recordings", null, cv, SQLiteDatabase.CONFLICT_REPLACE);

        db.delete("cards", "capture_id = ?", new String[]{id});
        JSONArray cards = obj.optJSONArray("cards");
        if (cards != null) {
            for (int k = 0; k < cards.length(); k++) {
                JSONObject card = cards.optJSONObject(k);
                if (card == null) continue;
                String cardId = card.optString("id", "");
                if (cardId.isEmpty()) continue;
                ContentValues ccv = new ContentValues();
                ccv.put("id", cardId);
                ccv.put("capture_id", id);
                ccv.put("quote", card.optString("quote", ""));
                ccv.put("title", card.optString("title", ""));
                ccv.put("mode", card.optString("mode", "investigate"));
                ccv.put("question", card.optString("question", ""));
                ccv.put("finding", card.optString("finding", ""));
                ccv.put("plan", card.optString("plan", ""));
                ccv.put("state", card.optString("state", "open"));
                ccv.put("shared", card.optBoolean("shared", false) ? 1 : 0);
                ccv.put("sort_order", k);
                db.insertWithOnConflict("cards", null, ccv, SQLiteDatabase.CONFLICT_REPLACE);
            }
        }
    }

    synchronized void updateDuration(String id, long durationMs) {
        if (durationMs <= 0) return;
        SQLiteDatabase db = getWritableDatabase();
        ensureSchema(db);
        ContentValues cv = new ContentValues();
        cv.put("duration_ms", durationMs);
        db.update("recordings", cv, "id = ?", new String[]{id});
    }

    synchronized void deleteLocalRecordCompletely(Context c, String id) {
        File local = LocalArchive.findLocalAudio(c, id);
        if (local != null) local.delete();
        SQLiteDatabase db = getWritableDatabase();
        ensureSchema(db);
        db.delete("cards", "capture_id = ?", new String[]{id});
        db.delete("recordings", "id = ?", new String[]{id});
    }

    synchronized List<RecordingItem> listRecordings(Context c, String query, String filter) {
        reconcileLocalFiles(c);
        SQLiteDatabase db = getReadableDatabase();
        Set<String> pendingIds = new HashSet<>();
        for (File f : Delivery.queue(c)) {
            LocalArchive.ParsedFile pf = LocalArchive.parsePending(f);
            if (pf != null) pendingIds.add(pf.id);
        }

        Map<String, List<CardItem>> cardsMap = new HashMap<>();
        try (Cursor cc = db.rawQuery(
                "SELECT id, capture_id, quote, title, mode, question, finding, plan, state, shared "
                        + "FROM cards ORDER BY sort_order ASC", null)) {
            while (cc.moveToNext()) {
                CardItem ci = new CardItem(
                        cc.getString(0), cc.getString(1), cc.getString(2), cc.getString(3),
                        cc.getString(4), cc.getString(5), cc.getString(6), cc.getString(7),
                        cc.getString(8), cc.getInt(9) != 0);
                cardsMap.computeIfAbsent(ci.captureId, k -> new ArrayList<>()).add(ci);
            }
        }

        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<RecordingItem> out = new ArrayList<>();
        try (Cursor cur = db.rawQuery(
                "SELECT id, source, captured_at_ms, captured_at_iso, duration_ms, audio_bytes, "
                        + "sync_stage, transcript_status, transcript_text, transcript_lang, error_kind "
                        + "FROM recordings ORDER BY captured_at_ms DESC", null)) {
            while (cur.moveToNext()) {
                RecordingItem item = new RecordingItem(
                        cur.getString(0), cur.getString(1), cur.getLong(2), cur.getString(3),
                        cur.getLong(4), cur.getLong(5), cur.getString(6), cur.getString(7),
                        cur.getString(8), cur.getString(9), cur.getString(10));
                item.isPendingUpload = pendingIds.contains(item.id);
                item.hasLocalAudio = LocalArchive.findLocalAudio(c, item.id) != null;
                List<CardItem> attached = cardsMap.get(item.id);
                if (attached != null) {
                    for (CardItem ci : attached) {
                        ci.capturedAtMs = item.capturedAtMs;
                        ci.source = item.source;
                        item.cards.add(ci);
                    }
                }
                if (!matchesRecordingFilter(item, filter)) continue;
                if (!qLower.isEmpty() && !matchesRecordingSearch(item, qLower)) continue;
                out.add(item);
            }
        }
        return out;
    }

    private static boolean matchesRecordingFilter(RecordingItem item, String filter) {
        if (filter == null || "all".equals(filter)) return true;
        switch (filter) {
            case "watch":
                return "watch".equals(item.source);
            case "phone":
                return "phone".equals(item.source);
            case "pending":
                return item.isPendingUpload || "local_only".equals(item.syncStage) || "queued".equals(item.syncStage);
            case "ready":
                return "transcribed".equals(item.syncStage) || "interpreted".equals(item.syncStage);
            case "attention":
                if ("failed".equals(item.syncStage) || "needs_review".equals(item.syncStage)) return true;
                for (CardItem ci : item.cards) {
                    if (ci.needsAnswer()) return true;
                }
                return false;
            default:
                return true;
        }
    }

    private static boolean matchesRecordingSearch(RecordingItem item, String qLower) {
        if (item.transcriptText.toLowerCase(Locale.ROOT).contains(qLower)) return true;
        if (item.id.toLowerCase(Locale.ROOT).contains(qLower)) return true;
        for (CardItem ci : item.cards) {
            if (ci.title.toLowerCase(Locale.ROOT).contains(qLower)
                    || ci.quote.toLowerCase(Locale.ROOT).contains(qLower)
                    || ci.finding.toLowerCase(Locale.ROOT).contains(qLower)
                    || ci.plan.toLowerCase(Locale.ROOT).contains(qLower)
                    || ci.question.toLowerCase(Locale.ROOT).contains(qLower)) {
                return true;
            }
        }
        return false;
    }

    synchronized RecordingItem getRecording(Context c, String id) {
        for (RecordingItem item : listRecordings(c, "", "all")) {
            if (item.id.equals(id)) return item;
        }
        return null;
    }

    synchronized List<CardItem> listCards(Context c, String query, String filter) {
        List<RecordingItem> recs = listRecordings(c, "", "all");
        String qLower = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<CardItem> out = new ArrayList<>();
        for (RecordingItem rec : recs) {
            for (CardItem ci : rec.cards) {
                if (!matchesCardFilter(ci, filter)) continue;
                if (!qLower.isEmpty()) {
                    boolean hit = ci.title.toLowerCase(Locale.ROOT).contains(qLower)
                            || ci.quote.toLowerCase(Locale.ROOT).contains(qLower)
                            || ci.finding.toLowerCase(Locale.ROOT).contains(qLower)
                            || ci.plan.toLowerCase(Locale.ROOT).contains(qLower)
                            || ci.question.toLowerCase(Locale.ROOT).contains(qLower);
                    if (!hit) continue;
                }
                out.add(ci);
            }
        }
        // Put cards needing clarification at top of open views
        if ("open".equals(filter) || filter == null) {
            out.sort((a, b) -> {
                if (a.needsAnswer() != b.needsAnswer()) return a.needsAnswer() ? -1 : 1;
                return Long.compare(b.capturedAtMs, a.capturedAtMs);
            });
        }
        return out;
    }

    private static boolean matchesCardFilter(CardItem ci, String filter) {
        if (filter == null || "open".equals(filter)) {
            return "open".equals(ci.state) || "revisit".equals(ci.state);
        }
        switch (filter) {
            case "clarify":
                return ci.needsAnswer() || "revisit".equals(ci.state);
            case "research":
                return !"archived".equals(ci.state) && "research".equals(ci.mode);
            case "shared":
                return ci.shared && "open".equals(ci.state);
            case "archived":
                return "archived".equals(ci.state);
            default:
                return true;
        }
    }

    synchronized Stats getStats(Context c) {
        reconcileLocalFiles(c);
        Stats s = new Stats();
        s.pendingUploads = Delivery.queue(c).length;
        s.archivedAudioCount = LocalArchive.archivedCount(c);
        s.archivedAudioBytes = LocalArchive.archivedBytes(c);
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor cur = db.rawQuery("SELECT COUNT(*) FROM recordings", null)) {
            if (cur.moveToFirst()) s.totalRecordings = cur.getInt(0);
        }
        try (Cursor cur = db.rawQuery("SELECT COUNT(*) FROM cards WHERE state IN ('open', 'revisit')", null)) {
            if (cur.moveToFirst()) s.openCards = cur.getInt(0);
        }
        try (Cursor cur = db.rawQuery(
                "SELECT COUNT(*) FROM cards WHERE state = 'open' AND TRIM(COALESCE(question, '')) <> ''", null)) {
            if (cur.moveToFirst()) s.clarificationsNeeded = cur.getInt(0);
        }
        return s;
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        ensureSchema(db);
    }
}
