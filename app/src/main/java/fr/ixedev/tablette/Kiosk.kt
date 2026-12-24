package fr.ixedev.tablette

import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

/** Récepteur « administrateur de l'appareil » : nécessaire pour le mode système (kiosque). */
class AdminReceiver : DeviceAdminReceiver()

/**
 * Mode système : l'appli est « propriétaire de l'appareil » et verrouille la tablette sur elle-même.
 * Plus de barre du haut, plus de gestion des applis, plus de notifications, plus d'écran de verrouillage,
 * Launcher3 caché. Toutes les applis installées restent utilisables depuis nos tuiles.
 * « Mode Android » sort du verrouillage ; revenir sur l'accueil le remet.
 */
object Kiosk {
    const val CMD = "dpm set-device-owner fr.ixedev.tablette/.AdminReceiver"

    private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
    fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)
    fun isOwner(ctx: Context): Boolean = try { dpm(ctx).isDeviceOwnerApp(ctx.packageName) } catch (_: Exception) { false }

    private var lastCount = -1
    var skipOnce = false

    /** Règles du mode système (appelé à chaque retour sur l'accueil, léger si rien n'a changé). */
    fun apply(ctx: Context) {
        if (!isOwner(ctx)) return
        val d = dpm(ctx); val a = admin(ctx)
        val pm = ctx.packageManager
        val pkgs = pm.getInstalledPackages(0).map { it.packageName }
        if (pkgs.size != lastCount) {
            lastCount = pkgs.size
            // Toutes les applis peuvent s'ouvrir ; seul l'Android « autour » est bloqué
            try { d.setLockTaskPackages(a, pkgs.toTypedArray()) } catch (_: Exception) { }
        }
        try {
            d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_HOME or DevicePolicyManager.LOCK_TASK_FEATURE_GLOBAL_ACTIONS)
        } catch (_: Exception) { }
        try { d.setKeyguardDisabled(a, true) } catch (_: Exception) { }
        try {
            val f = IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT) }
            d.addPersistentPreferredActivity(a, f, ComponentName(ctx, MainActivity::class.java))
        } catch (_: Exception) { }
        // Launcher3 caché (c'est lui qui plantait)
        val hidden = Prefs.of(ctx).getStringSet("hiddenLaunchers", emptySet())!!.toMutableSet()
        for (p in Apps.otherLaunchers(ctx)) {
            try { if (d.setApplicationHidden(a, p, true)) hidden.add(p) } catch (_: Exception) { }
        }
        Prefs.of(ctx).edit().putStringSet("hiddenLaunchers", hidden).apply()
    }

    /** Verrouille la tablette sur notre accueil (appelé depuis l'accueil). */
    fun enter(act: Activity) {
        if (!isOwner(act)) return
        if (skipOnce) { skipOnce = false; return }
        apply(act)
        try { dpm(act).setStatusBarDisabled(admin(act), true) } catch (_: Exception) { }
        val am = act.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        if (am.lockTaskModeState == ActivityManager.LOCK_TASK_MODE_NONE) {
            try { act.startLockTask() } catch (_: Exception) { }
        }
    }

    /** Sort du verrouillage (Mode Android). */
    fun leave(act: Activity) {
        if (!isOwner(act)) return
        try { act.stopLockTask() } catch (_: Exception) { }
        try { dpm(act).setStatusBarDisabled(admin(act), false) } catch (_: Exception) { }
    }

    /** Retire complètement le mode système et remet Android comme avant. */
    fun disable(act: Activity) {
        if (!isOwner(act)) return
        leave(act)
        val d = dpm(act); val a = admin(act)
        for (p in Prefs.of(act).getStringSet("hiddenLaunchers", emptySet())!!) {
            try { d.setApplicationHidden(a, p, false) } catch (_: Exception) { }
        }
        Prefs.of(act).edit().remove("hiddenLaunchers").apply()
        try { d.setKeyguardDisabled(a, false) } catch (_: Exception) { }
        try { d.clearPackagePersistentPreferredActivities(a, act.packageName) } catch (_: Exception) { }
        try { d.setLockTaskPackages(a, arrayOf()) } catch (_: Exception) { }
        try { d.clearDeviceOwnerApp(act.packageName) } catch (_: Exception) { }
        lastCount = -1
    }

    // ---------- Activation par Shizuku (une seule fois) ----------

    fun shizukuRunning(): Boolean = try { Shizuku.pingBinder() } catch (_: Throwable) { false }

    fun shizukuAllowed(): Boolean = try { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED } catch (_: Throwable) { false }

    /** Lance une commande avec les droits de Shizuku. Renvoie (réussi, texte affiché). */
    fun shizukuExec(cmd: String): Pair<Boolean, String> = try {
        val m = Shizuku::class.java.getDeclaredMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        val p = m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
        val out = p.inputStream.bufferedReader().readText() + p.errorStream.bufferedReader().readText()
        p.waitFor()
        (p.exitValue() == 0) to out.trim()
    } catch (e: Throwable) { false to (e.cause?.message ?: e.message ?: e.javaClass.simpleName) }
}
