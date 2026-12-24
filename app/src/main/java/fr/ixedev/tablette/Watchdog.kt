package fr.ixedev.tablette

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * Détecteur de blocage : si l'écran principal de l'appli ne répond plus pendant 4 s,
 * on note où il est bloqué (pour pouvoir corriger précisément).
 */
object Watchdog {
    @Volatile private var started = false
    @Volatile private var tick = 0L
    @Volatile var where = ""

    fun start(ctx: Context) {
        if (started) return
        started = true
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        Thread({
            var reported = false
            while (true) {
                val before = tick
                main.post { tick++ }
                Thread.sleep(4000)
                if (tick == before) {
                    if (!reported) { reported = true; save(app) }
                } else reported = false
            }
        }, "tablette-watchdog").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }.start()
    }

    private fun save(ctx: Context) {
        try {
            val st = Looper.getMainLooper().thread.stackTrace
                .take(30).joinToString("\n") { "  " + it.toString() }
            val o = JSONObject()
                .put("time", System.currentTimeMillis())
                .put("version", try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode } catch (_: Exception) { 0L })
                .put("where", where)
                .put("stack", st)
            val p = Prefs.of(ctx)
            val arr = try { JSONArray(p.getString("anr", "[]")) } catch (_: Exception) { JSONArray() }
            arr.put(o)
            while (arr.length() > 3) arr.remove(0)
            p.edit().putString("anr", arr.toString()).commit()
        } catch (_: Exception) { }
    }
}
