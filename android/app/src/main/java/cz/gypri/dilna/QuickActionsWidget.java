package cz.gypri.dilna;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.util.HashMap;
import java.util.Map;

/**
 * Home screen widget with two buttons: "Odemknout" (native unlock sheet) and "Skenovat" (native scanner).
 * Narrow widget: icons only. Wider widget: icons with labels.
 */
public class QuickActionsWidget extends AppWidgetProvider {
    /** Widths (dp) from which the labels fit next to the icons. */
    private static final float WIDE_MIN_WIDTH_DP = 200f;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        for (int id : ids) {
            manager.updateAppWidget(id, buildViews(context, manager.getAppWidgetOptions(id)));
        }
    }

    @Override
    public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int id, Bundle options) {
        // Resized on the home screen: switch between the compact and the labelled layout.
        manager.updateAppWidget(id, buildViews(context, options));
    }

    static RemoteViews buildViews(Context context, Bundle options) {
        RemoteViews compact = layout(context, R.layout.widget_quick_actions_compact);
        RemoteViews wide = layout(context, R.layout.widget_quick_actions);

        if (Build.VERSION.SDK_INT >= 31) {
            // Android 12+: the launcher picks the right layout for the current size itself.
            Map<SizeF, RemoteViews> bySize = new HashMap<>();
            bySize.put(new SizeF(0f, 0f), compact);
            bySize.put(new SizeF(WIDE_MIN_WIDTH_DP, 0f), wide);
            return new RemoteViews(bySize);
        }

        int widthDp = options != null ? options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) : 0;
        return widthDp == 0 || widthDp >= WIDE_MIN_WIDTH_DP ? wide : compact;
    }

    private static RemoteViews layout(Context context, int layoutId) {
        RemoteViews views = new RemoteViews(context.getPackageName(), layoutId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        views.setOnClickPendingIntent(R.id.widget_unlock,
                PendingIntent.getActivity(context, 1, UnlockActivity.intent(context), flags));
        views.setOnClickPendingIntent(R.id.widget_scan,
                PendingIntent.getActivity(context, 2, ScannerActivity.intent(context), flags));
        return views;
    }
}
