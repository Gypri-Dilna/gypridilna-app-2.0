package cz.gypri.dilna;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Home screen widget with two buttons: "Odemknout" (native unlock sheet) and "Skenovat" (native scanner). */
public class QuickActionsWidget extends AppWidgetProvider {

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) {
            manager.updateAppWidget(id, buildViews(context));
        }
    }

    static RemoteViews buildViews(Context context) {
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_quick_actions);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        views.setOnClickPendingIntent(R.id.widget_unlock,
                PendingIntent.getActivity(context, 1, UnlockActivity.intent(context), flags));
        views.setOnClickPendingIntent(R.id.widget_scan,
                PendingIntent.getActivity(context, 2, ScannerActivity.intent(context), flags));
        return views;
    }
}
