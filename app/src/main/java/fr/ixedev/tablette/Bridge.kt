package fr.ixedev.tablette

import android.app.Activity
import android.content.Intent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import org.json.JSONObject
import kotlin.concurrent.thread

/** Fonctions appelées depuis les pages HTML (accueil et IPTV) sous le nom « Android ». */
class Bridge(private val act: Activity, private val web: WebView) {
    private val prefs = Prefs.of(act)

    @JavascriptInterface fun launch(id: String): Boolean = Apps.launch(act, id)

    @JavascriptInterface fun installed(): String = Apps.installedJson(act)

    @JavascriptInterface fun openIptv() {
        act.startActivity(Intent(act, IptvActivity::class.java))
    }

    @JavascriptInterface fun openTwitch() {
        act.startActivity(Intent(act, TwitchActivity::class.java))
    }

    @JavascriptInterface fun openPanel() {
        if (OverlayService.isOn()) OverlayService.send(act, OverlayService.ACTION_TOGGLE_PANEL)
        else askOverlay()
    }

    /** Vérifie s'il existe une nouvelle version, puis appelle `callback(json)`. */
    @JavascriptInterface fun checkUpdate(callback: String) {
        thread {
            val r = Updater.check(act)
            act.runOnUiThread { web.evaluateJavascript("$callback(${JSONObject.quote(r)})", null) }
        }
    }

    @JavascriptInterface fun installUpdate(url: String) {
        act.runOnUiThread { Updater.install(act, url) }
    }

