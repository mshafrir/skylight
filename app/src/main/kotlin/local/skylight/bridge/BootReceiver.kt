package local.skylight.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val events = BridgeLog(context)
        if (!BridgeConfig(context).startOnBoot) {
            events.record("Boot completed. Start on boot is off.")
            return
        }

        events.record("Boot completed. Starting the bridge.")
        val service = Intent(
            context,
            BridgeService::class.java
        ).setAction(BridgeService.ACTION_START)
        try {
            context.startForegroundService(service)
        } catch (error: SecurityException) {
            reportStartupFailure(events, error)
        } catch (error: IllegalStateException) {
            reportStartupFailure(events, error)
        }
    }

    private fun reportStartupFailure(events: BridgeLog, error: RuntimeException) {
        BridgeService.error = "Android blocked startup at boot. Start the bridge from the app."
        events.record("Startup failed: Android blocked startup at boot.")
        Log.w("SkylightBridge", BridgeService.error.orEmpty(), error)
    }
}
