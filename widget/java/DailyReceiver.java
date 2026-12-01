package com.matthew.seamasterscout;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class DailyReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        WidgetCore.schedule(c);
        if (WidgetCore.DAILY.equals(i.getAction())) {
            WidgetCore.runNow(c);
        } else {
            // after a reboot or an app update, put the saved results back on the widgets
            WidgetCore.draw(c);
            WidgetCore.runIfMissing(c);
        }
    }
}
