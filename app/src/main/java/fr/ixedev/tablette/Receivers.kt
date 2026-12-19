package fr.ixedev.tablette

import android.app.admin.DeviceAdminReceiver
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Autorisation de mise en veille (minuteur). */
class AdminReceiver : DeviceAdminReceiver()

/** Relance le bouton rond au démarrage de la tablette. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            OverlayService.send(context, OverlayService.ACTION_START)
        }
    }
}
