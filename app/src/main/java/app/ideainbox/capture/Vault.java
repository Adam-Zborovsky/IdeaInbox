package app.ideainbox.capture;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class Vault {
    static final String NAME = "ideaUpload";
    static final String ACTION_RECORD = "app.ideainbox.capture.RECORD";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(NAME, 0);
    }

    static synchronized SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(NAME)) {
            return (SecretKey) ks.getKey(NAME, null);
        }
        KeyGenerator gen = KeyGenerator.getInstance("AES", "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(
                NAME,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT
        )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build());
        return gen.generateKey();
    }

    static boolean hasConfig(Context c) {
        SharedPreferences p = prefs(c);
        return p.contains("data") && p.contains("iv");
    }

    static void validateBaseUrl(String base) {
        URI u = URI.create(base);
        if (!"https".equals(u.getScheme())
                || u.getHost() == null
                || u.getUserInfo() != null
                || u.getQuery() != null
                || u.getFragment() != null) {
            throw new IllegalArgumentException("Invalid HTTPS base URL");
        }
    }

    static void save(Context c, String base, String token) throws Exception {
        validateBaseUrl(base);
        if (token == null || !token.matches("[!-~]{32,512}")) {
            throw new IllegalArgumentException("Token must be 32-512 printable ASCII characters");
        }
        Cipher box = Cipher.getInstance("AES/GCM/NoPadding");
        box.init(Cipher.ENCRYPT_MODE, key());
        String cleanBase = base.replaceFirst("/+$", "");
        byte[] data = box.doFinal((cleanBase + "\n" + token).getBytes(StandardCharsets.UTF_8));
        if (!prefs(c).edit()
                .putString("iv", Base64.encodeToString(box.getIV(), Base64.NO_WRAP))
                .putString("data", Base64.encodeToString(data, Base64.NO_WRAP))
                .commit()) {
            throw new IllegalStateException("Unable to persist credentials");
        }
    }

    static void updateBaseUrlKeepingToken(Context c, String base) throws Exception {
        String[] existing = read(c);
        save(c, base, existing[1]);
    }

    static String[] read(Context c) throws Exception {
        SharedPreferences p = prefs(c);
        Cipher box = Cipher.getInstance("AES/GCM/NoPadding");
        box.init(
                Cipher.DECRYPT_MODE,
                key(),
                new GCMParameterSpec(128, Base64.decode(p.getString("iv", ""), Base64.NO_WRAP))
        );
        byte[] plain = box.doFinal(Base64.decode(p.getString("data", ""), Base64.NO_WRAP));
        return new String(plain, StandardCharsets.UTF_8).split("\n", 2);
    }

    static String baseUrl(Context c) {
        if (!hasConfig(c)) return "";
        try {
            return read(c)[0];
        } catch (Exception ex) {
            return "";
        }
    }

    static synchronized void clearCredentials(Context c) {
        prefs(c).edit().remove("iv").remove("data").apply();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(NAME)) {
                ks.deleteEntry(NAME);
            }
        } catch (Exception ignored) {
        }
    }

    static boolean syncEnabled(Context c) {
        return prefs(c).getBoolean("sync_enabled", true);
    }

    static void setSyncEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("sync_enabled", enabled).apply();
    }

    static boolean autoRecordOnLaunch(Context c, boolean defaultVal) {
        return prefs(c).getBoolean("auto_record", defaultVal);
    }

    static void setAutoRecordOnLaunch(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("auto_record", enabled).apply();
    }

    static boolean hapticsEnabled(Context c) {
        return prefs(c).getBoolean("haptics", true);
    }

    static void setHapticsEnabled(Context c, boolean enabled) {
        prefs(c).edit().putBoolean("haptics", enabled).apply();
    }

    static int audioBitrate(Context c) {
        int val = prefs(c).getInt("bitrate", 64000);
        return (val == 128000) ? 128000 : 64000;
    }

    static void setAudioBitrate(Context c, int bitrate) {
        prefs(c).edit().putInt("bitrate", bitrate == 128000 ? 128000 : 64000).apply();
    }

    static int maxDurationMs(Context c) {
        int sec = prefs(c).getInt("max_duration_sec", 300);
        return (sec == 120 ? 120 : 300) * 1000;
    }

    static int maxDurationSec(Context c) {
        int sec = prefs(c).getInt("max_duration_sec", 300);
        return sec == 120 ? 120 : 300;
    }

    static void setMaxDurationSec(Context c, int sec) {
        prefs(c).edit().putInt("max_duration_sec", sec == 120 ? 120 : 300).apply();
    }

    /** Pre-record cancelable countdown in seconds: 0 (Off), 3 (default), or 5. */
    static int recordDelaySec(Context c) {
        int sec = prefs(c).getInt("record_delay_sec", 3);
        if (sec == 0 || sec == 5) return sec;
        return 3;
    }

    static void setRecordDelaySec(Context c, int sec) {
        int clean = (sec == 0 || sec == 5) ? sec : 3;
        prefs(c).edit().putInt("record_delay_sec", clean).apply();
    }

    /** End-of-recording cancel/discard countdown in seconds: 0 (Off), 3 (default), or 5. */
    static int endRecordDelaySec(Context c) {
        int sec = prefs(c).getInt("end_record_delay_sec", 3);
        if (sec == 0 || sec == 5) return sec;
        return 3;
    }

    static void setEndRecordDelaySec(Context c, int sec) {
        int clean = (sec == 0 || sec == 5) ? sec : 3;
        prefs(c).edit().putInt("end_record_delay_sec", clean).apply();
    }

    /** -1 = keep forever, 30 = keep 30 days, 0 = delete local audio on server receipt. */
    static int retentionDays(Context c) {
        int days = prefs(c).getInt("retention_days", -1);
        if (days == 0 || days == 30) return days;
        return -1;
    }

    static void setRetentionDays(Context c, int days) {
        int clean = (days == 0 || days == 30) ? days : -1;
        prefs(c).edit().putInt("retention_days", clean).apply();
    }
}
