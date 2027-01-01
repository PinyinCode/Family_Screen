package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.FamilyScreenApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as FamilyScreenApp
                val settings = app.settingsStore.getSnapshot()
                // After a remote update the service must come back even without auto-start.
                val telegramDirectConfigured = settings.telegramDirectApiConfigured &&
                    settings.telegramDirectGroupId.isNotBlank() && settings.telegramDirectAllowedUserIds.isNotBlank()
                if (settings.autoStartOnBoot || settings.tvLocked || telegramDirectConfigured || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    app.logger.info("FS_BOOT", "Khởi động FamilyScreenService từ $action (locked=${settings.tvLocked})")
                    if (settings.serverUrl.isNotBlank() && settings.deviceToken.isNotBlank()) {
                        ServiceWatchdogReceiver.schedule(context, 15_000L)
                    }
                    runCatching {
                        FamilyScreenService.start(context, FamilyScreenService.ACTION_START_OR_SYNC)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
