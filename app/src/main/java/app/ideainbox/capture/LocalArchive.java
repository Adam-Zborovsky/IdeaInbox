package app.ideainbox.capture;

import android.content.Context;
import java.io.File;
import java.util.UUID;

final class LocalArchive {
    static final class ParsedFile {
        final String id;
        final String source;
        final long capturedAtMs;
        final File file;
        final boolean archived;

        ParsedFile(String id, String source, long capturedAtMs, File file, boolean archived) {
            this.id = id;
            this.source = source;
            this.capturedAtMs = capturedAtMs;
            this.file = file;
            this.archived = archived;
        }
    }

    static File archiveDir(Context c) {
        File dir = new File(c.getFilesDir(), "archive");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    static ParsedFile parsePending(File f) {
        try {
            String name = f.getName();
            if (!name.endsWith(".m4a")) return null;
            boolean fromWatch = name.startsWith("watch_");
            String body = (fromWatch ? name.substring(6) : name).replace(".m4a", "");
            String[] parts = body.split("_", 2);
            if (parts.length != 2) return null;
            long ts = Long.parseLong(parts[0]);
            String id = UUID.fromString(parts[1]).toString();
            return new ParsedFile(id, fromWatch ? "watch" : "phone", ts, f, false);
        } catch (Exception ex) {
            return null;
        }
    }

    static ParsedFile parseArchived(File f) {
        try {
            String name = f.getName();
            if (!name.endsWith(".m4a")) return null;
            String body = name.substring(0, name.length() - 4);
            String[] parts = body.split("_", 3);
            if (parts.length == 3) {
                long ts = Long.parseLong(parts[0]);
                String src = "watch".equals(parts[1]) ? "watch" : "phone";
                String id = UUID.fromString(parts[2]).toString();
                return new ParsedFile(id, src, ts, f, true);
            }
            return null;
        } catch (Exception ex) {
            return null;
        }
    }

    static File targetArchiveFile(Context c, long capturedAtMs, String source, String id) {
        String cleanSrc = "watch".equals(source) ? "watch" : "phone";
        return new File(archiveDir(c), capturedAtMs + "_" + cleanSrc + "_" + id + ".m4a");
    }

    static boolean retainAfterUpload(Context c, File pendingFile) {
        int retention = Vault.retentionDays(c);
        if (retention == 0) {
            return pendingFile.delete() || !pendingFile.exists();
        }
        ParsedFile parsed = parsePending(pendingFile);
        if (parsed == null) {
            return pendingFile.delete() || !pendingFile.exists();
        }
        File dest = targetArchiveFile(c, parsed.capturedAtMs, parsed.source, parsed.id);
        if (dest.exists()) {
            dest.delete();
        }
        boolean moved = pendingFile.renameTo(dest);
        pruneExpired(c);
        return moved || !pendingFile.exists();
    }

    static void pruneExpired(Context c) {
        int days = Vault.retentionDays(c);
        if (days < 0) return;
        File[] files = archiveDir(c).listFiles((d, n) -> n.endsWith(".m4a"));
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - (days * 86400_000L);
        for (File f : files) {
            if (days == 0) {
                f.delete();
            } else {
                ParsedFile pf = parseArchived(f);
                long ts = pf != null ? pf.capturedAtMs : f.lastModified();
                if (ts < cutoff) {
                    f.delete();
                }
            }
        }
    }

    static File findLocalAudio(Context c, String id) {
        for (File f : Delivery.queue(c)) {
            ParsedFile pf = parsePending(f);
            if (pf != null && pf.id.equals(id)) return f;
        }
        File[] archived = archiveDir(c).listFiles((d, n) -> n.endsWith("_" + id + ".m4a"));
        if (archived != null && archived.length > 0) {
            return archived[0];
        }
        return null;
    }

    static long archivedBytes(Context c) {
        File[] files = archiveDir(c).listFiles((d, n) -> n.endsWith(".m4a"));
        if (files == null) return 0L;
        long sum = 0L;
        for (File f : files) sum += f.length();
        return sum;
    }

    static int archivedCount(Context c) {
        File[] files = archiveDir(c).listFiles((d, n) -> n.endsWith(".m4a"));
        return files == null ? 0 : files.length;
    }

    static int clearAllArchived(Context c) {
        File[] files = archiveDir(c).listFiles((d, n) -> n.endsWith(".m4a"));
        if (files == null) return 0;
        int deleted = 0;
        for (File f : files) {
            if (f.delete()) deleted++;
        }
        return deleted;
    }
}
