package ma.marocjobs.hub;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Vérifie les alertes dans le cloud même quand l'app est fermée (toutes les ~15 min)
 * et affiche une notification Android dès qu'une nouveauté est publiée.
 *
 * Deux canaux distincts :
 *  - "updates" : nouveautés générales (icône verte historique) ;
 *  - "smart"   : alertes intelligentes filtrées (icône violette différente).
 */
public class UpdateWorker extends Worker {

    static final String ALERTS_URL = "https://raw.githubusercontent.com/portailmpublic-pixel/maroc-jobs-hub/master/app/public/alerts.json";
    static final String MARCHES_META_URL = "https://raw.githubusercontent.com/portailmpublic-pixel/maroc-jobs-hub/master/app/public/marches-meta.json";
    static final String MARCHES_ALERTS_URL = "https://raw.githubusercontent.com/portailmpublic-pixel/maroc-jobs-hub/master/app/public/marches-alerts.json";
    static final String JOBS_URL = "https://raw.githubusercontent.com/portailmpublic-pixel/maroc-jobs-hub/master/app/public/jobs-smart.json";
    static final String CHANNEL_ID = "updates";
    static final String SMART_CHANNEL_ID = "smart";
    static final String MARCHES_CHANNEL_ID = "marches";
    static final String WORK_NAME = "mjh-updates";
    static final String SMART_PREFS = "mjh_smart";
    static final String MARCHES_PREFS = "mjh_marches_alerts";

    public UpdateWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context ctx = getApplicationContext();
        boolean ok = false;

        // 1. Emplois / stages / concours : une notification par offre inédite,
        //    chacune ouvrant directement sa fiche au toucher.
        try {
            if (checkJobs(ctx)) ok = true;
        } catch (Exception ignored) {}

        // 2. Marchés publics : petit fichier meta (pas les 2 Mo du catalogue)
        //    qui sert de signal pour les alertes ciblées (accès admin requis).
        String marchesNewestAt = "";
        try {
            JSONObject meta = new JSONObject(http(MARCHES_META_URL));
            marchesNewestAt = meta.optString("newestAt", "");
            ok = true;
        } catch (Exception ignored) {}

        try {
            if (checkMarches(ctx, marchesNewestAt)) ok = true;
        } catch (Exception ignored) {}

