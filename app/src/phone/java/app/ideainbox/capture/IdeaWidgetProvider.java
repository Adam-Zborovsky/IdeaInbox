package app.ideainbox.capture;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import java.util.List;

public class IdeaWidgetProvider extends AppWidgetProvider {

    static PendingIntent openInboxIntent(Context c) {
        return PendingIntent.getActivity(
                c,
                31,
                new Intent(c, Capture.class).setAction("show"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent recordNowIntent(Context c) {
        return PendingIntent.getActivity(
                c,
                32,
                new Intent(c, Capture.class).setAction(Vault.ACTION_RECORD),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static PendingIntent openRecordingIntent(Context c, String recId, int requestCode) {
        return PendingIntent.getActivity(
                c,
                requestCode,
                new Intent(c, Capture.class)
                        .setAction("show_detail")
                        .putExtra(Capture.EXTRA_OPEN_RECORDING_ID, recId),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void refreshAllWidgets(Context context) {
        AppWidgetManager mgr = AppWidgetManager.getInstance(context);
        if (mgr == null) return;

        int[] stripIds = mgr.getAppWidgetIds(new ComponentName(context, IdeaWidgetProvider.class));
        if (stripIds != null && stripIds.length > 0) {
            updateStripWidgets(context, mgr, stripIds);
        }

        int[] quickIds = mgr.getAppWidgetIds(new ComponentName(context, IdeaQuickWidgetProvider.class));
        if (quickIds != null && quickIds.length > 0) {
            IdeaQuickWidgetProvider.updateQuickWidgets(context, mgr, quickIds);
        }

        int[] digestIds = mgr.getAppWidgetIds(new ComponentName(context, IdeaDigestWidgetProvider.class));
        if (digestIds != null && digestIds.length > 0) {
            IdeaDigestWidgetProvider.updateDigestWidgets(context, mgr, digestIds);
        }
    }

    static void updateStripWidgets(Context context, AppWidgetManager mgr, int[] ids) {
        int total = 0;
        String headline = "Idea Inbox";
        String sub = "Tap Capture to save a thought";
        try {
            InboxDb db = InboxDb.get(context);
            InboxDb.Stats stats = db.getStats(context);
            total = stats.totalRecordings;
            List<InboxDb.RecordingItem> recent = db.listRecordings(context, "", "all");

            if (Recorder.active) {
                headline = "Recording live";
                sub = "Tap to open recorder controls";
            } else if (stats.clarificationsNeeded > 0) {
                headline = stats.clarificationsNeeded == 1
                        ? "1 card needs answer"
                        : stats.clarificationsNeeded + " cards need answer";
                sub = !recent.isEmpty() ? recent.get(0).displayTitle() : "Open Idea Inbox to reply";
            } else if (stats.openCards > 0) {
                headline = stats.openCards == 1 ? "1 open idea card" : stats.openCards + " open idea cards";
                sub = !recent.isEmpty() ? recent.get(0).displayTitle() : "Ready for triage";
            } else if (!recent.isEmpty()) {
                headline = recent.get(0).displayTitle();
                sub = UiTheme.formatTimestamp(context, recent.get(0).capturedAtMs);
            }
        } catch (Exception ignored) {
        }

        PendingIntent openInbox = openInboxIntent(context);
        PendingIntent recordNow = recordNowIntent(context);

        for (int widgetId : ids) {
            Bundle opts = mgr.getAppWidgetOptions(widgetId);
            int minW = opts != null ? opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250) : 250;

            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.idea_phone_widget);
            views.setViewVisibility(R.id.widget_metric_cell, minW < 210 ? View.GONE : View.VISIBLE);
            views.setTextViewText(R.id.widget_count_num, String.valueOf(total));
            views.setTextViewText(R.id.widget_title, headline);
            views.setTextViewText(R.id.widget_subtitle, sub);
            views.setTextViewText(R.id.widget_record_label, Recorder.active ? "Live" : "Capture");

            views.setOnClickPendingIntent(R.id.widget_metric_cell, openInbox);
            views.setOnClickPendingIntent(R.id.widget_open_inbox, openInbox);
            views.setOnClickPendingIntent(R.id.widget_record_btn, Recorder.active ? openInbox : recordNow);
            mgr.updateAppWidget(widgetId, views);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && StateNotifier.ACTION_CHANGED.equals(intent.getAction())) {
            refreshAllWidgets(context);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        updateStripWidgets(context, appWidgetManager, appWidgetIds);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        updateStripWidgets(context, appWidgetManager, new int[]{appWidgetId});
    }
}