    /** Page « Infos de l'appli » (menu ⋮ → Autoriser les paramètres restreints). */
    @JavascriptInterface fun appInfo() {
        act.runOnUiThread {
            try {
                act.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + act.packageName)))
            } catch (_: Exception) { }
        }
    }

    /** Vrai une seule fois après « Mises à jour » dans le panneau. */
    @JavascriptInterface fun consumeForceCheck(): Boolean {
        val v = prefs.getBoolean("forceCheck", false)
        if (v) prefs.edit().putBoolean("forceCheck", false).apply()
        return v
    }

    /** Nom du paquet de Launcher3 s'il est encore actif, sinon "". */
    @JavascriptInterface fun launcher3(): String {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return act.packageManager.queryIntentActivities(home, 0)
            .map { it.activityInfo.packageName }
            .firstOrNull { it.contains("launcher3", true) } ?: ""
    }

    /** État de l'accueil : {"pkgs":["com.android.launcher3"],"isDefault":true} */
    @JavascriptInterface fun launcherInfo(): String =
        JSONObject().put("pkgs", org.json.JSONArray(Apps.otherLaunchers(act)))
            .put("isDefault", Apps.isDefaultHome(act)).toString()

    /** Désactive Launcher3 (droits root nécessaires). Rappelle callback("OK") ou callback("NOSU"). */
    @JavascriptInterface fun fixLauncher(callback: String) {
        thread {
            val pkgs = Apps.otherLaunchers(act)
            val cmd = (pkgs.map { "pm disable-user --user 0 $it" } +
                "cmd package set-home-activity ${act.packageName}/.MainActivity").joinToString("; ")
            val ok = Apps.su(cmd) && Apps.otherLaunchers(act).isEmpty()
            act.runOnUiThread { web.evaluateJavascript("$callback(${JSONObject.quote(if (ok) "OK" else "NOSU")})", null) }
        }
    }

    @JavascriptInterface fun openHomeSettings() {
        act.runOnUiThread {
            try { act.startActivity(Intent(android.provider.Settings.ACTION_HOME_SETTINGS)) }
            catch (_: Exception) { act.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
    }

    /** Ouvre la page « Infos de l'appli » d'un paquet (Forcer l'arrêt / Désactiver). */
    @JavascriptInterface fun openAppInfo(pkg: String) {
        act.runOnUiThread {
            try {
                act.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg")))
            } catch (_: Exception) { }
        }
    }

    @JavascriptInterface fun version(): Int = Updater.currentVersion(act)

    @JavascriptInterface fun hasOverlay(): Boolean = OverlayService.isOn()

    @JavascriptInterface fun askOverlay() {
        act.runOnUiThread {
            Toast.makeText(act, "Accessibilité → Tablette → active-le, puis reviens", Toast.LENGTH_LONG).show()
            OverlayService.ask(act)
        }
    }

    /** Requête POST (Twitch) : headers en JSON {"Nom":"valeur"}. */
    @JavascriptInterface fun httpPost(url: String, body: String, headersJson: String, callback: String) {
        thread {
            val r = try {
                val h = JSONObject(headersJson)
                val map = h.keys().asSequence().associateWith { h.getString(it) }
                Http.request(url, body, map)
            } catch (e: Exception) { "ERR:" + (e.message ?: e.javaClass.simpleName) }
            act.runOnUiThread {
                web.evaluateJavascript("$callback(${JSONObject.quote(r)})", null)
            }
        }
    }

    @JavascriptInterface fun androidMode() {
        OverlayService.instance?.let { s -> s.handler.post { s.enterAndroidMode() } }
        act.runOnUiThread {
            Kiosk.leave(act)
            if (!Apps.androidMode(act)) Toast.makeText(act, "Accueil Android introuvable", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Mode système ----------

    @JavascriptInterface fun sysState(): String = JSONObject()
        .put("owner", Kiosk.isOwner(act))
        .put("shizuku", Kiosk.shizukuRunning())
        .put("allowed", Kiosk.shizukuAllowed())
        .put("shizukuInstalled", try { act.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true } catch (_: Exception) { false })
        .put("cmd", Kiosk.CMD).toString()

    /** Active le mode système avec Shizuku. Rappelle callback("OK"), "NOSHIZUKU", "DENIED" ou "ERR:texte". */
    @JavascriptInterface fun sysSetup(callback: String) {
        fun reply(r: String) = act.runOnUiThread {
            if (r == "OK") Kiosk.enter(act)
            web.evaluateJavascript("$callback(${JSONObject.quote(r)})", null)
        }
        fun run() = thread {
            if (Kiosk.isOwner(act)) { reply("OK"); return@thread }
            val (ok, out) = Kiosk.shizukuExec(Kiosk.CMD)
            reply(if (ok || Kiosk.isOwner(act)) "OK" else "ERR:$out")
        }
        if (!Kiosk.shizukuRunning()) { reply("NOSHIZUKU"); return }
        if (Kiosk.shizukuAllowed()) { run(); return }
        act.runOnUiThread {
            val l = object : rikka.shizuku.Shizuku.OnRequestPermissionResultListener {
                override fun onRequestPermissionResult(requestCode: Int, grantResult: Int) {
                    rikka.shizuku.Shizuku.removeRequestPermissionResultListener(this)
                    if (grantResult == android.content.pm.PackageManager.PERMISSION_GRANTED) run() else reply("DENIED")
                }
            }
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(l)
            try { rikka.shizuku.Shizuku.requestPermission(57) } catch (e: Throwable) { reply("ERR:" + e.message) }
        }
    }

    @JavascriptInterface fun sysDisable() { act.runOnUiThread { Kiosk.disable(act) } }

    @JavascriptInterface fun openAccounts() {
        act.runOnUiThread {
            Kiosk.leave(act)
            try { act.startActivity(Intent(android.provider.Settings.ACTION_SYNC_SETTINGS)) }
            catch (_: Exception) { act.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS)) }
        }
    }

    @JavascriptInterface fun openShizuku() {
        act.runOnUiThread {
            val i = act.packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=moe.shizuku.privileged.api"))
            try { act.startActivity(i) } catch (_: Exception) { }
        }
    }

    /** Rapports de blocage (voir Watchdog). */
    @JavascriptInterface fun anrReport(): String = prefs.getString("anr", "[]") ?: "[]"

    @JavascriptInterface fun copyAnr() {
        val txt = try {
            val a = org.json.JSONArray(prefs.getString("anr", "[]"))
            (0 until a.length()).joinToString("\n\n") { k ->
                val o = a.getJSONObject(k)
                "Blocage v${o.optLong("version")} — ${java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.FRANCE).format(java.util.Date(o.optLong("time")))} — ${o.optString("where")}\n${o.optString("stack")}"
            }
        } catch (_: Exception) { "" }
        act.runOnUiThread {
            val cm = act.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Rapport Tablette", txt))
            Toast.makeText(act, "Rapport copié : colle-le dans Claude", Toast.LENGTH_LONG).show()
        }
    }

    @JavascriptInterface fun clearAnr() { prefs.edit().putString("anr", "[]").apply() }

    @JavascriptInterface fun toast(msg: String) {
        act.runOnUiThread { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() }
    }

    @JavascriptInterface fun get(key: String): String = prefs.getString(key, "") ?: ""

    @JavascriptInterface fun set(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    /** Télécharge une adresse en arrière-plan, puis appelle la fonction JS `callback(texte)`. Erreur : texte qui commence par "ERR:". */
    @JavascriptInterface fun httpGet(url: String, callback: String) {
        thread {
            val r = try { Http.get(url) } catch (e: Exception) { "ERR:" + (e.message ?: e.javaClass.simpleName) }
            act.runOnUiThread {
                web.evaluateJavascript("$callback(${JSONObject.quote(r)})", null)
            }
        }
    }

    /** Lecture avec plusieurs qualités au choix (Twitch) : qualities = [{"label":"720p30","url":"…"}]. */
    @JavascriptInterface fun playLive(title: String, qualities: String, index: Int) {
        val arr = org.json.JSONArray(qualities)
        if (arr.length() == 0) return
        val i = index.coerceIn(0, arr.length() - 1)
        act.startActivity(Intent(act, PlayerActivity::class.java)
            .putExtra("url", arr.getJSONObject(i).getString("url"))
            .putExtra("title", title)
            .putExtra("qualities", qualities)
            .putExtra("qi", i)
            .putExtra("live", true))
    }

    @JavascriptInterface fun play(url: String, title: String) {
        act.startActivity(Intent(act, PlayerActivity::class.java).putExtra("url", url).putExtra("title", title))
    }

    /** Connexion / déconnexion du compte Twitch. */
    @JavascriptInterface fun twitchLogin() {
        act.startActivity(Intent(act, TwitchLoginActivity::class.java))
    }

    /** Récupère le jeton d'intégrité de Twitch, puis rappelle callback("OK") ou callback("ERR:…"). */
    @JavascriptInterface fun twitchIntegrity(callback: String) {
        act.runOnUiThread {
            TwitchWeb.fetchIntegrity(act) { r ->
                web.evaluateJavascript("$callback(${JSONObject.quote(r)})", null)
            }
        }
    }

    @JavascriptInterface fun twitchLogout() {
        prefs.edit().remove("twAuth").remove("twUser").remove("twInt").apply()
        act.runOnUiThread {
            android.webkit.CookieManager.getInstance().removeAllCookies(null)
            android.webkit.CookieManager.getInstance().flush()
        }
    }

    @JavascriptInterface fun close() {
        act.runOnUiThread { act.finish() }
    }
}
