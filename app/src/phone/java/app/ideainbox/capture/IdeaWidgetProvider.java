package app.ideainbox.capture;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

public class IdeaWidgetProvider extends AppWidgetProvider {
    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && StateNotifier.ACTION_CHANGED.equals(intent.getAction())) {
            AppWidgetManager mgr = AppWidgetManager.getInstance(context);
            if (mgr != null) {
                int[] ids = mgr.getAppWidgetIds(new ComponentName(context, IdeaWidgetProvider.class));
                if (ids != null && ids.length > 0) {
                    onUpdate(context, mgr, ids);
                }
            }
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        String sub;
        try {
            InboxDb.Stats stats = InboxDb.get(context).getStats(context);
            if (Recorder.active) {
                sub = "Recording in progress…";
            } else if (stats.totalRecordings == 0) {
                sub = "Tap Record to capture an idea";
            } else {
                sub = stats.totalRecordings + (stats.totalRecordings == 1 ? " recording" : " recordings");
                if (stats.clarificationsNeeded > 0) {
                    sub += " · " + stats.clarificationsNeeded + " need answer";
                } else if (stats.openCards > 0) {
                    sub += " · " + stats.openCards + " open cards";
                }
            }
        } catch (Exception ex) {
            sub = "Open notes & transcripts";
        }

        PendingIntent openInbox = PendingIntent.getActivity(
                context,
                31,
                new Intent(context, Capture.class).setAction("show"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        PendingIntent recordNow = PendingIntent.getActivity(
                context,
                32,
                new Intent(context, Capture.class).setAction(Vault.ACTION_RECORD),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        for (int widgetId : appWidgetIds) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.idea_phone_widget);
            views.setTextViewText(R.id.widget_subtitle, sub);
            views.setTextViewText(R.id.widget_record_btn, Recorder.active ? "● Live" : "● Record");
            views.setOnClickPendingIntent(R.id.widget_root, openInbox);
            views.setOnClickPendingIntent(R.id.widget_open_inbox, openInbox);
            views.setOnClickPendingIntent(R.id.widget_record_btn, recordNow);
            appWidgetManager.updateAppWidget(widgetId, views);
        }
    }
}
