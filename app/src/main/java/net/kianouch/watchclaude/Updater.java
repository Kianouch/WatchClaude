package net.kianouch.watchclaude;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/**
 * Mise à jour intégrée : lit la dernière « release » publique du dépôt GitHub,
 * télécharge l'APK et la confie à l'installateur d'Android.
 *
 * Sécurité :
 * - HTTPS uniquement, adresses de github.com seulement ;
 * - Android n'installe la mise à jour que si elle est signée avec la même clé
 *   que l'appli déjà installée (clé gardée dans les Secrets GitHub).
 */
final class Updater {

    static final String REPO = "Kianouch/WatchClaude";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final String PREF_LAST_CHECK = "last_update_check";
    private static final long CHECK_EVERY_MS = 60L * 60 * 1000;          // au retour dans l'appli : 1 h
    static final String EXTRA_OFFER = "net.kianouch.watchclaude.OFFER_UPDATE";
    static final String CHANNEL = "updates";
    static final int NOTIF_ID = 4242;
    private static final int JOB_ID = 4243;
    private static final long JOB_EVERY_MS = 3L * 60 * 60 * 1000;        // en arrière-plan : 3 h
    private static final String PREF_NOTIFIED = "update_notified_version";

    private final Activity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean busy;

    Updater(Activity activity) {
        this.activity = activity;
    }

    /** Vérification discrète au lancement / retour dans l'appli, au plus une fois par heure. */
    void checkDaily(SharedPreferences prefs) {
        long now = System.currentTimeMillis();
        if (now - prefs.getLong(PREF_LAST_CHECK, 0) < CHECK_EVERY_MS) return;
        prefs.edit().putLong(PREF_LAST_CHECK, now).apply();
        check(false);
    }

    /** Dernière release publiée : {version, url de l'APK, notes}, ou null si rien d'exploitable. */
    static String[] fetchLatest() throws Exception {
        JSONObject release = new JSONObject(readText(API));
        String tag = release.optString("tag_name");              // ex. « v0.6 »
        String remote = tag.startsWith("v") ? tag.substring(1) : tag;
        String apkUrl = findApk(release.optJSONArray("assets"));
        if (apkUrl == null) return null;
        return new String[]{remote, apkUrl, release.optString("body", "").trim()};
    }

    static String installedVersion(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    // ------------------------------------------------ vérification en arrière-plan + notification

    /** Programme la vérification toutes les 3 h (réseau requis), même appli fermée. */
    static void schedule(Context ctx) {
        JobScheduler js = ctx.getSystemService(JobScheduler.class);
        if (js == null || js.getPendingJob(JOB_ID) != null) return;
        js.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(ctx, UpdateJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(JOB_EVERY_MS)
                .setPersisted(true)
                .build());
    }

    /** Appelé par UpdateJob : notifie une seule fois par nouvelle version. */
    static void backgroundCheck(Context ctx) throws Exception {
        String[] latest = fetchLatest();
        if (latest == null || versionCode(latest[0]) <= versionCode(installedVersion(ctx))) return;
        SharedPreferences prefs = ctx.getSharedPreferences("watchclaude", Context.MODE_PRIVATE);
        if (latest[0].equals(prefs.getString(PREF_NOTIFIED, ""))) return;
        prefs.edit().putString(PREF_NOTIFIED, latest[0]).apply();
        if (MainActivity.current != null) {
            // Appli ouverte : on propose directement l'installation.
            new Handler(Looper.getMainLooper()).post(() -> {
                MainActivity a = MainActivity.current;
                if (a != null) a.offerUpdateNow();
            });
            return;
        }
        Intent open = new Intent(ctx, MainActivity.class).putExtra(EXTRA_OFFER, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(ctx, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        notify(ctx, new Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("WatchClaude " + latest[0] + " est disponible")
                .setContentText("Touche pour installer la mise à jour")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build());
    }

    static void notify(Context ctx, Notification n) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Mises à jour",
                NotificationManager.IMPORTANCE_DEFAULT));
        try {
            nm.notify(NOTIF_ID, n);
        } catch (SecurityException ignored) {
            // notifications refusées : la vérification au retour dans l'appli prend le relais
        }
    }

    /** @param manual true : menu « Mises à jour », on répond même s'il n'y a rien de neuf. */
    void check(boolean manual) {
        if (busy) return;
        busy = true;
        if (manual) toast("Recherche d'une mise à jour…");
        new Thread(() -> {
            try {
                String[] latest = fetchLatest();
                String local = installedVersion(activity);
                if (latest != null && versionCode(latest[0]) > versionCode(local)) {
                    main.post(() -> offer(latest[0], local, latest[2], latest[1]));
                } else if (manual) {
                    toast("Tu as déjà la dernière version (" + local + ")");
                }
            } catch (Exception e) {
                if (manual) toast("Impossible de vérifier les mises à jour (réseau ?)");
            } finally {
                busy = false;
            }
        }).start();
    }

    private AlertDialog offerDialog;

