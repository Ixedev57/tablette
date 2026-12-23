package fr.ixedev.tablette

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/**
 * Lecture vidéo avec le moteur de VLC, décodage logiciel forcé :
 * le décodeur matériel d'Android ne fonctionne pas sur ce PC (image noire sur Twitch/IPTV).
 */
class PlayerActivity : Activity() {
    private var libVlc: LibVLC? = null
    private var player: MediaPlayer? = null
    private lateinit var info: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val hideInfo = Runnable { info.visibility = View.GONE; scoresBtn?.visibility = View.GONE }
    private var side: android.webkit.WebView? = null
    private var scoresBtn: TextView? = null

    private fun dpx(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun setSide(open: Boolean) {
        side?.visibility = if (open) View.VISIBLE else View.GONE
        // Masquée : la page ne tourne plus (pas de requêtes ni de calculs inutiles)
        if (open) side?.onResume() else side?.onPause()
        side?.evaluateJavascript("window.setActive && setActive($open)", null)
        scoresBtn?.text = if (open) "Masquer les scores" else "Scores"
        Prefs.of(this).edit().putBoolean("sideOpen", open).apply()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val url = intent.getStringExtra("url") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: ""

        // Vidéo à gauche, colonne de scores à droite (masquable)
        val root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        val row = android.widget.LinearLayout(this)
        row.orientation = android.widget.LinearLayout.HORIZONTAL
        root.addView(row, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        val videoBox = FrameLayout(this)
        row.addView(videoBox, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        val video = VLCVideoLayout(this)
        videoBox.addView(video, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        val sideWeb = android.webkit.WebView(this)
        Ui.setupWebView(sideWeb)
        sideWeb.addJavascriptInterface(Bridge(this, sideWeb), "Android")
        sideWeb.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface fun hide() = runOnUiThread { setSide(false) }
        }, "Side")
        side = sideWeb
        val sideW = (resources.displayMetrics.widthPixels * 0.27f).toInt().coerceAtLeast(dpx(240))
        row.addView(sideWeb, android.widget.LinearLayout.LayoutParams(sideW, android.widget.LinearLayout.LayoutParams.MATCH_PARENT))
        sideWeb.loadUrl("file:///android_asset/side/index.html")

        val btn = TextView(this).apply {
            text = "Scores"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            setPadding(dpx(16), dpx(10), dpx(16), dpx(10))
            setOnClickListener { setSide(side?.visibility != View.VISIBLE) }
        }
        val blp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        blp.gravity = Gravity.TOP or Gravity.END
        blp.setMargins(dpx(12), dpx(12), dpx(12), dpx(12))
        videoBox.addView(btn, blp)
        scoresBtn = btn
        setSide(Prefs.of(this).getBoolean("sideOpen", false))

        info = TextView(this)
        info.setTextColor(Color.WHITE)
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        info.setBackgroundColor(Color.argb(150, 0, 0, 0))
        info.setPadding(32, 20, 32, 20)
        info.text = "$title\nChargement…"
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.TOP or Gravity.START
        lp.setMargins(24, 24, 24, 24)
        videoBox.addView(info, lp)
        // Toucher = infos ; glisser vers la gauche = menu de réglages ; vers la droite = quitter le lecteur
        val gd = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: android.view.MotionEvent): Boolean = true
            override fun onSingleTapUp(e: android.view.MotionEvent): Boolean { showInfo(title); return true }
            override fun onFling(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, vx: Float, vy: Float): Boolean {
                val start = e1 ?: return false
                val dx = e2.x - start.x; val dy = e2.y - start.y
                if (kotlin.math.abs(dx) < dpx(90) || kotlin.math.abs(dy) > kotlin.math.abs(dx) * 0.5f) return false
                if (dx < 0) OverlayService.send(this@PlayerActivity, OverlayService.ACTION_TOGGLE_PANEL) else finish()
                return true
            }
        })
        videoBox.setOnTouchListener { _, ev -> gd.onTouchEvent(ev) }
        setContentView(root)

        val vlc = LibVLC(this, arrayListOf(
            "--network-caching=2000",
            "--live-caching=2000",
            "--http-reconnect",
            "--avcodec-skiploopfilter=4",
            "--avcodec-threads=0",
            "--avcodec-fast",
            "--avcodec-hurry-up",
            "--no-sub-autodetect-file"
        ))
        libVlc = vlc
        val mp = MediaPlayer(vlc)
        player = mp
        mp.attachViews(video, null, false, false)
        mp.setEventListener { ev ->
            when (ev.type) {
                MediaPlayer.Event.Playing -> runOnUiThread { showInfo(title) }
                MediaPlayer.Event.EncounteredError -> runOnUiThread {
                    handler.removeCallbacks(hideInfo)
                    info.visibility = View.VISIBLE
                    info.text = "$title\nImpossible de lire ce flux. Appuie sur retour."
                }
                MediaPlayer.Event.EndReached -> runOnUiThread { finish() }
                else -> {}
            }
        }

        val media = Media(vlc, Uri.parse(url))
        media.setHWDecoderEnabled(false, false)
        media.addOption(":network-caching=2000")
        mp.media = media
        media.release()
        mp.play()
    }

    private fun showInfo(title: String) {
        info.text = title
        info.visibility = View.VISIBLE
        scoresBtn?.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 3500)
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) Ui.immersive(this)
    }

    override fun onStop() {
        super.onStop()
        // On quitte le lecteur dès qu'il n'est plus à l'écran (retour, accueil, veille)
        finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        side?.destroy()
        player?.let {
            it.setEventListener(null)
            it.stop()
            it.detachViews()
            it.release()
        }
        libVlc?.release()
        player = null
        libVlc = null
        super.onDestroy()
    }
}
