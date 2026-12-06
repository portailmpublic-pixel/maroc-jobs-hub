package ma.marocjobs.hub;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Filet de sécurité pour les notifications : un réveil « allow while idle »
 * toutes les 15 minutes relance le worker même quand le système diffère
 * WorkManager (veille profonde, économiseur de batterie agressif).
 *
 * WorkManager reste la source principale ; cette alarme ne fait qu'accélérer
 * le prochain contrôle et se reprogramme à chaque passage.
 */
final class AlarmScheduler {

    private static final long INTERVAL_MS = 15L * 60L * 1000L;
    private static final int REQUEST_CODE = 5001;

    private AlarmScheduler() {}

    static void schedule(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent intent = new Intent(ctx, AlarmReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, REQUEST_CODE, intent, flags);
            long at = System.currentTimeMillis() + INTERVAL_MS;
            if (Build.VERSION.SDK_INT >= 23) {
                // Autorisé en mode Doze : environ un réveil toutes les 9 minutes
                // maximum par application, donc 15 minutes est sûr.
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception ignored) {}
    }
}
