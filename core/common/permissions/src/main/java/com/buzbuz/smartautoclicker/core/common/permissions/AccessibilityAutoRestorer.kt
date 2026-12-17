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
package com.buzbuz.smartautoclicker.core.common.permissions

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import androidx.core.content.edit

/**
 * Restores and rebinds the accessibility service via [Manifest.permission.WRITE_SECURE_SETTINGS]
 * (pre-granted with ADB or Shizuku) when OEM background policies turn it off or stall binding.
 */
object AccessibilityAutoRestorer {

    private const val TAG = "A11yAutoRestorer"
    private const val PREFS_NAME = "accessibility_auto_restore"
    private const val KEY_EVER_ENABLED = "ever_enabled"
    private const val REBIND_COOLDOWN_MS = 3_000L

    @Volatile
    private var lastWriteUptimeMs: Long = 0L

    fun hasPermission(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    fun markEverEnabled(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_EVER_ENABLED, true) }
    }

    fun hasEverEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_EVER_ENABLED, false)

    private fun resolveTargetComponent(context: Context, serviceComponent: ComponentName): ComponentName =
        ComponentName(context.applicationContext.packageName, serviceComponent.className)

    fun isEnabledInSettings(context: Context, serviceComponent: ComponentName): Boolean {
        val target = resolveTargetComponent(context, serviceComponent)
        val raw = Settings.Secure.getString(
            context.applicationContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        )
        if (TextUtils.isEmpty(raw)) return false

        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(raw)
        while (splitter.hasNext()) {
            val item = splitter.next().trim()
            if (item.isEmpty()) continue
            val parsed = ComponentName.unflattenFromString(item)
            if (target == parsed) return true
        }
        return false
    }

    fun tryRestore(
        context: Context,
        serviceComponent: ComponentName,
        forceRebind: Boolean = false,
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasPermission(appContext)) return false

        val target = resolveTargetComponent(appContext, serviceComponent)
        val resolver = appContext.contentResolver
        return try {
            val raw = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            )
            val others = ArrayList<String>()
            var alreadyPresent = false

            if (!TextUtils.isEmpty(raw)) {
                val splitter = TextUtils.SimpleStringSplitter(':')
                splitter.setString(raw)
                while (splitter.hasNext()) {
                    val item = splitter.next().trim()
                    if (item.isEmpty()) continue
                    val parsed = ComponentName.unflattenFromString(item)
                    if (target == parsed) {
                        alreadyPresent = true
                    } else {
                        others.add(item)
                    }
                }
            }

            val now = SystemClock.uptimeMillis()
            if (alreadyPresent && (!forceRebind || now - lastWriteUptimeMs < REBIND_COOLDOWN_MS)) {
                return true
            }

            if (alreadyPresent && forceRebind) {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    TextUtils.join(":", others),
                )
            }

            others.add(target.flattenToString())
            val updated = Settings.Secure.putString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                TextUtils.join(":", others),
            )
            val enabled = Settings.Secure.putInt(
                resolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                1,
            )
            if (updated && enabled) {
                lastWriteUptimeMs = SystemClock.uptimeMillis()
            }
            Log.i(
                TAG,
                "tryRestore: component=${target.flattenToShortString()} forceRebind=$forceRebind updated=$updated enabled=$enabled",
            )
            updated && enabled
        } catch (ex: RuntimeException) {
            Log.e(TAG, "tryRestore failed", ex)
            false
        }
    }
}
