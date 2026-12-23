package fr.ixedev.tablette

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.Toast

/**
 * Connexion à Twitch : ouvre la vraie page de connexion de Twitch.
 * Tu tapes toi-même ton identifiant et ton mot de passe sur la page de Twitch ;
 * l'appli garde seulement le jeton de session (cookie « auth-token ») dans la tablette.
 */
class TwitchLoginActivity : Activity() {
    private lateinit var web: WebView
    private val handler = Handler(Looper.getMainLooper())
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        Ui.setupWebView(web)
        web.setBackgroundColor(Color.WHITE)
        // Sans « wv » : certaines pages refusent les WebView
        web.settings.userAgentString = web.settings.userAgentString.replace("; wv", "")
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { check() }
        }

        val root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        val cancel = Button(this).apply {
            text = "Annuler"
            setOnClickListener { finish() }
        }
        root.addView(cancel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply { setMargins(0, 40, 16, 0) })
        setContentView(root)
        web.loadUrl("https://www.twitch.tv/login")
        poll()
    }

    private fun poll() {
        if (done) return
        check()
        handler.postDelayed({ poll() }, 1000)
    }

    private fun check() {
        if (done) return
        val c = CookieManager.getInstance().getCookie("https://www.twitch.tv") ?: return
        val tok = c.split(";").map { it.trim() }.firstOrNull { it.startsWith("auth-token=") }
            ?.substringAfter("=")?.takeIf { it.length > 10 } ?: return
        done = true
        Prefs.of(this).edit().putString("twAuth", tok).apply()
        CookieManager.getInstance().flush()
        Toast.makeText(this, "Compte Twitch connecté", Toast.LENGTH_SHORT).show()
        finish()
    }

    override fun onResume() { super.onResume(); Ui.immersive(this) }

    override fun onDestroy() {
        done = true
        handler.removeCallbacksAndMessages(null)
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else finish() }
}
