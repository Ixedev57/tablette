package fr.ixedev.tablette

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

/**
 * Twitch demande, pour les requêtes faites avec ton compte, un « jeton d'intégrité »
 * que seule sa page web sait fabriquer. On ouvre donc twitch.tv en arrière-plan (invisible),
 * on lit les en-têtes que la page envoie, et on les réutilise.
 */
object TwitchWeb {
    private var busy = false

    fun fetchIntegrity(act: Activity, done: (String) -> Unit) {
        if (busy) { done("ERR:déjà en cours"); return }
        busy = true
        val h = Handler(Looper.getMainLooper())
        val web = WebView(act)
        Ui.setupWebView(web)
        web.alpha = 0f
        var finished = false
        fun finish(r: String) {
            if (finished) return
            finished = true
            busy = false
            h.removeCallbacksAndMessages(null)
            h.post {
                try { (web.parent as? ViewGroup)?.removeView(web) } catch (_: Exception) { }
                web.destroy()
                done(r)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (req.url.host == "gql.twitch.tv") {
                    val hs = req.requestHeaders.mapKeys { it.key.lowercase() }
                    val integ = hs["client-integrity"]
                    if (!integ.isNullOrEmpty()) {
                        val o = JSONObject()
                            .put("integrity", integ)
                            .put("deviceId", hs["x-device-id"] ?: "")
                            .put("session", hs["client-session-id"] ?: "")
                            .put("version", hs["client-version"] ?: "")
                            .put("ua", hs["user-agent"] ?: "")
                            .put("time", System.currentTimeMillis())
                        Prefs.of(act).edit().putString("twInt", o.toString()).apply()
                        finish("OK")
                    }
                }
                return null
            }
        }
        try {
            (act.window.decorView as ViewGroup).addView(web, ViewGroup.LayoutParams(4, 4))
        } catch (_: Exception) { }
        web.loadUrl("https://www.twitch.tv/directory/following")
        h.postDelayed({ finish("ERR:Twitch n'a pas répondu") }, 30000)
    }
}
