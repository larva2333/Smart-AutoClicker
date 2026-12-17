/*
 * Copyright (C) 2026
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.buzbuz.smartautoclicker.accessibility

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.buzbuz.smartautoclicker.ComponentConfig
import com.buzbuz.smartautoclicker.core.common.permissions.AccessibilityAutoRestorer

/**
 * Periodic AlarmManager watchdog that keeps [com.buzbuz.smartautoclicker.SmartAutoClickerService]
 * enabled via [android.Manifest.permission.WRITE_SECURE_SETTINGS] if killed in background.
 */
internal object AccessibilityWatchdog {

    private const val TAG = "KlickrA11yWatchdog"
    private const val ACTION_CHECK = "com.buzbuz.smartautoclicker.action.CHECK_ACCESSIBILITY"
    private const val REQUEST_CODE = 5101
    private const val INTERVAL_MS = 15 * 60 * 1000L

    @Volatile
    var isServiceConnected: Boolean = false

    fun schedule(context: Context) {
        val appContext = context.applicationContext
        if (!AccessibilityAutoRestorer.hasPermission(appContext)) return
        val alarmManager = appContext.getSystemService(AlarmManager::class.java) ?: return
        val triggerAt = System.currentTimeMillis() + INTERVAL_MS
        try {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pendingIntent(appContext, PendingIntent.FLAG_UPDATE_CURRENT),
            )
        } catch (ex: RuntimeException) {
            Log.w(TAG, "schedule failed", ex)
        }
    }

    fun checkAndRestore(context: Context, onlyIfEverEnabled: Boolean = true) {
        val appContext = context.applicationContext
        if (!AccessibilityAutoRestorer.hasPermission(appContext)) return
        if (onlyIfEverEnabled && !AccessibilityAutoRestorer.hasEverEnabled(appContext)) return
        if (isServiceConnected) return

        val serviceComponent = ComponentConfig.smartAutoClickerService
        val forceRebind = AccessibilityAutoRestorer.isEnabledInSettings(appContext, serviceComponent)
        AccessibilityAutoRestorer.tryRestore(appContext, serviceComponent, forceRebind = forceRebind)
    }

    private fun pendingIntent(context: Context, flags: Int): PendingIntent {
        val intent = Intent(context, AccessibilityWatchdogReceiver::class.java).setAction(ACTION_CHECK)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            flags or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
