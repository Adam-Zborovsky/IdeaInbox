package app.ideainbox.capture;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import java.io.File;
import java.util.UUID;

public class Recorder extends Service {
    static volatile boolean active;
    static volatile String status = "Ready";
    static long started;
    private static volatile MediaRecorder liveRef;
    private MediaRecorder recorder;
    private File draft;

    public IBinder onBind(Intent i) {
        return null;
    }

    static void buzz(Context c, int ms) {
        if (!Vault.hapticsEnabled(c)) return;
        Vibrator v = c.getSystemService(Vibrator.class);
        if (v != null && v.hasVibrator()) {
            v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
        }
    }

    static int currentAmplitude() {
        MediaRecorder r = liveRef;
        if (!active || r == null) return 0;
        try {
            return r.getMaxAmplitude();
        } catch (RuntimeException ex) {
            return 0;
        }
    }

    static NotificationChannel channel() {
        NotificationChannel ch = new NotificationChannel("record", "Recording", NotificationManager.IMPORTANCE_LOW);
        ch.setSound(null, null);
        ch.enableVibration(false);
        return ch;
    }

    public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (!"record".equals(action)) {
            if (active) finish("discard".equals(action));
            else stopSelf();
            return START_NOT_STICKY;
        }
        if (active) return START_NOT_STICKY;
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(channel());
            PendingIntent stop = PendingIntent.getService(
                    this, 1, new Intent(this, Recorder.class).setAction("save"), PendingIntent.FLAG_IMMUTABLE);
            PendingIntent open = PendingIntent.getActivity(
                    this, 2, new Intent(this, Capture.class).setAction("show"), PendingIntent.FLAG_IMMUTABLE);
            startForeground(
                    7,
                    new Notification.Builder(this, "record")
                            .setSmallIcon(R.drawable.ic_mic_tile)
                            .setContentTitle("Recording idea")
                            .setContentIntent(open)
                            .setOngoing(true)
                            .addAction(new Notification.Action.Builder(null, "Stop and save", stop).build())
                            .build()
            );
            draft = new File(getFilesDir(), System.currentTimeMillis() + "_" + UUID.randomUUID() + ".part");
            recorder = Build.VERSION.SDK_INT >= 31 ? new MediaRecorder(this) : new MediaRecorder();
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioSamplingRate(44100);
            recorder.setAudioEncodingBitRate(Vault.audioBitrate(this));
            recorder.setOutputFile(draft);
            recorder.setMaxDuration(Vault.maxDurationMs(this));
            recorder.setOnInfoListener((r, what, extra) -> {
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && active) finish(false);
            });
            recorder.setOnErrorListener((r, what, extra) -> {
                if (active) finish(false);
            });
            recorder.prepare();
            recorder.start();
            liveRef = recorder;
            started = SystemClock.elapsedRealtime();
            active = true;
            status = "Recording";
            buzz(this, 45);
            StateNotifier.notifyChanged(this);
        } catch (Exception ex) {
            release();
            status = "Mic unavailable · retry";
            StateNotifier.notifyChanged(this);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    void release() {
        liveRef = null;
        if (recorder != null) {
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
            recorder = null;
        }
        active = false;
    }

    void finish(boolean discard) {
        boolean stopped = false;
        try {
            recorder.stop();
            stopped = true;
        } catch (RuntimeException bad) {
            status = "Interrupted · check draft";
        } finally {
            release();
        }
        if (discard) {
            status = draft.delete() ? "Discarded" : "Draft retained";
        } else if (stopped) {
            File done = new File(getFilesDir(), draft.getName().replace(".part", ".m4a"));
            if (draft.length() > 0 && draft.renameTo(done)) {
                status = "Saved here";
                buzz(this, 100);
                Delivery.schedule(this);
            } else {
                status = "Save failed · check draft";
            }
        }
        StateNotifier.notifyChanged(this);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    public void onDestroy() {
        if (active) finish(false);
        super.onDestroy();
    }
}
