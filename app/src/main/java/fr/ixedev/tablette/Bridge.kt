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
        if (android.provider.Settings.canDrawOverlays(act)) OverlayService.send(act, OverlayService.ACTION_TOGGLE_PANEL)
        else askOverlay()
    }

    @JavascriptInterface fun hasOverlay(): Boolean = android.provider.Settings.canDrawOverlays(act)

    @JavascriptInterface fun askOverlay() {
        act.runOnUiThread {
            Toast.makeText(act, "Active « Tablette » dans la liste, puis reviens", Toast.LENGTH_LONG).show()
            Apps.askOverlay(act)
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
        act.runOnUiThread {
            if (!Apps.androidMode(act)) Toast.makeText(act, "Accueil Android introuvable", Toast.LENGTH_SHORT).show()
        }
    }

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

    @JavascriptInterface fun play(url: String, title: String) {
        act.startActivity(Intent(act, PlayerActivity::class.java).putExtra("url", url).putExtra("title", title))
    }

    @JavascriptInterface fun close() {
        act.runOnUiThread { act.finish() }
    }
}
