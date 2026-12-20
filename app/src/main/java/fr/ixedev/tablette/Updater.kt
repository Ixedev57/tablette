package fr.ixedev.tablette

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.pm.PackageInstaller
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Mise à jour depuis les versions publiées sur GitHub (Ixedev57/tablette). */
object Updater {
    private const val LATEST = "https://api.github.com/repos/Ixedev57/tablette/releases/latest"

    @Suppress("DEPRECATION")
    fun currentVersion(act: Activity): Int {
        val info = act.packageManager.getPackageInfo(act.packageName, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode.toInt() else info.versionCode
    }

    /** {"current":3,"latest":4,"url":"…apk"} ; latest = 0 si la vérification échoue. */
    fun check(act: Activity): String {
        val out = JSONObject().put("current", currentVersion(act)).put("latest", 0).put("url", "")
        try {
            val j = JSONObject(Http.get(LATEST))
            val n = j.optString("tag_name").removePrefix("v").toIntOrNull() ?: 0
            val assets = j.optJSONArray("assets")
            var url = ""
            if (assets != null) for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
            }
            out.put("latest", n).put("url", url)
        } catch (_: Exception) { }
        return out.toString()
    }

    /** Télécharge l'APK puis ouvre l'installateur d'Android. */
    fun install(act: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "Autorise « Tablette » à installer des applis, puis retouche Mettre à jour", Toast.LENGTH_LONG).show()
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
            return
        }
        Toast.makeText(act, "Téléchargement de la mise à jour…", Toast.LENGTH_LONG).show()
        thread {
            try {
                val dir = File(act.cacheDir, "maj").apply { mkdirs() }
                val file = File(dir, "tablette.apk")
                val c = URL(url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 15000
                c.readTimeout = 60000
                c.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
                c.disconnect()
                // Installation par « session » (comme un magasin d'applis) :
                // Android 13 ne bloque alors plus l'accessibilité comme « paramètre restreint »
                val pi = act.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                val id = pi.createSession(params)
                pi.openSession(id).use { session ->
                    session.openWrite("tablette.apk", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
                    val pending = PendingIntent.getBroadcast(act, id, Intent(act, InstallReceiver::class.java), flags)
                    session.commit(pending.intentSender)
                }
            } catch (e: Exception) {
                act.runOnUiThread {
                    Toast.makeText(act, "Mise à jour impossible : " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

/** Reçoit l'avancement de l'installation et affiche la confirmation d'Android. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> { }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "erreur inconnue"
                Toast.makeText(context, "Installation échouée : $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
