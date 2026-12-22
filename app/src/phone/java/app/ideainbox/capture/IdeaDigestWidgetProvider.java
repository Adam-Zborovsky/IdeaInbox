package app.ideainbox.capture;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.List;

public class IdeaDigestWidgetProvider extends AppWidgetProvider {

    private static String shortTagFor(InboxDb.RecordingItem item) {
        String src = "watch".equals(item.source) ? "W" : "P";
        for (InboxDb.CardItem ci : item.cards) {
            if (ci.needsAnswer()) return src + " · Answer";
        }
        if (!item.cards.isEmpty()) {
            return src + " · " + item.cards.size() + (item.cards.size() == 1 ? " card" : " cards");
        }
        if ("queued".equals(item.syncStage)) return src + " · Queued";
        if ("local_only".equals(item.syncStage)) return src + " · Local";
        if ("transcribed".equals(item.syncStage)) return src + " · Ready";
        if ("ignored".equals(item.syncStage)) return src + " · Skipped";
        return src + " · Synced";
    }

    static void updateDigestWidgets(Context context, AppWidgetManager mgr, int[] ids) {
        String summary = "Recent thoughts";
        List<InboxDb.RecordingItem> recent = new ArrayList<>();
        try {
            InboxDb db = InboxDb.get(context);
            InboxDb.Stats stats = db.getStats(context);
            recent = db.listRecordings(context, "", "all");
            if (stats.clarificationsNeeded > 0) {
                summary = stats.totalRecordings + " notes · " + stats.clarificationsNeeded + " need answer";
            } else if (stats.openCards > 0) {
                summary = stats.totalRecordings + " notes · " + stats.openCards + " open cards";
            } else {
                summary = stats.totalRecordings == 1 ? "1 voice note" : stats.totalRecordings + " voice notes";
            }
        } catch (Exception ignored) {
        }

        PendingIntent openInbox = IdeaWidgetProvider.openInboxIntent(context);
        PendingIntent recordNow = IdeaWidgetProvider.recordNowIntent(context);

        int[] rowIds = new int[]{R.id.digest_row_1, R.id.digest_row_2, R.id.digest_row_3};
        int[] titleIds = new int[]{R.id.digest_row_1_title, R.id.digest_row_2_title, R.id.digest_row_3_title};
        int[] tagIds = new int[]{R.id.digest_row_1_tag, R.id.digest_row_2_tag, R.id.digest_row_3_tag};

        for (int widgetId : ids) {
            RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_phone_digest);
            views.setTextViewText(R.id.digest_summary, summary);
            views.setTextViewText(R.id.digest_record_label, Recorder.active ? "Live" : "Capture");
            views.setOnClickPendingIntent(R.id.digest_header_open, openInbox);
            views.setOnClickPendingIntent(R.id.digest_record_btn, Recorder.active ? openInbox : recordNow);

            if (recent.isEmpty()) {
                views.setViewVisibility(R.id.digest_empty, View.VISIBLE);
                views.setOnClickPendingIntent(R.id.digest_empty, recordNow);
                for (int rid : rowIds) views.setViewVisibility(rid, View.GONE);
            } else {
                views.setViewVisibility(R.id.digest_empty, View.GONE);
                for (int i = 0; i < 3; i++) {
                    if (i < recent.size()) {
                        InboxDb.RecordingItem item = recent.get(i);
                        views.setViewVisibility(rowIds[i], View.VISIBLE);
                        views.setTextViewText(titleIds[i], item.displayTitle());
                        views.setTextViewText(tagIds[i], shortTagFor(item));
                        views.setOnClickPendingIntent(
                                rowIds[i],
                                IdeaWidgetProvider.openRecordingIntent(context, item.id, 40 + i));
                    } else {
                        views.setViewVisibility(rowIds[i], View.INVISIBLE);
                    }
                }
            }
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
        updateDigestWidgets(context, appWidgetManager, appWidgetIds);
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager appWidgetManager,
                                          int appWidgetId, Bundle newOptions) {
        updateDigestWidgets(context, appWidgetManager, new int[]{appWidgetId});
    }
}
