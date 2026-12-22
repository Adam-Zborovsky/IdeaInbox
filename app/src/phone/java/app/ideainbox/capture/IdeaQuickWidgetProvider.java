package app.ideainbox.capture;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;

public class IdeaQuickWidgetProvider extends AppWidgetProvider {

    static void updateQuickWidgets(Context context, AppWidgetManager mgr, int[] ids) {
        String meta = "Ready";
        try {
            InboxDb.Stats stats = InboxDb.get(context).getStats(context);
            if (Recorder.active) {
                meta = "Recording";
            } else if (stats.pendingUploads > 0) {
                meta = stats.pendingUploads + " queued";
            } else if (stats.totalRecordings > 0) {
                meta = stats.totalRecordings == 1 ? "1 note" : stats.totalRecordings + " notes";
            }
        } catch (Exception ignored) {
        }

        PendingIntent recordNow = IdeaWidgetProvider.recordNowIntent(context);
        PendingIntent openInbox = IdeaWidgetProvider.openInboxIntent(context);

        for (int widgetId : ids) {
            Bundle opts = mgr.getAppWidgetOptions(widgetId);
            int minW = opts != null ? opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 120) : 120;
            boolean compact1x1 = minW < 95;

            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_phone_quick);
            views.setViewVisibility(R.id.quick_text_col, compact1x1 ? View.GONE : View.VISIBLE);
            views.setTextViewText(R.id.quick_label, Recorder.active ? "Live" : "Capture");
            views.setTextViewText(R.id.quick_meta, meta);

            PendingIntent primary = Recorder.active ? openInbox : recordNow;
            views.setOnClickPendingIntent(R.id.quick_mic_pod, primary);
            views.setOnClickPendingIntent(R.id.quick_root, compact1x1 ? primary : openInbox);
            views.setOnClickPendingIntent(R.id.quick_text_col, openInbox);
            mgr.updateAppWidget(widgetId, views);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && StateNotifier.ACTION_CHANGED.equals(intent.getAction())) {
            IdeaWidgetProvider.refreshAllWidgets(context);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateQuickWidgets(context, appWidgetManager, appWidgetIds);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        updateQuickWidgets(context, appWidgetManager, new int[]{appWidgetId});
    }
}
