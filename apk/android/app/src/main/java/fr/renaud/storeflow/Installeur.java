package fr.renaud.storeflow;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.core.content.ContextCompat;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;

/**
 * Télécharge un APK sur le PC N150, vérifie qu'il est signé avec notre clé, puis le fait installer par Android.
 * Même fichier dans toutes les applis : le modifier dans AppLaunch/coquille/java, puis relancer « pnpm coquille ».
 */
final class Installeur {

    static final String ADRESSE = "http://(192\\.168\\.1\\.200|192\\.168\\.27\\.65):\\d+/[\\w./%-]+\\.apk";

    interface Suivi {
        void progres(String etape, int pct);

        /** `code` : null si l'appli est installée, sinon ANNULE, RESEAU, FICHIER, CONFLIT, STOCKAGE ou AUTRE. */
        void fini(String code);
    }

    private static boolean enCours;

    private Installeur() {}

    /** `ecran` ouvre la confirmation d'Android, quand il en demande une. */
    static void installer(Context ctx, java.util.function.Consumer<Intent> ecran, String id, String url, Suivi suivi) {
        if (id == null || url == null || !url.matches(ADRESSE)) { suivi.fini("FICHIER"); return; }
        synchronized (Installeur.class) {
            if (enCours) { suivi.fini("AUTRE"); return; }
            enCours = true;
        }
        Suivi seul = new Suivi() {
            @Override
            public void progres(String etape, int pct) { suivi.progres(etape, pct); }

            @Override
            public void fini(String code) {
                synchronized (Installeur.class) { enCours = false; }
                suivi.fini(code);
            }
        };
        new Thread(() -> {
            File apk = new File(ctx.getCacheDir(), "installation.apk");
            try {
                telecharger(url, apk, seul);
            } catch (IOException e) {
                seul.fini("RESEAU");
                return;
            }
            if (!deNous(ctx, apk, id)) { seul.fini("FICHIER"); return; }
            try {
                poser(ctx, ecran, apk, id, seul);
            } catch (IOException | RuntimeException e) {
                seul.fini("AUTRE");
            }
        }).start();
    }

    private static void telecharger(String url, File apk, Suivi suivi) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(false);
        try {
            if (c.getResponseCode() != 200) throw new IOException("statut " + c.getResponseCode());
            long total = c.getContentLength(), lu = 0;
            int avant = -1;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(apk)) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) {
                    out.write(b, 0, n);
                    lu += n;
                    int pct = total > 0 ? (int) (lu * 100 / total) : 0;
                    if (pct != avant) suivi.progres("telechargement", avant = pct);
                }
            }
            if (total > 0 && lu != total) throw new IOException("fichier incomplet");
        } finally {
            c.disconnect();
        }
    }

    /** Un APK complet, qui est bien l'appli attendue, signé avec notre clé : l'échange est en HTTP simple. */
    @SuppressWarnings("deprecation") // GET_SIGNATURES est le seul qui lit un fichier APK sur toutes les versions d'Android
    static boolean deNous(Context ctx, File apk, String id) {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo lui = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNATURES);
        try {
            PackageInfo nous = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            return lui != null && id.equals(lui.packageName) && lui.signatures != null && lui.signatures.length > 0 && Arrays.equals(lui.signatures, nous.signatures);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static void poser(Context ctx, java.util.function.Consumer<Intent> ecran, File apk, String id, Suivi suivi) throws IOException {
        suivi.progres("installation", 100);
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(id);
        // Android 12 et plus : une mise à jour ne redemande rien si c'est nous qui avions installé l'appli.
        if (Build.VERSION.SDK_INT >= 31) p.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
        int numero = pi.createSession(p);
        String action = ctx.getPackageName() + ".INSTALLATION." + numero;
        BroadcastReceiver retour = new BroadcastReceiver() {
            @Override
            @SuppressWarnings("deprecation")
            public void onReceive(Context c, Intent i) {
                int etat = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (etat == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirmer = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirmer != null) ecran.accept(confirmer);
                    return;
                }
                c.unregisterReceiver(this);
                suivi.fini(code(etat));
            }
        };
        try (PackageInstaller.Session s = pi.openSession(numero)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("appli", 0, apk.length())) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                s.fsync(out);
            }
            ContextCompat.registerReceiver(ctx.getApplicationContext(), retour, new IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED);
            int drapeaux = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            s.commit(PendingIntent.getBroadcast(ctx, numero, new Intent(action).setPackage(ctx.getPackageName()), drapeaux).getIntentSender());
        }
    }

    private static String code(int etat) {
        switch (etat) {
            case PackageInstaller.STATUS_SUCCESS: return null;
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "ANNULE";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "CONFLIT";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "STOCKAGE";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "FICHIER";
            default: return "AUTRE";
        }
    }
}
