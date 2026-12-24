package fr.ixedev.tablette

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Service d'accessibilité (Android Go bloque « afficher par-dessus les autres applis ») :
 * bouton rond déplaçable par-dessus toutes les applis, panneau de réglages rapides,
 * filtre d'écran (chaleur / assombrir) et minuteur de veille.
 */
class OverlayService : AccessibilityService() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_TOGGLE_PANEL = "toggle_panel"

        @Volatile var instance: OverlayService? = null

        fun isOn(): Boolean = instance != null

        /** Prévenu quand le menu s'ouvre / se ferme (le lecteur met l'image en pause pendant ce temps). */
        @Volatile var panelListener: ((Boolean) -> Unit)? = null

        fun send(ctx: Context, action: String) {
            val s = instance ?: return
            if (action == ACTION_TOGGLE_PANEL) s.handler.post { s.togglePanel() }
        }

        /** Ouvre les réglages d'accessibilité pour activer le service. */
        fun ask(ctx: Context) {
            try {
                ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) { }
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs.of(this) }

    private var bubble: View? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var panel: WebView? = null
    /** Le menu est créé une seule fois puis gardé : il s'ouvre ensuite tout de suite. */
    private var panelWeb: WebView? = null
    private var dayNight: View? = null
    private var screenOffAt = 0L
    /** Écouteurs (Bluetooth ou filaires) déconnectés : pause et son coupé, si l'option est activée. */
    private val noisyRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action != android.media.AudioManager.ACTION_AUDIO_BECOMING_NOISY) return
            if (prefs.getString("btMute", "1") == "0") return
            val t = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            muteSpeaker()
            // Le son repasse sur le haut-parleur juste après : on coupe aussi son volume
            handler.postDelayed({ muteSpeaker() }, 700)
            Toast.makeText(this@OverlayService, "Écouteurs déconnectés : son coupé", Toast.LENGTH_SHORT).show()
        }
    }

    private fun muteSpeaker() {
        try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0) } catch (_: Exception) { }
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0) } catch (_: Exception) { }
    }

    private val screenRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> { screenOffAt = SystemClock.elapsedRealtime(); hideBlack() }
                Intent.ACTION_SCREEN_ON -> {
                    // Écran éteint depuis plus d'une heure : on redemande jour ou nuit
                    if (screenOffAt > 0 && SystemClock.elapsedRealtime() - screenOffAt >= 60 * 60_000L) showDayNight()
                    screenOffAt = 0
                }
            }
        }
    }
    private var filter: View? = null
    private var filterLp: WindowManager.LayoutParams? = null

    private var timerEnd = 0L
    private val timerDone = Runnable { onTimerEnd() }

    private val overlayType: Int
        get() = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    override fun onServiceConnected() {
        super.onServiceConnected()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        instance = this
        Watchdog.start(this)
        resetRotation()
        try {
            addFilter()
            addEdge()
            addRightEdge()
            addWatchButton()
            refreshBubble()
            // Prépare le menu en avance (le créer pendant une vidéo figeait l'écran)
            handler.postDelayed({ preparePanel() }, 4000)
            registerReceiver(noisyRx, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            registerReceiver(screenRx, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
            })
            // Nouveau démarrage de la tablette : choix jour / nuit
            val boot = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1)
            if (boot != prefs.getInt("dnBoot", -2)) {
                prefs.edit().putInt("dnBoot", boot).apply()
                handler.postDelayed({ showDayNight() }, 1200)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Bouton rond : erreur " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    // ---------- Où est-on : accueil ou autre appli ? ----------

    private var onHome = true
    private var onOurs = true
    private var watching = false
    private var watchPkgs: Set<String> = emptySet()
    private var watchBtn: View? = null
    private var androidMode = false
    private var revealed = false
    private val hideAgain = Runnable { revealed = false; refreshBubble() }
    private val ignored = setOf("com.android.systemui", "android")

    /** Remet l'écran à l'horizontale normale (une orientation inhabituelle faisait planter Launcher3). */
    private fun resetRotation() {
        if (!Settings.System.canWrite(this)) return
        try {
            Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
            Settings.System.putInt(contentResolver, Settings.System.USER_ROTATION, 0)
        } catch (_: Exception) { }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (pkg in ignored || pkg.contains("inputmethod") || pkg.contains("keyboard")) return
        if (pkg == packageName) {
            // Nos propres fenêtres (panneau, bouton) ne comptent pas : seulement nos écrans
            if (!cls.startsWith(packageName)) return
            onHome = cls.endsWith(".MainActivity")
            onOurs = true
            watching = cls.endsWith(".PlayerActivity")
        } else {
            onHome = false
            onOurs = false
            if (watchPkgs.isEmpty()) loadWatchPkgs()
            watching = pkg in watchPkgs
        }
        if (onHome) { revealed = false; androidMode = false }
        refreshBubble()
    }

    /** Bouton rond : visible sur l'accueil ; dans une appli, seulement après un appui de 2 s sur le bord gauche. */
    private fun refreshBubble() {
        // Dans nos écrans, le glisser marche partout : pas besoin des zones de bord
        watchBtn?.visibility = if (watching && panel == null && !androidMode) View.VISIBLE else View.GONE
        rightEdge?.visibility = if (panel != null || (onOurs && !androidMode)) View.GONE else View.VISIBLE
        edge?.visibility = if (onOurs || androidMode) View.GONE else View.VISIBLE
        removeBlockers()
    }

    fun enterAndroidMode() { androidMode = true; refreshBubble() }

    // ---------- Bandes invisibles : empêchent les menus d'Android (volet du haut, barre du bas) ----------

    private var blockTop: View? = null
    private var blockBottom: View? = null

    private fun sysDimen(name: String, fallbackDp: Int): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        val v = if (id > 0) resources.getDimensionPixelSize(id) else 0
        return if (v > 0) v else dp(fallbackDp)
    }

    private fun removeBlockers() {
        listOf(blockTop, blockBottom).forEach { v -> v?.let { try { wm.removeView(it) } catch (_: Exception) { } } }
        blockTop = null
        blockBottom = null
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBlockers() {
        fun strip(height: Int, gravity: Int): View {
            val v = View(this)
            v.setOnTouchListener { _, _ -> true }   // absorbe le toucher : Android ne le reçoit pas
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, height, overlayType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.gravity = gravity
            wm.addView(v, lp)
            return v
        }
        // Seulement en haut (volet de notifications) : une bande en bas cachait le clavier et faisait planter Launcher3
        blockTop = strip(sysDimen("status_bar_height", 28) + dp(4), Gravity.TOP or Gravity.START)
    }

    /** Appui long de 2 s sur le bord gauche : ouvre aussi le menu. */
    private fun reveal() {
        if (panel == null) togglePanel()
    }

    // ---------- Bord droit : glisser vers la gauche = menu de réglages (partout, même dans les applis) ----------

    private var rightEdge: View? = null

    @SuppressLint("ClickableViewAccessibility")
    private fun addRightEdge() {
        val v = android.widget.FrameLayout(this)
        val line = View(this)
        line.setBackgroundColor(Color.TRANSPARENT)
        val llp = android.widget.FrameLayout.LayoutParams(dp(3), android.widget.FrameLayout.LayoutParams.MATCH_PARENT)
        llp.gravity = Gravity.END
        v.addView(line, llp)
        val m = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            EDGE_W, (m.heightPixels * 0.8f).toInt(), overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        var x0 = 0f; var y0 = 0f; var done = false
        val trace = Trace()
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; done = false
                    trace.start(e)
                }
                MotionEvent.ACTION_MOVE -> {
                    trace.add(e)
                    val dx = x0 - e.rawX; val dy = abs(e.rawY - y0)
                    if (!done && dx > dp(50) && dy < dx) { done = true; if (panel == null) togglePanel() }
                }
                MotionEvent.ACTION_UP -> { trace.add(e); if (!done) passThrough(v, lp, trace) }
            }
            true
        }
        wm.addView(v, lp)
        rightEdge = v
    }

    // ---------- Bord gauche : glisser vers la droite = accueil, appui 2 s = bouton rond ----------

    private var edge: View? = null

    @SuppressLint("ClickableViewAccessibility")
    private fun addEdge() {
        val w = EDGE_W
        val v = android.widget.FrameLayout(this)
        val line = View(this)
        line.setBackgroundColor(Color.TRANSPARENT)
        v.addView(line, android.widget.FrameLayout.LayoutParams(dp(3), android.widget.FrameLayout.LayoutParams.MATCH_PARENT))
        val m = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            w, (m.heightPixels * 0.8f).toInt(), overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.START or Gravity.CENTER_VERTICAL

        var x0 = 0f; var y0 = 0f; var done = false
        val longPress = Runnable { done = true; reveal() }
        val trace = Trace()
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    x0 = e.rawX; y0 = e.rawY; done = false
                    trace.start(e)
                    handler.postDelayed(longPress, 2000)
                }
                MotionEvent.ACTION_MOVE -> {
                    trace.add(e)
                    val dx = e.rawX - x0; val dy = e.rawY - y0
                    if (abs(dx) > dp(10) || abs(dy) > dp(10)) handler.removeCallbacks(longPress)
                    if (!done && dx > dp(70) && abs(dy) < dx) {
                        done = true
                        performGlobalAction(GLOBAL_ACTION_HOME)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    handler.removeCallbacks(longPress)
                    trace.add(e)
                    if (!done) passThrough(v, lp, trace)
                }
                MotionEvent.ACTION_CANCEL -> handler.removeCallbacks(longPress)
            }
            true
        }
        wm.addView(v, lp)
        edge = v
    }

    private val EDGE_W get() = dp(84)

    // ---------- Petit bouton discret pendant une vidéo (YouTube, Free TV, Twitch, IPTV) ----------

    private fun loadWatchPkgs() {
        watchPkgs = (listOf("com.google.android.youtube", "tv.twitch.android.app", "fr.freebox.freetv", "fr.free.freetv") +
            listOfNotNull(Apps.find(this, "youtube"), Apps.find(this, "twitch"), Apps.find(this, "freetv"))).toSet()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addWatchButton() {
        val size = dp(46)
        val v = TextView(this).apply {
            text = "☰"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(150, 20, 24, 40)) }
            alpha = 0.22f
            visibility = View.GONE
        }
        val m = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            size, size, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        // Position mémorisée (par défaut : en bas à droite)
        lp.x = prefs.getInt("wbX", -1).takeIf { it >= 0 } ?: (m.widthPixels - size - dp(18))
        lp.y = prefs.getInt("wbY", -1).takeIf { it >= 0 } ?: (m.heightPixels - size - dp(18))
        var x0 = 0f; var y0 = 0f; var lx = 0; var ly = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { x0 = e.rawX; y0 = e.rawY; lx = lp.x; ly = lp.y; moved = false; v.alpha = 0.6f }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - x0; val dy = e.rawY - y0
                    if (moved || abs(dx) > dp(10) || abs(dy) > dp(10)) {
                        moved = true
                        val mm = resources.displayMetrics
                        lp.x = (lx + dx).roundToInt().coerceIn(0, mm.widthPixels - size)
                        lp.y = (ly + dy).roundToInt().coerceIn(0, mm.heightPixels - size)
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 0.22f
                    if (moved) prefs.edit().putInt("wbX", lp.x).putInt("wbY", lp.y).apply()
                    else if (e.action == MotionEvent.ACTION_UP && panel == null) togglePanel()
                }
            }
            true
        }
        wm.addView(v, lp)
        watchBtn = v
        watchLp = lp
    }
    private var watchLp: WindowManager.LayoutParams? = null

    /** Trajet du doigt dans une zone de bord. */
    private class Trace {
        val pts = ArrayList<FloatArray>()
        var t0 = 0L; var t1 = 0L
        fun start(e: MotionEvent) { pts.clear(); t0 = e.eventTime; t1 = t0; pts.add(floatArrayOf(e.rawX, e.rawY)) }
        fun add(e: MotionEvent) { t1 = e.eventTime; if (pts.size < 60) pts.add(floatArrayOf(e.rawX, e.rawY)) }
    }

    /** Pas de geste « menu » ou « accueil » : on renvoie le toucher (ou le défilement) à l'appli en dessous. */
    private fun passThrough(v: View, lp: WindowManager.LayoutParams, tr: Trace) {
        if (tr.pts.isEmpty() || !v.isAttachedToWindow) return
        val path = android.graphics.Path()
        path.moveTo(tr.pts[0][0], tr.pts[0][1])
        val moved = tr.pts.any { abs(it[0] - tr.pts[0][0]) > dp(8) || abs(it[1] - tr.pts[0][1]) > dp(8) }
        if (moved) for (k in 1 until tr.pts.size) path.lineTo(tr.pts[k][0], tr.pts[k][1])
        val dur = if (moved) (tr.t1 - tr.t0).coerceIn(80, 1500) else (tr.t1 - tr.t0).coerceIn(40, 400)
        val g = android.accessibilityservice.GestureDescription.Builder()
            .addStroke(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, dur)).build()
        // La zone devient « transparente au toucher » le temps de renvoyer le geste
        lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        try { wm.updateViewLayout(v, lp) } catch (_: Exception) { return }
        val restore = Runnable {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            try { if (v.isAttachedToWindow) wm.updateViewLayout(v, lp) } catch (_: Exception) { }
        }
        handler.postDelayed({
            val ok = try {
                dispatchGesture(g, object : GestureResultCallback() {
                    override fun onCompleted(d: android.accessibilityservice.GestureDescription?) { handler.postDelayed(restore, 30) }
                    override fun onCancelled(d: android.accessibilityservice.GestureDescription?) { handler.post(restore) }
                }, handler)
            } catch (_: Exception) { false }
            if (!ok) handler.post(restore)
            handler.postDelayed(restore, dur + 1500)
        }, 40)
    }

    override fun onInterrupt() { }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    // ---------- Bouton rond ----------

    @SuppressLint("ClickableViewAccessibility")
    private fun addBubble() {
        val size = dp(44)
        val v = ImageView(this)
        val bg = GradientDrawable()
        bg.shape = GradientDrawable.OVAL
        bg.setColor(Color.argb(220, 20, 24, 32))
        bg.setStroke(dp(2), Color.WHITE)
        v.background = bg
        v.setImageResource(android.R.drawable.ic_menu_manage)
        v.setColorFilter(Color.WHITE)
        v.setPadding(dp(10), dp(10), dp(10), dp(10))
        v.alpha = 0.3f

        val metrics = resources.displayMetrics
        val lp = WindowManager.LayoutParams(
            size, size, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = prefs.getInt("bubX", metrics.widthPixels - size - dp(32))
        lp.y = prefs.getInt("bubY", metrics.heightPixels / 2)

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false
                    v.alpha = 1f
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && abs(dx) + abs(dy) > dp(8)) moved = true
                    if (moved) {
                        val m = resources.displayMetrics
                        lp.x = min(max(0, startX + dx.toInt()), m.widthPixels - size)
                        lp.y = min(max(0, startY + dy.toInt()), m.heightPixels - size)
                        wm.updateViewLayout(v, lp)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.alpha = 0.3f
                    if (moved) prefs.edit().putInt("bubX", lp.x).putInt("bubY", lp.y).apply()
                    else if (e.action == MotionEvent.ACTION_UP) togglePanel()
                }
            }
            true
        }
        wm.addView(v, lp)
        bubble = v
        bubbleLp = lp
    }

    // ---------- Panneau de réglages ----------

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun preparePanel(): WebView = panelWeb ?: WebView(this).also {
        Ui.setupWebView(it)
        it.setBackgroundColor(Color.TRANSPARENT)
        it.addJavascriptInterface(PanelBridge(), "P")
        it.loadUrl("file:///android_asset/panel/index.html")
        it.onPause()
        panelWeb = it
    }

    private fun togglePanel() {
        if (panel != null) { closePanel(); return }
        val web = preparePanel()
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        Watchdog.where = "ouverture du menu"
        panelListener?.invoke(true)
        try { wm.addView(web, lp) } catch (_: Exception) { panelListener?.invoke(false); return }
        web.onResume()
        web.evaluateJavascript("window.onShow && onShow()", null)
        panel = web
        refreshBubble()
        handler.removeCallbacks(hideAgain)
        // Le bouton rond reste au-dessus du panneau
        bubble?.let { b -> bubbleLp?.let { wm.removeView(b); wm.addView(b, it) } }
    }

    private fun closePanel() {
        if (panel != null) panelListener?.invoke(false)
        panel?.let {
            it.evaluateJavascript("window.onHide && onHide()", null)
            it.onPause()
            try { wm.removeView(it) } catch (_: Exception) { }
        }
        panel = null
        if (!onHome) {
            handler.removeCallbacks(hideAgain)
            handler.postDelayed(hideAgain, 5000)
        }
        refreshBubble()
    }

    // ---------- Filtre d'écran : chaleur et assombrir ----------

    private fun addFilter() {
        val v = View(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        // Couvre aussi les barres système
        val m = resources.displayMetrics
        lp.width = max(m.widthPixels, m.heightPixels) * 2
        lp.height = max(m.widthPixels, m.heightPixels) * 2
        filter = v
        filterLp = lp
        applyFilter()
        wm.addView(v, lp)
    }

    private fun applyFilter() {
        val v = filter ?: return
        val lp = filterLp ?: return
        val warm = prefs.getInt("warm", 0) / 100f   // 0..1
        val dim = prefs.getInt("dim", 0) / 100f     // 0..0.8
        val aw = warm * 0.35f
        val ad = dim
        val a = 1f - (1f - aw) * (1f - ad)
        if (a <= 0.001f) {
            v.visibility = View.GONE
        } else {
            // Une seule couche, opacité ≤ 0,8 : Android laisse alors passer les touchers
            val r = (255f * aw * (1f - ad) / a).roundToInt().coerceIn(0, 255)
            val g = (140f * aw * (1f - ad) / a).roundToInt().coerceIn(0, 255)
            v.setBackgroundColor(Color.rgb(r, g, 0))
            v.visibility = View.VISIBLE
            lp.alpha = min(a, 0.8f)
        }
        if (v.isAttachedToWindow) wm.updateViewLayout(v, lp)
    }

    // ---------- Écran noir, son actif ----------

    private var black: View? = null
    private var savedBri = -1
    private var savedBriMode = -1

    /** Écran entièrement noir et rétroéclairage au minimum ; le son continue. Deux touchers pour rallumer. */
    @SuppressLint("ClickableViewAccessibility")
    fun showBlack() {
        if (black != null) return
        val v = android.widget.FrameLayout(this)
        v.setBackgroundColor(Color.BLACK)
        val hint = TextView(this).apply {
            text = "Touche encore pour rallumer l'écran"
            textSize = 16f
            setTextColor(Color.rgb(70, 70, 70))
            alpha = 0f
        }
        v.addView(hint, android.widget.FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        var armed = false
        val disarm = Runnable { armed = false; hint.alpha = 0f }
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) {
                if (armed) hideBlack()
                else { armed = true; hint.alpha = 1f; handler.removeCallbacks(disarm); handler.postDelayed(disarm, 3000) }
            }
            true
        }
        val m = resources.displayMetrics
        val big = max(m.widthPixels, m.heightPixels) * 2
        val lp = WindowManager.LayoutParams(
            big, big, overlayType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.OPAQUE
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.screenBrightness = 0.01f  // rétroéclairage au plus bas pendant l'écran noir
        try { wm.addView(v, lp); black = v } catch (_: Exception) { return }
        if (Settings.System.canWrite(this)) {
            try {
                savedBriMode = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
                savedBri = Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, 1)
            } catch (_: Exception) { }
        }
    }

    fun hideBlack() {
        val v = black ?: return
        try { wm.removeView(v) } catch (_: Exception) { }
        black = null
        if (savedBri >= 0 && Settings.System.canWrite(this)) {
            try {
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, savedBri)
                if (savedBriMode >= 0) Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, savedBriMode)
            } catch (_: Exception) { }
        }
        savedBri = -1; savedBriMode = -1
    }

    // ---------- Jour / nuit ----------

    /** Applique le mode : jour = luminosité à fond ; nuit = écran sombre et un peu chaud. */
    fun applyMode(night: Boolean) {
        prefs.edit().putString("mode", if (night) "nuit" else "jour")
            .putInt("warm", if (night) 45 else 0)
            .putInt("dim", if (night) 25 else 0).apply()
        if (Settings.System.canWrite(this)) {
            try {
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, if (night) 20 else 255)
            } catch (_: Exception) { }
        } else if (night) {
            // Sans l'autorisation de changer la luminosité, on assombrit davantage avec le filtre
            prefs.edit().putInt("dim", 55).apply()
        }
        applyFilter()
        panel?.evaluateJavascript("window.onShow && onShow()", null)
    }

    private fun showDayNight() {
        if (dayNight != null) return
        val sw = resources.displayMetrics.widthPixels
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.argb(240, 8, 10, 20))
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "Il fait jour ou nuit ?"
            textSize = 30f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(28) })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun card(icon: String, title: String, sub: String, bg: Int, fg: Int, night: Boolean): View {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = dp(28).toFloat(); setColor(bg)
                    setStroke(dp(1), Color.argb(70, 255, 255, 255))
                }
                setPadding(dp(16), dp(16), dp(16), dp(16))
                isClickable = true
                setOnClickListener { closeDayNight(); applyMode(night) }
            }
            c.addView(TextView(this).apply { text = icon; textSize = 64f; setTextColor(fg); gravity = Gravity.CENTER })
            c.addView(TextView(this).apply { text = title; textSize = 26f; setTextColor(fg); gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.DEFAULT_BOLD })
            c.addView(TextView(this).apply { text = sub; textSize = 16f; setTextColor(fg); alpha = 0.8f; gravity = Gravity.CENTER })
            return c
        }
        val w = min(dp(340), (sw - dp(96)) / 2)
        row.addView(card("☀", "Mode jour", "Luminosité à fond", Color.rgb(255, 212, 92), Color.rgb(40, 28, 0), false),
            LinearLayout.LayoutParams(w, dp(260)).apply { marginEnd = dp(12) })
        row.addView(card("☾", "Mode nuit", "Écran sombre, pas d'éblouissement", Color.rgb(30, 42, 85), Color.WHITE, true),
            LinearLayout.LayoutParams(w, dp(260)).apply { marginStart = dp(12) })
        root.addView(row)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.OPAQUE
        )
        try { wm.addView(root, lp); dayNight = root } catch (_: Exception) { }
    }

    private fun closeDayNight() {
        dayNight?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        dayNight = null
    }

    // ---------- Minuteur de veille ----------

    private fun setTimer(minutes: Double) {
        handler.removeCallbacks(timerDone)
        if (minutes <= 0) { timerEnd = 0; return }
        val ms = (minutes * 60_000).toLong()
        timerEnd = System.currentTimeMillis() + ms
        handler.postDelayed(timerDone, ms)
    }

    private fun onTimerEnd() {
        timerEnd = 0
        closePanel()
        hideBlack()
        // 1. Pause de la vidéo ou de la musique en cours
        val t = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        // 2. Retour à l'accueil (ferme le lecteur), puis mise en veille
        Apps.goHome(this)
        handler.postDelayed({
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        }, 800)
    }

    // ---------- Fonctions appelées par le panneau (panel/index.html) ----------

    inner class PanelBridge {
        @JavascriptInterface fun state(): String {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val vol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val bri = try { Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) } catch (_: Exception) { 200 }
            return JSONObject()
                .put("bri", (bri * 100 / 255).coerceIn(1, 100))
                .put("warm", prefs.getInt("warm", 0))
                .put("dim", prefs.getInt("dim", 0))
                .put("vol", if (max > 0) vol * 100 / max else 0)
                .put("timerEnd", timerEnd)
                .put("lockEdges", prefs.getBoolean("lockTop2", false))
                .put("canWrite", Settings.System.canWrite(this@OverlayService))
                .toString()
        }

        @JavascriptInterface fun close() = handler.post { closePanel() }.let { }

        @JavascriptInterface fun home() = handler.post { closePanel(); Apps.goHome(this@OverlayService) }.let { }

        @JavascriptInterface fun androidMode() = handler.post {
            androidMode = true
            closePanel()
            if (Kiosk.isOwner(this@OverlayService)) {
                startActivity(Intent(this@OverlayService, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("androidMode", true))
            } else Apps.androidMode(this@OverlayService)
        }.let { }

        @JavascriptInterface fun wifi() = handler.post {
            closePanel()
            val i = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Intent(Settings.Panel.ACTION_WIFI) else Intent(Settings.ACTION_WIFI_SETTINGS)
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {
                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }.let { }

        @JavascriptInterface fun bluetooth() = handler.post {
            closePanel()
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.let { }

        @JavascriptInterface fun settings() = handler.post {
            closePanel()
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.let { }

        /** Luminosité 1..100. Demande l'autorisation la première fois. */
        @JavascriptInterface fun setBri(v: Int) = handler.post {
            if (!Settings.System.canWrite(this@OverlayService)) {
                closePanel()
                Toast.makeText(this@OverlayService, "Autorise « Tablette » à modifier les paramètres système", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return@post
            }
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            Settings.System.putInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v.coerceIn(1, 100) * 255 / 100))
        }.let { }

        @JavascriptInterface fun get(k: String): String = prefs.getString(k, "") ?: ""
        @JavascriptInterface fun set(k: String, v: String) { prefs.edit().putString(k, v).apply() }

        /** Ouvre une fenêtre de l'accueil (fond d'écran, mode système). */
        @JavascriptInterface fun openOnHome(what: String) = handler.post {
            prefs.edit().putString("pendingOpen", what).apply()
            closePanel()
            Apps.goHome(this@OverlayService)
        }.let { }

        @JavascriptInterface fun black() = handler.post { closePanel(); showBlack() }.let { }

        @JavascriptInterface fun mode(): String = prefs.getString("mode", "") ?: ""
        @JavascriptInterface fun setMode(night: Boolean) = handler.post { applyMode(night) }.let { }

        @JavascriptInterface fun setWarm(v: Int) = handler.post {
            prefs.edit().putInt("warm", v.coerceIn(0, 100)).apply(); applyFilter()
        }.let { }

        @JavascriptInterface fun setDim(v: Int) = handler.post {
            prefs.edit().putInt("dim", v.coerceIn(0, 80)).apply(); applyFilter()
        }.let { }

        @JavascriptInterface fun setVol(v: Int) = handler.post {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (v > 0) try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) { }
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v.coerceIn(0, 100) * max + 50) / 100, 0)
        }.let { }

        /** Tourne l'écran d'un quart de tour à chaque appui (0 → 90 → 180 → 270°). */
        @JavascriptInterface fun rotate() = handler.post {
            if (!Settings.System.canWrite(this@OverlayService)) {
                closePanel()
                Toast.makeText(this@OverlayService, "Autorise « Tablette » à modifier les paramètres système", Toast.LENGTH_LONG).show()
                startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return@post
            }
            val cur = try { Settings.System.getInt(contentResolver, Settings.System.USER_ROTATION) } catch (_: Exception) { 0 }
            Settings.System.putInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 0)
            Settings.System.putInt(contentResolver, Settings.System.USER_ROTATION, if (cur == 0) 1 else 0)
        }.let { }

        @JavascriptInterface fun setLockEdges(on: Boolean) = handler.post {
            prefs.edit().putBoolean("lockTop2", on).apply(); refreshBubble()
        }.let { }

        /** Retour à l'accueil et recherche immédiate d'une mise à jour. */
        @JavascriptInterface fun checkUpdates() = handler.post {
            prefs.edit().putBoolean("forceCheck", true).apply()
            closePanel()
            Apps.goHome(this@OverlayService)
        }.let { }

        /** Ferme les applis en arrière-plan (libère la mémoire). Renvoie le nombre d'applis fermées. */
        @JavascriptInterface fun killBackground(): Int {
            val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
            val running = try { am.runningAppProcesses?.flatMap { it.pkgList.toList() }?.toSet() ?: emptySet() } catch (_: Exception) { emptySet<String>() }
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val pkgs = packageManager.queryIntentActivities(launch, 0)
                .filter { (it.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) == 0 }
                .map { it.activityInfo.packageName }.toSet()
            var n = 0
            for (p in pkgs) {
                if (p == packageName || p.contains("launcher", true) || p.contains("inputmethod", true)) continue
                try { am.killBackgroundProcesses(p); if (p in running || running.isEmpty()) n++ } catch (_: Exception) { }
            }
            handler.post { Toast.makeText(this@OverlayService, "Applis en arrière-plan fermées", Toast.LENGTH_SHORT).show() }
            return n
        }

        /** Minuteur en minutes ; 0 = annuler. */
        @JavascriptInterface fun timer(minutes: Double) = handler.post { setTimer(minutes) }.let { }
    }

    /** Après une rotation, le bouton rond reste dans l'écran. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Le petit bouton reste dans l'écran après une rotation
        watchBtn?.let { w -> watchLp?.let { l ->
            val mm = resources.displayMetrics
            l.x = l.x.coerceIn(0, mm.widthPixels - dp(46)); l.y = l.y.coerceIn(0, mm.heightPixels - dp(46))
            try { wm.updateViewLayout(w, l) } catch (_: Exception) { }
        } }
        val b = bubble ?: return
        val lp = bubbleLp ?: return
        val m = resources.displayMetrics
        lp.x = min(max(0, lp.x), m.widthPixels - dp(44))
        lp.y = min(max(0, lp.y), m.heightPixels - dp(44))
        try { wm.updateViewLayout(b, lp) } catch (_: Exception) { }
    }

    private fun cleanup() {
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(screenRx) } catch (_: Exception) { }
        try { unregisterReceiver(noisyRx) } catch (_: Exception) { }
        closePanel()
        closeDayNight()
        hideBlack()
        panelWeb?.destroy()
        panelWeb = null
        listOf(bubble, filter, edge, rightEdge, blockTop, blockBottom, watchBtn).forEach { v -> v?.let { try { wm.removeView(it) } catch (_: Exception) { } } }
        bubble = null
        filter = null
        edge = null
        rightEdge = null
        watchBtn = null
        blockTop = null
        blockBottom = null
        if (instance === this) instance = null
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }
}
