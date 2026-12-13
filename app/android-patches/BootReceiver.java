package com.syr.anamuslim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a device restart, re-schedule the stored adhan alarm. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            AdhanScheduler.rescheduleStored(context);
        }
    }
}
