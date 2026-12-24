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
    private val hideInfo = Runnable { info.visibility = View.GONE; scoresBtn?.visibility = View.GONE; qualityBtn?.visibility = View.GONE }
    private var side: android.webkit.WebView? = null
    private var qualityBtn: TextView? = null
    private val qualities = mutableListOf<Pair<String, String>>()
    private var qi = 0
    private var live = false
    private var retries = 0
    private var currentUrl = ""
    private var titleText = ""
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
        titleText = title
        currentUrl = url
        live = intent.getBooleanExtra("live", false)
        qi = intent.getIntExtra("qi", 0)
        intent.getStringExtra("qualities")?.let { q ->
            try {
                val arr = org.json.JSONArray(q)
                for (k in 0 until arr.length()) arr.getJSONObject(k).let { qualities.add(it.getString("label") to it.getString("url")) }
            } catch (_: Exception) { }
        }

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
        if (qualities.size > 1) {
            val qb = TextView(this).apply {
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setBackgroundColor(Color.argb(170, 0, 0, 0))
                setPadding(dpx(16), dpx(10), dpx(16), dpx(10))
                setOnClickListener { chooseQuality() }
            }
            val qlp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT)
            qlp.gravity = Gravity.TOP or Gravity.END
            qlp.setMargins(dpx(12), dpx(64), dpx(12), dpx(12))
            videoBox.addView(qb, qlp)
            qualityBtn = qb
            updateQualityLabel()
        }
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

        // L'écran (toucher, menu) passe avant la vidéo
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) } catch (_: Exception) { }
        baseThreads.addAll(threadIds())

        val cache = if (live) 4000 else 2000
        val vlc = LibVLC(this, arrayListOf(
            "--no-audio-time-stretch",
            "--network-caching=$cache",
            "--live-caching=$cache",
            "--http-reconnect",
            "--avcodec-skiploopfilter=4",
            // 3 cœurs pour la vidéo, 1 de libre pour l'écran tactile et le menu
            "--avcodec-threads=3",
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
                MediaPlayer.Event.Playing -> runOnUiThread {
                    retries = 0; showInfo(title); savedVideoTrack = Int.MIN_VALUE
                    calmVideo(); handler.postDelayed({ calmVideo() }, 3000)
                }
                MediaPlayer.Event.EncounteredError, MediaPlayer.Event.EndReached -> runOnUiThread {
                    // Un direct qui coupe : on relance tout seul (3 essais)
                    if (live && retries < 3) {
                        retries++
                        info.visibility = View.VISIBLE
                        info.text = "$title\nCoupure, reprise… ($retries/3)"
                        handler.postDelayed({ playUrl(currentUrl) }, 1500)
                    } else if (ev.type == MediaPlayer.Event.EndReached) {
                        finish()
                    } else {
                        handler.removeCallbacks(hideInfo)
                        info.visibility = View.VISIBLE
                        info.text = "$title\nImpossible de lire ce flux. Appuie sur retour."
                    }
                }
                else -> {}
            }
        }

        playUrl(url)
    }

    /** Les commandes du moteur (changer de flux, arrêter) peuvent prendre plusieurs secondes :
     *  elles passent par un fil à part pour que l'écran ne se fige jamais. */
    private val vlcThread = java.util.concurrent.Executors.newSingleThreadExecutor()

    private fun playUrl(u: String) {
        val vlc = libVlc ?: return
        val mp = player ?: return
        currentUrl = u
        val cache = if (live) 4000 else 2000
        vlcThread.execute {
            try {
                if (mp.isReleased) return@execute
                mp.stop()
                val media = Media(vlc, Uri.parse(u))
                media.setHWDecoderEnabled(false, false)
                media.addOption(":network-caching=$cache")
                media.addOption(":http-reconnect")
                mp.media = media
                media.release()
                mp.play()
            } catch (_: Exception) { }
        }
    }

    private val baseThreads = HashSet<Int>()

    private fun threadIds(): List<Int> =
        java.io.File("/proc/self/task").list()?.mapNotNull { it.toIntOrNull() } ?: emptyList()

    /** Les fils de décodage vidéo passent en priorité plus basse : ils prennent toujours le processeur libre,
     *  mais l'écran tactile et le menu sont servis d'abord (plus de « Tablette ne répond pas »). */
    private fun calmVideo() {
        Thread {
            for (t in threadIds()) {
                if (t in baseThreads) continue
                val name = try { java.io.File("/proc/self/task/$t/comm").readText().trim() } catch (_: Exception) { "" }
                if (name.startsWith("RenderThread") || name.startsWith("Chrome") || name.startsWith("binder") || name.startsWith("hwui")) continue
                try { android.os.Process.setThreadPriority(t, 6) } catch (_: Exception) { }
            }
        }.start()
    }

    private fun updateQualityLabel() {
        qualityBtn?.text = "Qualité : " + (qualities.getOrNull(qi)?.first ?: "?")
    }

    /** Changer de qualité sans quitter le stream. */
    private fun chooseQuality() {
        val labels = qualities.map { it.first }.toTypedArray()
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Qualité")
            .setSingleChoiceItems(labels, qi) { d, which ->
                d.dismiss()
                if (which == qi) return@setSingleChoiceItems
                qi = which
                updateQualityLabel()
                // Mémorise le choix pour les prochains streams (hauteur : 480, 720…)
                Regex("(\\d+)p").find(qualities[which].first)?.groupValues?.get(1)?.let {
                    Prefs.of(this).edit().putString("twQual", it).apply()
                }
                retries = 0
                info.visibility = View.VISIBLE
                info.text = "$titleText\nPassage en ${qualities[which].first}…"
                playUrl(qualities[which].second)
            }
            .show()
    }

    private fun showInfo(title: String) {
        info.text = title
        info.visibility = View.VISIBLE
        scoresBtn?.visibility = View.VISIBLE
        qualityBtn?.visibility = View.VISIBLE
        handler.removeCallbacks(hideInfo)
        handler.postDelayed(hideInfo, 3500)
    }

    private var savedVideoTrack = Int.MIN_VALUE

    /** Menu ouvert : plus de décodage d'image (le son continue) → tout le processeur pour le menu. */
    private fun onPanel(open: Boolean) {
        val mp = player ?: return
        vlcThread.execute {
            try {
                if (mp.isReleased) return@execute
                if (open) {
                    if (savedVideoTrack == Int.MIN_VALUE) { savedVideoTrack = mp.videoTrack; mp.setVideoTrack(-1) }
                } else if (savedVideoTrack != Int.MIN_VALUE) {
                    val t = savedVideoTrack; savedVideoTrack = Int.MIN_VALUE
                    if (t != -1) mp.setVideoTrack(t)
                }
            } catch (_: Exception) { }
        }
    }

    override fun onResume() {
        super.onResume()
        Ui.immersive(this)
        Watchdog.where = "lecteur : $titleText"
        OverlayService.panelListener = { open -> runOnUiThread { onPanel(open) } }
    }

    override fun onPause() {
        if (OverlayService.panelListener != null) OverlayService.panelListener = null
        onPanel(false)
        super.onPause()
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
        val mp = player
        val vlc = libVlc
        player = null
        libVlc = null
        mp?.setEventListener(null)
        mp?.detachViews()
        // Arrêt et libération hors de l'écran principal (peut être lent sur un flux en direct)
        vlcThread.execute {
            try { mp?.stop(); mp?.release(); vlc?.release() } catch (_: Exception) { }
        }
        vlcThread.shutdown()
        super.onDestroy()
    }
}
