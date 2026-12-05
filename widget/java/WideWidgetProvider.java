package com.matthew.seamasterscout;

import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

public class WideWidgetProvider extends AppWidgetProvider {
    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        WidgetCore.draw(c, true);
        WidgetCore.schedule(c);
        WidgetCore.runIfMissing(c);
    }

    @Override
    public void onEnabled(Context c) {
        WidgetCore.schedule(c);
    }

    @Override
    public void onDeleted(Context c, int[] ids) {
        SharedPreferences.Editor e = c.getSharedPreferences("smpc", 0).edit();
        for (int id : ids) {
            e.remove("wcat_" + id + "_1");
            e.remove("wcat_" + id + "_2");
            e.remove("sig_" + id);
        }
        e.apply();
    }

    @Override
    public void onReceive(Context c, Intent i) {
        super.onReceive(c, i);
        if (WidgetCore.REFRESH.equals(i.getAction())) {
            WidgetCore.runNow(c);
        }
        if (WidgetCore.MODEW.equals(i.getAction())) {
            int id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
            int half = i.getIntExtra("half", 1);
            if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
                WidgetCore.cycleW(c, id, half);
            }
        }
    }
}
