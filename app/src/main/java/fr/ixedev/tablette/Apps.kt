package fr.ixedev.tablette

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import org.json.JSONArray

/**
 * Retrouve les applis des tuiles. Chaque tuile a des noms de paquets connus
 * et des mots-clés : si le paquet n'est pas trouvé, on cherche l'appli par son nom affiché.
 */
object Apps {
    private class Target(val packages: List<String>, val labels: List<String>)

    private val targets = mapOf(
        "youtube" to Target(listOf("com.google.android.youtube"), listOf("youtube")),
        "twitch" to Target(listOf("tv.twitch.android.app"), listOf("twitch")),
        "freetv" to Target(listOf("fr.freebox.freetv", "fr.free.freetv"), listOf("free tv", "freetv")),
        "flash" to Target(listOf("eu.livesport.FlashResultats_fr", "eu.livesport.FlashScore_com"), listOf("flash résultats", "flash resultats", "flashscore", "flash")),
        "winamax" to Target(listOf("fr.winamax.sport", "com.winamax.android"), listOf("winamax")),
        "deezer" to Target(listOf("deezer.android.app"), listOf("deezer")),
        "applemusic" to Target(listOf("com.apple.android.music"), listOf("apple music")),
        "claude" to Target(listOf("com.anthropic.claude"), listOf("claude")),
    )

    private fun launchables(ctx: Context): List<ResolveInfo> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return ctx.packageManager.queryIntentActivities(i, 0)
    }

    /** Nom du paquet de l'appli correspondant à la tuile, ou null si elle n'est pas installée. */
    fun find(ctx: Context, id: String): String? {
        val t = targets[id] ?: return null
        val pm = ctx.packageManager
        for (p in t.packages) {
            if (pm.getLaunchIntentForPackage(p) != null) return p
        }
        val apps = launchables(ctx).filter { it.activityInfo.packageName != ctx.packageName }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString().lowercase() }
        for (key in t.labels) {
            apps.firstOrNull { it.second == key }?.let { return it.first }
        }
        for (key in t.labels) {
            apps.firstOrNull { it.second.startsWith(key) }?.let { return it.first }
        }
        for (key in t.labels) {
            apps.firstOrNull { it.second.contains(key) }?.let { return it.first }
        }
        return null
    }

    fun launch(ctx: Context, id: String): Boolean {
        val pkg = find(ctx, id) ?: return false
        val i = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        ctx.startActivity(i)
        return true
    }

    /** Liste JSON des tuiles dont l'appli est installée. */
    fun installedJson(ctx: Context): String {
        val arr = JSONArray()
        for (id in targets.keys) if (find(ctx, id) != null) arr.put(id)
        return arr.toString()
    }

    /** Mode caché : ouvre l'accueil Android normal (Launcher3…), pas le nôtre. */
    fun androidMode(ctx: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val list = ctx.packageManager.queryIntentActivities(home, PackageManager.MATCH_ALL)
            .filter { it.activityInfo.packageName != ctx.packageName }
        val pick = list.firstOrNull { it.activityInfo.packageName.contains("launcher3", true) }
            ?: list.firstOrNull { !it.activityInfo.packageName.contains("settings", true) }
        // Launcher3 n'est plus lancé directement : il plantait sur cette tablette
        // Sinon : les réglages Android (on peut y changer l'appli d'accueil)
        return try {
            ctx.startActivity(Intent(android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
        } catch (_: Exception) { false }
    }

    /** Accueils installés autres que le nôtre (Launcher3…), sauf l'accueil de secours des Paramètres. */
    fun otherLaunchers(ctx: Context): List<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return ctx.packageManager.queryIntentActivities(home, PackageManager.MATCH_ALL)
            .map { it.activityInfo.packageName }
            .filter { it != ctx.packageName && !it.contains("settings", true) }
            .distinct()
    }

    fun isDefaultHome(ctx: Context): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return ctx.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName == ctx.packageName
    }

    /** Lance une commande avec les droits root (si Bliss OS les donne). Renvoie true si elle a réussi. */
    fun su(cmd: String): Boolean = try {
        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
        if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) { p.destroy(); false } else p.exitValue() == 0
    } catch (_: Exception) { false }

    /** Ouvre l'écran d'autorisation « afficher par-dessus les autres applis ». */
    fun askOverlay(ctx: Context) {
        val uri = android.net.Uri.parse("package:" + ctx.packageName)
        val tries = listOf(
            Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, uri),
            Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION),
            Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        )
        for (i in tries) {
            try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) { }
        }
    }

    fun goHome(ctx: Context) {
        val i = Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        ctx.startActivity(i)
    }
}
