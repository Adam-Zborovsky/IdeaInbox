package app.ideainbox.capture;

import android.content.Context;
import android.content.pm.PackageManager;
import com.google.android.gms.tasks.Tasks;
import com.google.android.gms.wearable.Asset;
import com.google.android.gms.wearable.DataClient;
import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataItem;
import com.google.android.gms.wearable.PutDataRequest;
import com.google.android.gms.wearable.Wearable;
import com.google.android.gms.wearable.WearableListenerService;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

public class Relay extends WearableListenerService {
    static boolean watch(Context c) {
        return c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
    }

    static void send(Context c, File f, boolean ack) throws Exception {
        String name = ack ? f.getName().substring(6) : f.getName();
        PutDataRequest req = PutDataRequest.create((ack ? "/ideas/ack/" : "/ideas/note/") + name).setUrgent();
        if (ack) {
            req.setData(new byte[]{1});
        } else {
            req.putAsset("audio", Asset.createFromBytes(Files.readAllBytes(f.toPath())));
        }
        Tasks.await(Wearable.getDataClient(c).putDataItem(req), 30, TimeUnit.SECONDS);
    }

    public void onDataChanged(DataEventBuffer events) {
        for (DataEvent ev : events) {
            if (ev.getType() == DataEvent.TYPE_CHANGED) {
                try {
                    receive(ev.getDataItem());
                } catch (Exception ex) {
                    Delivery.message = "Relay delayed";
                    StateNotifier.notifyChanged(this);
                }
            }
        }
    }

    void receive(DataItem item) throws Exception {
        String name = item.getUri().getLastPathSegment();
        if (name == null || !name.matches("[0-9]{13}_[a-f0-9-]{36}\\.m4a")) return;
        String path = item.getUri().getPath();
        DataClient client = Wearable.getDataClient(this);
        if (watch(this) && path.equals("/ideas/ack/" + name)) {
            File f = new File(getFilesDir(), name);
            if (f.delete() || !f.exists()) {
                Delivery.message = "Server received";
                Tasks.await(client.deleteDataItems(item.getUri()), 10, TimeUnit.SECONDS);
                StateNotifier.notifyChanged(this);
            }
        } else if (!watch(this) && path.equals("/ideas/note/" + name)) {
            File f = new File(getFilesDir(), "watch_" + name);
            String id = name.replace(".m4a", "").split("_", 2)[1];
            boolean alreadyArchived = LocalArchive.findLocalAudio(this, id) != null;
            if (!f.exists() && !alreadyArchived) {
                File part = new File(getFilesDir(), "watch_" + name + ".part");
                DataClient.GetFdForAssetResponse response = Tasks.await(
                        client.getFdForAsset(item.getAssets().get("audio")), 25, TimeUnit.SECONDS);
                try (InputStream in = response.getInputStream(); FileOutputStream out = new FileOutputStream(part)) {
                    byte[] buf = new byte[8192];
                    int total = 0, n;
                    while ((n = in.read(buf)) != -1) {
                        total += n;
                        if (total > 10485760) throw new IOException();
                        out.write(buf, 0, n);
                    }
                    if (total == 0) throw new IOException();
                    out.getFD().sync();
                } finally {
                    response.release();
                }
                if (!part.renameTo(f)) throw new IOException();
            }
            Vault.prefs(this).edit().putLong("last_watch_relay_ms", System.currentTimeMillis()).apply();
            Delivery.schedule(this);
            Tasks.await(client.deleteDataItems(item.getUri()), 10, TimeUnit.SECONDS);
            StateNotifier.notifyChanged(this);
        }
    }
}