    private void offer(String remote, String local, String notes, String apkUrl) {
        if (activity.isFinishing() || (offerDialog != null && offerDialog.isShowing())) return;
        NotificationManager nm = activity.getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_ID);
        String msg = "Version installée : " + local + "\nNouvelle version : " + remote;
        if (!notes.isEmpty()) msg += "\n\n" + (notes.length() > 600 ? notes.substring(0, 600) + "…" : notes);
        offerDialog = new AlertDialog.Builder(activity)
                .setTitle("Mise à jour de WatchClaude")
                .setMessage(msg)
                .setPositiveButton("Installer", (d, w) -> startInstall(apkUrl))
                .setNegativeButton("Plus tard", null)
                .show();
    }

    private void startInstall(String apkUrl) {
        // Android demande une fois l'autorisation « installer des applis inconnues » pour WatchClaude.
        if (Build.VERSION.SDK_INT >= 26 && !activity.getPackageManager().canRequestPackageInstalls()) {
            toast("Autorise WatchClaude à installer des applis, puis relance la mise à jour (menu ⋯ > Mises à jour)");
            activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.getPackageName())));
            return;
        }
        // Fenêtre avec barre d'avancement
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setIndeterminate(true);
        TextView label = new TextView(activity);
        label.setGravity(Gravity.END);
        label.setTextSize(16);
        label.setText("Connexion…");
        box.addView(bar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(label);
        final boolean[] cancelled = {false};
        AlertDialog progress = new AlertDialog.Builder(activity)
                .setTitle("Téléchargement de la mise à jour")
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("Annuler", (d, w) -> cancelled[0] = true)
                .show();
        new Thread(() -> {
            PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
            int sessionId = -1;
            try {
                PackageInstaller.SessionParams params =
                        new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(activity.getPackageName());
                sessionId = installer.createSession(params);
                try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                    HttpsURLConnection c = open(apkUrl);
                    long total = c.getContentLengthLong();
                    try (InputStream in = c.getInputStream();
                         OutputStream out = session.openWrite("watchclaude.apk", 0, total)) {
                        byte[] buf = new byte[256 * 1024];
                        long done = 0;
                        int lastPct = -1;
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            if (cancelled[0]) throw new InterruptedException("annulé");
                            out.write(buf, 0, n);
                            done += n;
                            int pct = total > 0 ? (int) (done * 100 / total) : -1;
                            if (pct != lastPct) {
                                lastPct = pct;
                                final long d = done;
                                main.post(() -> {
                                    if (pct >= 0) {
                                        bar.setIndeterminate(false);
                                        bar.setProgress(pct);
                                        label.setText(pct + " %  ·  " + mb(d) + " / " + mb(total) + " Mo");
                                    } else {
                                        label.setText(mb(d) + " Mo");
                                    }
                                });
                            }
                        }
                        session.fsync(out);
                    }
                    main.post(() -> {
                        bar.setIndeterminate(true);
                        label.setText("Installation…");
                    });
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    PendingIntent pi = PendingIntent.getBroadcast(activity, sessionId,
                            new Intent(activity, InstallReceiver.class), flags);
                    session.commit(pi.getIntentSender());
                }
                main.post(progress::dismiss);
            } catch (Exception e) {
                main.post(progress::dismiss);
                if (sessionId != -1) {
                    try {
                        installer.abandonSession(sessionId);
                    } catch (Exception ignored) {
                    }
                }
                toast(cancelled[0] ? "Mise à jour annulée" : "La mise à jour a échoué : " + e.getMessage());
            }
        }).start();
    }

    // ---------------------------------------------------------------- outils

    private static String mb(long bytes) {
        return String.valueOf(Math.round(bytes / 1048576.0));
    }

    /** Même règle que app/build.gradle : 0.6 -> 6, 1.2 -> 102. */
    static int versionCode(String v) {
        try {
            String[] p = v.trim().split("\\.");
            return Integer.parseInt(p[0]) * 100 + (p.length > 1 ? Integer.parseInt(p[1]) : 0);
        } catch (Exception e) {
            return -1;
        }
    }

    /**
     * APK qui correspond au processeur de la montre : les releases en ont une par type
     * (…-armeabi-v7a.apk, …-arm64-v8a.apk). On suit l'ordre de préférence d'Android ;
     * à défaut, une APK universelle (sans type dans le nom, comme la 0.2).
     */
    private static String findApk(JSONArray assets) {
        if (assets == null) return null;
        String universal = null;
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        String[] abis = Build.SUPPORTED_ABIS;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String name = a.optString("name");
            String url = a.optString("browser_download_url");
            if (!name.endsWith(".apk") || !url.startsWith("https://github.com/" + REPO + "/releases/download/")) {
                continue;
            }
            boolean typed = false;
            for (int r = 0; r < abis.length; r++) {
                if (name.endsWith("-" + abis[r] + ".apk")) {
                    typed = true;
                    if (r < bestRank) {
                        bestRank = r;
                        best = url;
                    }
                }
            }
            if (!typed && !name.matches(".*-(armeabi-v7a|arm64-v8a|x86|x86_64)\\.apk")) universal = url;
        }
        return best != null ? best : universal;
    }

    private static HttpsURLConnection open(String url) throws Exception {
        URL u = new URL(url);
        if (!"https".equals(u.getProtocol())) throw new SecurityException("HTTPS obligatoire");
        HttpsURLConnection c = (HttpsURLConnection) u.openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true); // github.com -> stockage GitHub, toujours en HTTPS
        c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream");
        c.setRequestProperty("User-Agent", "WatchClaude");
        if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
        if (!"https".equals(c.getURL().getProtocol())) throw new SecurityException("Redirection non HTTPS");
        return c;
    }

    private static String readText(String url) throws Exception {
        HttpsURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString(StandardCharsets.UTF_8.name());
        }
    }

    private void toast(String msg) {
        main.post(() -> Toast.makeText(activity, msg, Toast.LENGTH_LONG).show());
    }
}
