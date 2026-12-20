package fr.ixedev.tablette

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.ImageView
import android.widget.Toast
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Tourne en permanence : bouton rond déplaçable par-dessus toutes les applis,
 * panneau de réglages rapides, filtre d'écran (chaleur / assombrir) et minuteur de veille.
 */
class OverlayService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_TOGGLE_PANEL = "toggle_panel"
        private const val CHANNEL = "tablette"

        fun send(ctx: Context, action: String) {
            if (!Settings.canDrawOverlays(ctx)) return
            val i = Intent(ctx, OverlayService::class.java).setAction(action)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (_: Exception) { }
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var audio: AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { Prefs.of(this) }

    private var bubble: View? = null
    private var bubbleLp: WindowManager.LayoutParams? = null
    private var panel: WebView? = null
    private var filter: View? = null
    private var filterLp: WindowManager.LayoutParams? = null

    private var timerEnd = 0L
    private val timerDone = Runnable { onTimerEnd() }

    private val overlayType: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        audio = getSystemService(AUDIO_SERVICE) as AudioManager
        try {
            startInForeground()
            addFilter()
            addBubble()
        } catch (e: Exception) {
            Toast.makeText(this, "Bouton rond : erreur " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android exige startForeground() après chaque startForegroundService()
        try {
            startInForeground()
            if (bubble == null) addBubble()
            if (intent?.action == ACTION_TOGGLE_PANEL) togglePanel()
        } catch (e: Exception) {
            Toast.makeText(this, "Réglages rapides : erreur " + (e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
        return START_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Bouton rond", NotificationManager.IMPORTANCE_MIN))
        }
        val n = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL)
                 else @Suppress("DEPRECATION") Notification.Builder(this))
            .setContentTitle("Tablette")
            .setContentText("Bouton rond et réglages rapides actifs")
            .setSmallIcon(R.drawable.ic_launcher)
            .setOngoing(true)
            .build()
        startForeground(1, n)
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
    private fun togglePanel() {
        if (panel != null) { closePanel(); return }
        val web = WebView(this)
        Ui.setupWebView(web)
        web.setBackgroundColor(Color.TRANSPARENT)
        web.addJavascriptInterface(PanelBridge(), "P")
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        web.loadUrl("file:///android_asset/panel/index.html")
        wm.addView(web, lp)
        panel = web
        // Le bouton rond reste au-dessus du panneau
        bubble?.let { b -> bubbleLp?.let { wm.removeView(b); wm.addView(b, it) } }
    }

    private fun closePanel() {
        panel?.let {
            try { wm.removeView(it) } catch (_: Exception) { }
            it.destroy()
        }
        panel = null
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

    // ---------- Minuteur de veille ----------

    private fun setTimer(minutes: Double) {
        handler.removeCallbacks(timerDone)
        if (minutes <= 0) { timerEnd = 0; return }
        val ms = (minutes * 60_000).toLong()
        timerEnd = System.currentTimeMillis() + ms
        handler.postDelayed(timerDone, ms)
        if (!isAdmin()) askAdmin()
    }

    private fun isAdmin(): Boolean {
        val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isAdminActive(ComponentName(this, AdminReceiver::class.java))
    }

    private fun askAdmin() {
        val i = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
            .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, ComponentName(this, AdminReceiver::class.java))
            .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Permet au minuteur d'éteindre l'écran à la fin.")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { startActivity(i) } catch (_: Exception) { }
        closePanel()
    }

    private fun onTimerEnd() {
        timerEnd = 0
        closePanel()
        // 1. Pause de la vidéo ou de la musique en cours
        val t = SystemClock.uptimeMillis()
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        // 2. Retour à l'accueil (ferme le lecteur IPTV), puis veille
        Apps.goHome(this)
        handler.postDelayed({
            if (isAdmin()) {
                (getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager).lockNow()
            } else {
                Toast.makeText(this, "Minuteur terminé (autorise la mise en veille pour éteindre l'écran)", Toast.LENGTH_LONG).show()
            }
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
                .put("canWrite", Settings.System.canWrite(this@OverlayService))
                .toString()
        }

        @JavascriptInterface fun close() = handler.post { closePanel() }.let { }

        @JavascriptInterface fun home() = handler.post { closePanel(); Apps.goHome(this@OverlayService) }.let { }

        @JavascriptInterface fun androidMode() = handler.post {
            closePanel()
            Apps.androidMode(this@OverlayService)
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

        @JavascriptInterface fun setWarm(v: Int) = handler.post {
            prefs.edit().putInt("warm", v.coerceIn(0, 100)).apply(); applyFilter()
        }.let { }

        @JavascriptInterface fun setDim(v: Int) = handler.post {
            prefs.edit().putInt("dim", v.coerceIn(0, 80)).apply(); applyFilter()
        }.let { }

        @JavascriptInterface fun setVol(v: Int) = handler.post {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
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
            Settings.System.putInt(contentResolver, Settings.System.USER_ROTATION, (cur + 1) % 4)
        }.let { }

        /** Minuteur en minutes ; 0 = annuler. */
        @JavascriptInterface fun timer(minutes: Double) = handler.post { setTimer(minutes) }.let { }
    }

    /** Après une rotation, le bouton rond reste dans l'écran. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        val b = bubble ?: return
        val lp = bubbleLp ?: return
        val m = resources.displayMetrics
        lp.x = min(max(0, lp.x), m.widthPixels - dp(44))
        lp.y = min(max(0, lp.y), m.heightPixels - dp(44))
        try { wm.updateViewLayout(b, lp) } catch (_: Exception) { }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        closePanel()
        listOf(bubble, filter).forEach { v -> v?.let { try { wm.removeView(it) } catch (_: Exception) { } } }
        super.onDestroy()
    }
}
