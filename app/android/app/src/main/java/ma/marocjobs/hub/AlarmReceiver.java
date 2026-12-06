package ma.marocjobs.hub;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Reçoit l'alarme de secours (toutes les ~15 min) et relance immédiatement
 * le worker de vérification des nouveautés, puis reprogramme l'alarme.
 */
public class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            UpdateWorker.enqueueNow(context);
        } catch (Exception ignored) {}
        AlarmScheduler.schedule(context);
    }
}