        return ok ? Result.success() : Result.retry();
    }

    static void schedule(Context ctx) {
        try {
            ensureChannel(ctx);
            ensureSmartChannel(ctx);
            Constraints c = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
            PeriodicWorkRequest req = new PeriodicWorkRequest.Builder(UpdateWorker.class, 15, TimeUnit.MINUTES)
                .setConstraints(c)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build();
            // UPDATE remplace l'ancien travail (icône / réglages corrigés).
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req);

            // Une vérification rapide à chaque ouverture de l'app.
            enqueueNow(ctx);

            // Filet de sécurité : même en veille profonde, un réveil toutes les
            // ~15 min relance le worker si le système a différé WorkManager.
            AlarmScheduler.schedule(ctx);
        } catch (Exception ignored) {}
    }

    /** Lance une vérification immédiate (ouverture de l'app, alarme de secours). */
    static void enqueueNow(Context ctx) {
        try {
            ensureChannel(ctx);
            Constraints c = new Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build();
            OneTimeWorkRequest once = new OneTimeWorkRequest.Builder(UpdateWorker.class)
                .setConstraints(c)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build();
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                WORK_NAME + "-now", ExistingWorkPolicy.REPLACE, once);
        } catch (Exception ignored) {}
    }

    static void ensureChannel(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < 26) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Nouveautés ASSOULI AUTOX", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Nouvelles offres, marchés publics, concours et examens");
            ch.enableVibration(true);
            ch.enableLights(true);
            ch.setLightColor(0xFF14E0B4);
            ch.setShowBadge(true);
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {}
        ensureSmartChannel(ctx);
        ensureMarchesChannel(ctx);
    }

    static void ensureSmartChannel(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < 26) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                SMART_CHANNEL_ID, "Alertes intelligentes", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Offres filtrées selon vos villes, types de travail et contrats");
            ch.enableVibration(true);
            ch.enableLights(true);
            ch.setLightColor(0xFF7C5CFF);
            ch.setShowBadge(true);
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {}
    }

    static void ensureMarchesChannel(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT < 26) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(
                MARCHES_CHANNEL_ID, "Alertes Marchés publics", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("Nouvelles consultations filtrées par type, région et villes");
            ch.enableVibration(true);
            ch.enableLights(true);
            ch.setLightColor(0xFFFFB300);
            ch.setShowBadge(true);
            ch.setLockscreenVisibility(android.app.Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        } catch (Exception ignored) {}
    }

    /**
     * Compare marches-alerts.json avec les identifiants déjà vus et notifie
     * chaque nouvelle consultation qui correspond aux filtres enregistrés
     * (type de marché, régions, villes ou tout le pays).
     * Le premier passage amorce l'historique sans notifier.
     */
    private static boolean checkMarches(Context ctx, String marchesNewestAt) {
        SharedPreferences sp = ctx.getSharedPreferences(MARCHES_PREFS, Context.MODE_PRIVATE);
        String raw = sp.getString("prefs", "");
        if (raw == null || raw.isEmpty()) return true;
        JSONObject p;
        try { p = new JSONObject(raw); } catch (Exception e) { return true; }
        if (!p.optBoolean("enabled", false)) return true;

        // « newestAt » ne change que lorsqu'une consultation inédite arrive :
        // inutile de télécharger le fichier d'alertes à chaque cycle.
        String lastAt = sp.getString("marchesAlertsAt", "");
        if (marchesNewestAt != null && !marchesNewestAt.isEmpty() && marchesNewestAt.equals(lastAt)) {
            return true;
        }

        HttpResult res;
        try {
            res = httpCached(MARCHES_ALERTS_URL, sp.getString("alertsEtag", ""));
        } catch (Exception e) {
            return false;
        }
        if (res.notModified) {
            if (marchesNewestAt != null && !marchesNewestAt.isEmpty()) {
                sp.edit().putString("marchesAlertsAt", marchesNewestAt).apply();
            }
            return true;
        }
        if (res.etag != null && !res.etag.isEmpty()) {
            sp.edit().putString("alertsEtag", res.etag).apply();
        }

        JSONArray offers;
        try {
            String body = res.body == null ? "" : res.body.trim();
            if (body.startsWith("[")) {
                offers = new JSONArray(body);
            } else {
                JSONObject root = new JSONObject(body);
                offers = root.optJSONArray("offers");
            }
        } catch (Exception e) {
            return false;
        }
        if (offers == null) return true;
        if (marchesNewestAt != null && !marchesNewestAt.isEmpty()) {
            sp.edit().putString("marchesAlertsAt", marchesNewestAt).apply();
        }

        Set<String> seen = readSeen(sp, "seen");
        boolean seeded = sp.getBoolean("seeded", false);
        List<JSONObject> fresh = new ArrayList<>();
        Set<String> current = new LinkedHashSet<>();
        for (int i = 0; i < offers.length(); i++) {
            JSONObject o = offers.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            if (id.isEmpty()) continue;
            current.add(id);
            if (!seen.contains(id)) fresh.add(o);
        }
        saveSeen(sp, "seen", current);

        if (!seeded) {
            sp.edit().putBoolean("seeded", true).apply();
            return true;
        }
        if (fresh.isEmpty()) return true;

        JSONArray types = p.optJSONArray("types");
        JSONArray regions = p.optJSONArray("regions");
        JSONArray cities = p.optJSONArray("cities");
        JSONArray keywords = p.optJSONArray("keywords");
        boolean allCountry = p.optBoolean("allCountry", true);

        List<JSONObject> matched = new ArrayList<>();
        for (JSONObject o : fresh) {
            if (marcheMatches(o, types, regions, cities, allCountry, keywords)) matched.add(o);
        }
        if (matched.isEmpty()) return true;

        // Une notification par consultation (jusqu'à 6) pour que chaque
        // toucher ouvre directement l'offre concernée. Au-delà, un résumé.
        int direct = Math.min(matched.size(), 6);
        for (int i = 0; i < direct; i++) {
            JSONObject o = matched.get(i);
            String cat = o.optString("categorie", "Marché public");
            String objet = o.optString("objet", "Nouvelle consultation");
            String ville = o.optString("ville", "");
            String text = objet + (ville.isEmpty() ? "" : " — " + ville);
            if (text.length() > 240) text = text.substring(0, 237) + "...";
            notifyMarcheNow(ctx, "🏛️ Nouveau marché • " + cat, text, o.optString("id", ""));
        }
        if (matched.size() > direct) {
            notifyMarcheNow(
                ctx,
                "🏛️ Marchés publics • " + (matched.size() - direct) + " autre(s)",
                "De nouvelles consultations correspondent à vos filtres.",
                ""
            );
        }
        return true;
    }

    /** Vrai si la consultation correspond au type et à la zone choisis. */
    private static boolean marcheMatches(JSONObject o, JSONArray types, JSONArray regions,
                                         JSONArray cities, boolean allCountry, JSONArray keywords) {
        if ("closed".equalsIgnoreCase(o.optString("status", ""))) return false;

        if (types != null && types.length() > 0) {
            String cat = norm(o.optString("categorie", ""));
            String mode = norm(o.optString("modePassation", ""));
            boolean ok = false;
            for (int i = 0; i < types.length(); i++) {
                String x = norm(types.optString(i, ""));
                if (x.isEmpty()) continue;
                if (cat.equals(x) || cat.contains(x) || x.contains(cat) || mode.equals(x)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) return false;
        }

        // Mots-clés choisis par l'utilisateur : au moins un doit apparaître
        // dans le texte du marché (objet, organisme, catégorie, ville, tags).
        if (keywords != null && keywords.length() > 0) {
            StringBuilder sb = new StringBuilder();
            sb.append(o.optString("objet", "")).append(' ')
              .append(o.optString("categorie", "")).append(' ')
              .append(o.optString("modePassation", "")).append(' ')
              .append(o.optString("organisme", "")).append(' ')
              .append(o.optString("ville", "")).append(' ')
              .append(o.optString("region", ""));
            JSONArray tags = o.optJSONArray("keywords");
            if (tags != null) {
                for (int i = 0; i < tags.length(); i++) {
                    sb.append(' ').append(tags.optString(i, ""));
                }
            }
            if (!matchesAlertKeywords(keywords, sb.toString())) return false;
        }

        if (allCountry) return true;

        String ville = norm(o.optString("ville", ""));
        String region = norm(o.optString("region", ""));
        boolean geo = false;

        if (regions != null) {
            for (int i = 0; i < regions.length(); i++) {
                String x = norm(regions.optString(i, ""));
                if (!x.isEmpty() && region.equals(x)) { geo = true; break; }
            }
        }
        if (!geo && cities != null) {
            for (int i = 0; i < cities.length(); i++) {
                String x = norm(cities.optString(i, ""));
                if (!x.isEmpty() && (ville.equals(x) || ville.contains(x))) { geo = true; break; }
            }
        }
        // Aucun filtre géographique : tout le pays par défaut.
        if (!geo && (regions == null || regions.length() == 0)
            && (cities == null || cities.length() == 0)) {
            geo = true;
        }
        return geo;
    }

    /**
     * Compare jobs-smart.json avec les identifiants déjà vus et notifie
     * uniquement les offres inédites : une notification par offre (max. 6),
     * chacune ouvrant directement sa fiche dans l'application. Au-delà, un
     * résumé ouvre l'onglet « Nouvelles offres ».
     *
     * Le premier passage amorce l'historique sans notifier. Quand les alertes
     * intelligentes sont actives, seules les offres correspondant aux filtres
     * sont notifiées (le canal général est mis en veille pour éviter les
     * doublons sur la même offre).
     */
    private static boolean checkJobs(Context ctx) {
        SharedPreferences spN = ctx.getSharedPreferences("mjh_notify", Context.MODE_PRIVATE);
        HttpResult res;
        try {
            res = httpCached(JOBS_URL, spN.getString("jobsEtag", ""));
        } catch (Exception e) {
            return false;
        }
        if (res.notModified) return true;
        if (res.etag != null && !res.etag.isEmpty()) {
            spN.edit().putString("jobsEtag", res.etag).apply();
        }

        JSONArray jobs;
        try {
            String body = res.body == null ? "" : res.body.trim();
            if (body.startsWith("[")) {
                jobs = new JSONArray(body);
            } else {
                JSONObject root = new JSONObject(body);
                jobs = root.optJSONArray("jobs");
            }
        } catch (Exception e) {
            return false;
        }
        if (jobs == null) return true;

        SharedPreferences spS = ctx.getSharedPreferences(SMART_PREFS, Context.MODE_PRIVATE);
        JSONObject smartP = null;
        try {
            String raw = spS.getString("prefs", "");
            if (raw != null && !raw.isEmpty()) smartP = new JSONObject(raw);
        } catch (Exception ignored) {}
        boolean smartEnabled = smartP != null && smartP.optBoolean("enabled", false);

        Set<String> seenN = readSeen(spN, "seenJobs");
        Set<String> seenS = readSeen(spS, "seen");
        boolean seededN = spN.getBoolean("jobsSeeded", false);
        boolean seededS = spS.getBoolean("seeded", false);

        List<JSONObject> freshN = new ArrayList<>();
        List<JSONObject> freshS = new ArrayList<>();
        Set<String> current = new LinkedHashSet<>();
        for (int i = 0; i < jobs.length(); i++) {
            JSONObject j = jobs.optJSONObject(i);
            if (j == null) continue;
            String id = j.optString("id", "");
            if (id.isEmpty()) continue;
            current.add(id);
            if (seededN && !seenN.contains(id)) freshN.add(j);
            if (seededS && !seenS.contains(id)) freshS.add(j);
        }

        // Historique mis à jour avant notification : une offre n'est notifiée
        // qu'une seule fois, même si le worker repasse plusieurs fois.
        saveSeen(spN, "seenJobs", current);
        spN.edit().putBoolean("jobsSeeded", true).apply();
        saveSeen(spS, "seen", current);
        spS.edit().putBoolean("seeded", true).apply();

        if (smartEnabled) {
            List<JSONObject> matched = new ArrayList<>();
            JSONArray cities = smartP.optJSONArray("cities");
            JSONArray types = smartP.optJSONArray("types");
            JSONArray contracts = smartP.optJSONArray("contracts");
            for (JSONObject j : freshS) {
                if (smartMatches(j, cities, types, contracts)) matched.add(j);
            }
            notifyJobList(ctx, matched, true);
        } else {
            notifyJobList(ctx, freshN, false);
        }
        return true;
    }

    /** Une notification par offre (max. 6) et un résumé pour le reste. */
    private static void notifyJobList(Context ctx, List<JSONObject> list, boolean smart) {
        if (list == null || list.isEmpty()) return;
        int max = 6;
        int direct = Math.min(list.size(), max);
        for (int i = 0; i < direct; i++) {
            JSONObject j = list.get(i);
            String id = j.optString("id", "");
            String title = j.optString("title", "Nouvelle offre");
            if (title.length() > 70) title = title.substring(0, 67) + "…";
            String city = j.optString("city", "");
            String contract = j.optString("contract", "");
            String kind = j.optString("kind", "emploi");
            String body;
            if (!city.isEmpty() && !contract.isEmpty()) body = city + " • " + contract;
            else if (!city.isEmpty()) body = city;
            else if (!contract.isEmpty()) body = contract;
            else body = "concours".equalsIgnoreCase(kind) ? "Concours public"
                : "stage".equalsIgnoreCase(kind) ? "Stage" : "Offre d'emploi";
            if (smart) {
                notifyJobNow(ctx, "⭐ " + title, body + " — correspond à votre alerte", id, true);
            } else {
                String prefix = "concours".equalsIgnoreCase(kind) ? "🎓 Nouveau concours • "
                    : "stage".equalsIgnoreCase(kind) ? "🎯 Nouveau stage • " : "💼 Nouvelle offre • ";
                notifyJobNow(ctx, prefix + title, body, id, false);
            }
        }
        if (list.size() > direct) {
            int rest = list.size() - direct;
            notifyTabNow(
                ctx,
                (smart ? "⭐ Alertes intelligentes" : "🔔 Nouvelles offres") + " • " + rest
                    + " autre" + (rest > 1 ? "s" : ""),
                "Touchez pour consulter toutes les nouvelles offres.",
                "new",
                smart
            );
        }
    }

    private static boolean smartMatches(JSONObject j, JSONArray cities, JSONArray types, JSONArray contracts) {
        String type = smartTypeOf(j);
        if (types != null && types.length() > 0) {
            boolean ok = false;
            for (int i = 0; i < types.length(); i++) {
                if (type.equals(types.optString(i, ""))) { ok = true; break; }
            }
            if (!ok) return false;
        }
        if (cities != null && cities.length() > 0) {
            String c = norm(j.optString("city", ""));
            boolean ok = false;
            for (int i = 0; i < cities.length(); i++) {
                String x = norm(cities.optString(i, ""));
                if (!x.isEmpty() && (c.equals(x) || c.contains(x) || x.contains(c))) { ok = true; break; }
            }
            if (!ok) return false;
        }
        if (contracts != null && contracts.length() > 0) {
            String c = norm(j.optString("contract", ""));
            boolean ok = false;
            for (int i = 0; i < contracts.length(); i++) {
                String x = norm(contracts.optString(i, ""));
                if (!x.isEmpty() && (c.equals(x) || c.contains(x) || x.contains(c))) { ok = true; break; }
            }
            if (!ok) return false;
        }
        return true;
    }

    private static String smartTypeOf(JSONObject j) {
        if ("concours".equalsIgnoreCase(j.optString("kind", ""))) return "concours";
        String category = j.optString("category", "");
        String contract = norm(j.optString("contract", ""));
        String title = norm(j.optString("title", ""));
        if ("stages".equalsIgnoreCase(category)
            || contract.contains("stage")
            || title.startsWith("stage")
            || title.contains(" stagiaire")
            || title.contains(" stage ")
            || title.contains("-stage")
            || title.contains("(stage")) {
            return "stage";
        }
        return "emploi";
    }

    private static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** Normalise en conservant les lettres arabes (mots-clés d'alerte). */
    private static String normKw(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        n = n.toLowerCase(Locale.ROOT);
        // Tout caractere non alphanumerique (apostrophes, tirets, ponctuation)
        // devient un espace : les lettres arabes restent intactes.
        return n.replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** Vrai si au moins un mot-clé est contenu dans le texte (préfixe > 3 lettres). */
    private static boolean matchesAlertKeywords(JSONArray keywords, String text) {
        String hay = normKw(text);
        if (hay.isEmpty()) return false;
        String[] tokens = hay.split(" ");
        for (int i = 0; i < keywords.length(); i++) {
            String t = normKw(keywords.optString(i, ""));
            if (t.isEmpty()) continue;
            if (t.contains(" ")) {
                if (hay.contains(t)) return true;
            } else if (t.length() <= 3) {
                for (String tok : tokens) if (tok.equals(t)) return true;
            } else {
                for (String tok : tokens) if (tok.startsWith(t)) return true;
            }
        }
        return false;
    }

    private static Set<String> readSeen(SharedPreferences sp, String key) {
        Set<String> set = new LinkedHashSet<>();
        try {
            JSONArray a = new JSONArray(sp.getString(key, "[]"));
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (!s.isEmpty()) set.add(s);
            }
        } catch (Exception ignored) {}
        return set;
    }

    private static void saveSeen(SharedPreferences sp, String key, Collection<String> ids) {
        List<String> list = new ArrayList<>(ids);
        if (list.size() > 6000) list = new ArrayList<>(list.subList(list.size() - 6000, list.size()));
        sp.edit().putString(key, new JSONArray(list).toString()).apply();
    }

    private static String http(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(20000);
        con.setInstanceFollowRedirects(true);
        con.setRequestProperty("Cache-Control", "no-cache");
        con.setRequestProperty("User-Agent", "ASSOULI-AUTOX-App");
        try {
            int code = con.getResponseCode();
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(con.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            return sb.toString();
        } finally {
            con.disconnect();
        }
    }

    static class HttpResult {
        String body = "";
        String etag = "";
        boolean notModified = false;
    }

    private static HttpResult httpCached(String url, String etag) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(20000);
        con.setReadTimeout(30000);
        con.setInstanceFollowRedirects(true);
        con.setRequestProperty("Cache-Control", "no-cache");
        con.setRequestProperty("User-Agent", "ASSOULI-AUTOX-App");
        if (etag != null && !etag.isEmpty()) con.setRequestProperty("If-None-Match", etag);
        try {
            int code = con.getResponseCode();
            HttpResult r = new HttpResult();
            if (code == 304) {
                r.notModified = true;
                return r;
            }
            if (code < 200 || code >= 300) throw new Exception("HTTP " + code);
            String newEtag = con.getHeaderField("ETag");
            r.etag = newEtag == null ? "" : newEtag;
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(con.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();
            r.body = sb.toString();
            return r;
        } finally {
            con.disconnect();
        }
    }

    /** Vrai si l'utilisateur autorise les notifications de l'application. */
    private static boolean notificationsEnabled(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return false;
            if (Build.VERSION.SDK_INT >= 24) return nm.areNotificationsEnabled();
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    /** Notification « nouvelle offre » : toucher ouvre directement la fiche. */
    static void notifyJobNow(Context ctx, String title, String text, String jobId, boolean smart) {
        try {
            ensureChannel(ctx);
            if (!notificationsEnabled(ctx)) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String id = jobId == null ? "" : jobId.trim();

            Intent intent = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            if (intent == null) intent = new Intent();
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (!id.isEmpty()) intent.putExtra("mjh_open_job", id);

            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            int req = smart
                ? 1000000 + Math.abs(id.hashCode() % 400000)
                : 500000 + Math.abs(id.hashCode() % 400000);
            PendingIntent pi = PendingIntent.getActivity(ctx, req, intent, flags);

            NotificationCompat.Builder b = new NotificationCompat.Builder(
                ctx, smart ? SMART_CHANNEL_ID : CHANNEL_ID)
                .setSmallIcon(smart ? R.drawable.ic_stat_smart : R.drawable.ic_stat_autox)
                .setLargeIcon(BitmapFactory.decodeResource(ctx.getResources(),
                    smart ? R.drawable.ic_notif_smart_large : R.drawable.ic_notif_large))
                .setColor(smart ? 0xFF7C5CFF : 0xFF14E0B4)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .setContentIntent(pi);
            if (Build.VERSION.SDK_INT < 26) b.setDefaults(NotificationCompat.DEFAULT_ALL);

            nm.notify(req, b.build());
        } catch (Exception ignored) {}
    }

    /** Résumé : toucher ouvre un onglet précis (ex. « new »). */
    static void notifyTabNow(Context ctx, String title, String text, String tab, boolean smart) {
        try {
            ensureChannel(ctx);
            if (!notificationsEnabled(ctx)) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent intent = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            if (intent == null) intent = new Intent();
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            if (tab != null && !tab.isEmpty()) intent.putExtra("mjh_open_tab", tab);

            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            int req = smart ? 1400001 : 400001;
            PendingIntent pi = PendingIntent.getActivity(ctx, req, intent, flags);

            NotificationCompat.Builder b = new NotificationCompat.Builder(
                ctx, smart ? SMART_CHANNEL_ID : CHANNEL_ID)
                .setSmallIcon(smart ? R.drawable.ic_stat_smart : R.drawable.ic_stat_autox)
                .setLargeIcon(BitmapFactory.decodeResource(ctx.getResources(),
                    smart ? R.drawable.ic_notif_smart_large : R.drawable.ic_notif_large))
                .setColor(smart ? 0xFF7C5CFF : 0xFF14E0B4)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .setContentIntent(pi);
            if (Build.VERSION.SDK_INT < 26) b.setDefaults(NotificationCompat.DEFAULT_ALL);

            nm.notify(req, b.build());
        } catch (Exception ignored) {}
    }

    static void notifyNow(Context ctx, String title, String text) {
        notifyTabNow(ctx, title, text, "", false);
    }

    /** Notification d'alerte intelligente : canal et icône volontairement différents. */
    static void notifySmartNow(Context ctx, String title, String text) {
        notifyTabNow(ctx, title, text, "", true);
    }

    /**
     * Notification Marchés publics : icône ambre dédiée et lien direct vers
     * l'offre. L'identifiant est transmis à MainActivity via l'extra
     * « mjh_open_marche » puis stocké pour la WebView.
     */
    static void notifyMarcheNow(Context ctx, String title, String text, String marcheId) {
        try {
            ensureMarchesChannel(ctx);
            if (!notificationsEnabled(ctx)) return;
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            Intent intent = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            if (intent == null) intent = new Intent();
            intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            String id = marcheId == null ? "" : marcheId.trim();
            if (!id.isEmpty()) intent.putExtra("mjh_open_marche", id);

            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            int req = id.isEmpty() ? 90001 : 90000 + (id.hashCode() & 0x7fffffff) % 90000;
            PendingIntent pi = PendingIntent.getActivity(ctx, req, intent, flags);

            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, MARCHES_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_marches)
                .setLargeIcon(BitmapFactory.decodeResource(ctx.getResources(), R.drawable.ic_notif_large))
                .setColor(0xFFFFB300)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setOnlyAlertOnce(false)
                .setAutoCancel(true)
                .setContentIntent(pi);

            nm.notify(req, b.build());
        } catch (Exception ignored) {}
    }
}
