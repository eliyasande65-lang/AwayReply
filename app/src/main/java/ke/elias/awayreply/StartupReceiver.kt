package ke.elias.awayreply

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.NotificationListenerService

/**
 * Requests Android to rebind the authorized notification listener after a
 * reboot or app update. Android owns the listener lifecycle; no competing
 * permanent service is started here.
 */
class StartupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                try {
                    NotificationListenerService.requestRebind(
                        ComponentName(context, ReplyService::class.java)
                    )
                    ReplyService.log(context, "Startup recovery requested after " + intent.action)
                } catch (e: Exception) {
                    ReplyService.log(
                        context,
                        "Startup recovery failed: " + (e.message ?: e.javaClass.simpleName)
                    )
                }
            }
        }
    }
}
