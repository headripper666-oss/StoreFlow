package fr.renaud.storeflow;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/** L'appli se remplace elle-même par la version publiée, sans navigateur ni fichier à ouvrir. */
@CapacitorPlugin(name = "MiseAJour")
public class MiseAJour extends Plugin {

    @PluginMethod
    @SuppressWarnings("deprecation") // versionCode suffit : nos numéros sont petits
    public void version(PluginCall call) throws PackageManager.NameNotFoundException {
        PackageInfo p = getContext().getPackageManager().getPackageInfo(getContext().getPackageName(), 0);
        call.resolve(new JSObject().put("code", p.versionCode).put("version", p.versionName));
    }

    @PluginMethod
    public void installer(PluginCall call) {
        Context ctx = getContext();
        if (Build.VERSION.SDK_INT >= 26 && !ctx.getPackageManager().canRequestPackageInstalls()) {
            getActivity().startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.getPackageName())));
            call.reject("Autorisation nécessaire", "AUTORISATION");
            return;
        }
        Installeur.installer(ctx, (ecran) -> getActivity().startActivity(ecran), ctx.getPackageName(), call.getString("url"), new Installeur.Suivi() {
            @Override
            public void progres(String etape, int pct) {
                notifyListeners("progres", new JSObject().put("etape", etape).put("pct", pct));
            }

            @Override
            public void fini(String code) {
                if (code == null) call.resolve(); else call.reject("Installation impossible", code);
            }
        });
    }
}
