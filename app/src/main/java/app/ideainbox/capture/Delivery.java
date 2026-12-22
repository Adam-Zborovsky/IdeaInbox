package app.ideainbox.capture;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.time.Instant;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

public class Delivery extends JobService {
    static volatile String message = "";
    volatile boolean cancelled;

    static File[] queue(Context c) {
        File[] q = c.getFilesDir().listFiles((d, n) -> n.endsWith(".m4a"));
        return q == null ? new File[0] : q;
    }

    static boolean canDeliver(Context c) {
        if (Relay.watch(c)) {
            return Vault.prefs(c).getBoolean("relay", false);
        }
        return Vault.hasConfig(c) && Vault.syncEnabled(c);
    }

    static void schedule(Context c) {
        if (queue(c).length == 0 || !canDeliver(c)) return;
        JobScheduler s = c.getSystemService(JobScheduler.class);
        if (s == null) return;
        JobInfo.Builder job = new JobInfo.Builder(31, new ComponentName(c, Delivery.class))
                .setPersisted(true)
                .setBackoffCriteria(60000, JobInfo.BACKOFF_POLICY_EXPONENTIAL);
        if (Relay.watch(c)) {
            job.setMinimumLatency(1);
        } else {
            job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        }
        int result = s.schedule(job.build());
        if (result == JobScheduler.RESULT_FAILURE) {
            message = "Retry from setup";
        }
    }

    public boolean onStopJob(JobParameters p) {
        cancelled = true;
        return true;
    }

    public boolean onStartJob(JobParameters p) {
        cancelled = false;
        new Thread(() -> {
            boolean retry = drainQueue(this, () -> cancelled);
            if (!cancelled) jobFinished(p, retry);
        }, "idea-upload").start();
        return true;
    }

    interface CancelCheck {
        boolean isCancelled();
    }

    static boolean drainQueue(Context ctx, CancelCheck cancelCheck) {
        if (!canDeliver(ctx)) return false;
        boolean retry = false;
        try {
            String[] config = Relay.watch(ctx) ? null : Vault.read(ctx);
            for (File f : queue(ctx)) {
                if (cancelCheck.isCancelled()) return true;
                try {
                    if (Relay.watch(ctx)) {
                        Relay.send(ctx, f, false);
                        message = "Awaiting receipt";
                        retry = true;
                        continue;
                    }
                    int code = uploadFile(f, config);
                    if ((code == 200 || code == 201) && f.getName().startsWith("watch_")) {
                        Relay.send(ctx, f, true);
                    }
                    if (code == 200 || code == 201) {
                        if (!LocalArchive.retainAfterUpload(ctx, f) && f.exists()) {
                            retry = true;
                        }
                        message = "Server received";
                    } else if (code == 401 || code == 403) {
                        message = "Check setup";
                        break;
                    } else if (code == 409 || code == 413 || code == 415 || code == 422 || code == 400) {
                        message = "Retained · HTTP " + code;
                    } else {
                        retry = true;
                        message = "Retry pending";
                    }
                } catch (Exception ex) {
                    retry = true;
                    message = "Retry pending";
                }
            }
        } catch (Exception ex) {
            message = "Check setup";
        }
        StateNotifier.notifyChanged(ctx);
        return retry;
    }

    static int uploadFile(File f, String[] config) throws Exception {
        String[] parts = f.getName().replaceFirst("^watch_", "").replace(".m4a", "").split("_", 2);
        String id = UUID.fromString(parts[1]).toString();
        HttpsURLConnection h = (HttpsURLConnection) new URL(config[0] + "/v1/ideas/" + id).openConnection();
        try {
            h.setInstanceFollowRedirects(false);
            h.setDoOutput(true);
            h.setConnectTimeout(12000);
            h.setReadTimeout(25000);
            h.setRequestMethod("PUT");
            h.setFixedLengthStreamingMode(f.length());
            h.setRequestProperty("Authorization", "Bearer " + config[1]);
            h.setRequestProperty("Content-Type", "audio/mp4");
            h.setRequestProperty("X-Idea-Source", f.getName().startsWith("watch_") ? "watch" : "phone");
            h.setRequestProperty("X-Captured-At", Instant.ofEpochMilli(Long.parseLong(parts[0])).toString());
            try (InputStream in = new FileInputStream(f); OutputStream out = h.getOutputStream()) {
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) != -1) out.write(b, 0, n);
            }
            int code = h.getResponseCode();
            if (code != 200 && code != 201) return code;
            try (InputStream in = h.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                int b;
                while ((b = in.read()) != -1) {
                    if (body.size() >= 4096) throw new IOException();
                    body.write(b);
                }
                JSONObject obj = new JSONObject(body.toString("UTF-8"));
                if (!id.equals(obj.optString("id")) || !"received".equals(obj.optString("status"))) {
                    throw new IOException();
                }
            }
            return code;
        } finally {
            h.disconnect();
        }
    }
}
