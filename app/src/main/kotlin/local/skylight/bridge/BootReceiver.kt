package local.skylight.bridge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val events = BridgeLog(context)
        if (!BridgeConfig(context).startOnBoot) {
            events.record("Boot completed. Start on boot is off.")
            return
        }

        events.record("Boot completed. Starting the bridge.")
        BridgeService.requestStart(context)
    }
}
