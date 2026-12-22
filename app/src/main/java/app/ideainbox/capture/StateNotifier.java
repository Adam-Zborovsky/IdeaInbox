package app.ideainbox.capture;

import android.content.Context;
import android.content.Intent;

final class StateNotifier {
    static final String ACTION_CHANGED = "app.ideainbox.capture.STATE_CHANGED";

    interface Listener {
        void onStateChanged();
    }

    private static volatile Listener activeListener;

    static void setListener(Listener l) {
        activeListener = l;
    }

    static void notifyChanged(Context c) {
        Listener l = activeListener;
        if (l != null) {
            l.onStateChanged();
        }
        try {
            Intent broadcast = new Intent(ACTION_CHANGED).setPackage(c.getPackageName());
            c.sendBroadcast(broadcast);
        } catch (Exception ignored) {
        }
    }
}
