package ma.marocjobs.hub;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.webkit.WebView;

import com.getcapacitor.BridgeActivity;

import org.json.JSONObject;

public class MainActivity extends BridgeActivity {

    private BroadcastReceiver accessReceiver;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        registerPlugin(MailPlugin.class);
        registerPlugin(ApkUpdaterPlugin.class);
        registerPlugin(LocalAccountsPlugin.class);
        registerPlugin(AppControlPlugin.class);
        super.onCreate(savedInstanceState);
        UpdateWorker.ensureChannel(this);
        UpdateWorker.schedule(this);
        askNotificationPermission();
        registerAccessReceiver();
        captureOpenIntent(getIntent());
    }

    /**
     * Une notification transmet l'élément à ouvrir :
     *  - « mjh_open_job »    : identifiant d'une offre (emploi/stage/concours) ;
     *  - « mjh_open_marche » : identifiant d'un marché public ;
     *  - « mjh_open_tab »    : onglet cible (ex. « new ») pour un résumé.
     * On mémorise la cible pour la WebView (qui peut ne pas être encore prête)
     * et on prévient l'interface si elle est déjà ouverte.
     */
    private void captureOpenIntent(Intent intent) {
        if (intent == null) return;
        String jobId = intent.getStringExtra("mjh_open_job");
        String marcheId = intent.getStringExtra("mjh_open_marche");
        String tab = intent.getStringExtra("mjh_open_tab");
        if (jobId != null) intent.removeExtra("mjh_open_job");
        if (marcheId != null) intent.removeExtra("mjh_open_marche");
        if (tab != null) intent.removeExtra("mjh_open_tab");

        jobId = jobId == null ? "" : jobId.trim();
        marcheId = marcheId == null ? "" : marcheId.trim();
        tab = tab == null ? "" : tab.trim();
        if (jobId.isEmpty() && marcheId.isEmpty() && tab.isEmpty()) return;

        SharedPreferences.Editor e = getSharedPreferences("mjh_pending_open", Context.MODE_PRIVATE).edit();
        if (!jobId.isEmpty()) e.putString("jobId", jobId);
        if (!marcheId.isEmpty()) e.putString("marcheId", marcheId);
        if (!tab.isEmpty()) e.putString("tab", tab);
        e.putLong("at", System.currentTimeMillis()).apply();
        dispatchOpenTarget();
    }

    private void dispatchOpenTarget() {
        if (bridge == null) return;
        final WebView web = bridge.getWebView();
        if (web == null) return;
        web.post(() -> web.evaluateJavascript(
            "window.dispatchEvent(new Event('mjh-open-target'));"
                + "window.dispatchEvent(new Event('mjh-open-marche'));", null));
    }

    @Override
    public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        captureOpenIntent(intent);
    }

    /** Android 13+ : sans cette permission, aucune notification ne peut s'afficher. */
    private void askNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 9001);
            }
        } catch (Exception ignored) {}
    }

    /**
     * L'APK admin envoie access.json après publication. La signature partagée
     * protège ce broadcast : l'app se ferme immédiatement si le compte est bloqué.
     */
    private void registerAccessReceiver() {
        accessReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                final String json = intent.getStringExtra("access");
                if (bridge == null) return;
                final WebView web = bridge.getWebView();
                if (web == null) return;
                web.post(() -> {
                    String js = "window.__mjhAccess=" + JSONObject.quote(json == null ? "" : json)
                        + ";window.dispatchEvent(new Event('access-changed'));";
                    web.evaluateJavascript(js, null);
                });
            }
        };

        IntentFilter filter = new IntentFilter("ma.marocjobs.hub.ACTION_ACCESS_CHANGED");
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(accessReceiver, filter,
                    "ma.marocjobs.hub.permission.READ_ACCOUNTS", null,
                    Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(accessReceiver, filter,
                    "ma.marocjobs.hub.permission.READ_ACCOUNTS", null);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        if (accessReceiver != null) {
            try { unregisterReceiver(accessReceiver); } catch (Exception ignored) {}
            accessReceiver = null;
        }
        super.onDestroy();
    }
}
