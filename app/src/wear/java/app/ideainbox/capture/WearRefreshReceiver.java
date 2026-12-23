package app.ideainbox.capture;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import androidx.wear.tiles.TileService;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester;

public class WearRefreshReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        refreshSurfaces(context);
    }

    static void refreshSurfaces(Context c) {
        try {
            TileService.getUpdater(c).requestUpdate(IdeaTileService.class);
        } catch (Exception ignored) {
        }
        try {
            TileService.getUpdater(c).requestUpdate(IdeaCompactTileService.class);
        } catch (Exception ignored) {
        }
        try {
            ComplicationDataSourceUpdateRequester.create(
                    c, new ComponentName(c, IdeaComplicationService.class)
            ).requestUpdateAll();
        } catch (Exception ignored) {
        }
    }
}
