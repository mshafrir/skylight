package local.skylight.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED || !BridgeConfig(context).startOnBoot) return

        val service = Intent(context, BridgeService::class.java).setAction(BridgeService.ACTION_START)
        try {
            context.startForegroundService(service)
        } catch (error: SecurityException) {
            reportStartupFailure(error)
        } catch (error: IllegalStateException) {
            reportStartupFailure(error)
        }
    }

    private fun reportStartupFailure(error: RuntimeException) {
        BridgeService.error = "Android blocked startup at boot. Start the bridge from the app."
        Log.w("SkylightBridge", BridgeService.error.orEmpty(), error)
    }
}
