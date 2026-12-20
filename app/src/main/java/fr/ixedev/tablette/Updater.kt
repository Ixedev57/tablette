package fr.ixedev.tablette

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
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
                val uri = FileProvider.getUriForFile(act, act.packageName + ".files", file)
                val i = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                act.runOnUiThread { act.startActivity(i) }
            } catch (e: Exception) {
                act.runOnUiThread {
                    Toast.makeText(act, "Mise à jour impossible : " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
