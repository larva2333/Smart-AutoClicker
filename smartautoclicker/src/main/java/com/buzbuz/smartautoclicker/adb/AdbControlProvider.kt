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
package com.buzbuz.smartautoclicker.adb

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log

import com.buzbuz.smartautoclicker.ComponentConfig
import com.buzbuz.smartautoclicker.accessibility.AccessibilityWatchdog
import com.buzbuz.smartautoclicker.core.base.data.AppComponentsProvider
import com.buzbuz.smartautoclicker.core.common.accessibility.domain.LocalAccessibilityServiceConnection
import com.buzbuz.smartautoclicker.core.common.permissions.AccessibilityAutoRestorer
import com.buzbuz.smartautoclicker.core.display.config.DisplayConfigManager
import com.buzbuz.smartautoclicker.core.domain.IRepository
import com.buzbuz.smartautoclicker.core.domain.model.event.ScreenEvent
import com.buzbuz.smartautoclicker.core.dumb.domain.IDumbRepository
import com.buzbuz.smartautoclicker.core.processing.domain.SmartProcessingRepository
import com.buzbuz.smartautoclicker.feature.backup.domain.Backup
import com.buzbuz.smartautoclicker.feature.backup.domain.BackupRepository

import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

import org.json.JSONArray
import org.json.JSONObject

import java.io.File

/**
 * ADB-only automation interface reachable via:
 * `adb shell content call --uri content://<packageName>.adb --method <method> [--arg <arg>]`
 *
 * Only `shell` (UID 2000), `root` (UID 0), or the app itself may invoke this provider.
 */
class AdbControlProvider : ContentProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface AdbEntryPoint {
        fun backupRepository(): BackupRepository
        fun smartRepository(): IRepository
        fun dumbRepository(): IDumbRepository
        fun displayConfigManager(): DisplayConfigManager
        fun serviceConnection(): LocalAccessibilityServiceConnection
        fun smartProcessingRepository(): SmartProcessingRepository
        fun appComponentsProvider(): AppComponentsProvider
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        enforceShellOrSelf()
        val appContext = context?.applicationContext
            ?: return errorBundle("Application context unavailable")
        val deps = EntryPointAccessors.fromApplication(appContext, AdbEntryPoint::class.java)

        return try {
            when (method) {
                "ping", "status" -> buildStatusBundle(appContext, deps)
                "help" -> Bundle().apply {
                    putBoolean("ok", true)
                    putString(
                        "methods",
                        "ping, status, restore_accessibility, list_scenarios, inspect_scenario, import_zip, export_zip, delete_scenario, stop_scenario",
                    )
                }
                "restore_accessibility" -> handleRestoreAccessibility(appContext, deps)
                "list_scenarios" -> handleListScenarios(deps)
                "inspect_scenario" -> handleInspectScenario(deps, arg)
                "import_zip" -> handleImportZip(appContext, deps, arg, extras)
                "export_zip" -> handleExportZip(deps, arg, extras)
                "delete_scenario" -> handleDeleteScenario(deps, arg)
                "stop_scenario" -> handleStopScenario(deps)
                else -> errorBundle("Unknown method: $method")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "ADB call failed: method=$method arg=$arg", t)
            errorBundle("${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun enforceShellOrSelf() {
        val uid = Binder.getCallingUid()
        if (uid != Process.SHELL_UID && uid != Process.ROOT_UID && uid != Process.myUid()) {
            throw SecurityException("Unauthorized caller uid=$uid")
        }
    }

    private fun buildStatusBundle(appContext: Context, deps: AdbEntryPoint): Bundle {
        val smarts = runBlocking(Dispatchers.IO) { deps.smartRepository().scenarios.first() }
        val dumbs = runBlocking(Dispatchers.IO) { deps.dumbRepository().dumbScenarios.first() }
        val serviceComp = ComponentConfig.smartAutoClickerService
        return Bundle().apply {
            putBoolean("ok", true)
            putString("packageName", appContext.packageName)
            putBoolean("hasWriteSecureSettings", AccessibilityAutoRestorer.hasPermission(appContext))
            putBoolean(
                "isAccessibilityEnabledInSettings",
                AccessibilityAutoRestorer.isEnabledInSettings(appContext, serviceComp),
            )
            putBoolean("isAccessibilityBound", deps.serviceConnection().isServiceStarted())
            putBoolean("isScenarioRunning", deps.smartProcessingRepository().isRunning())
            putLong("activeScenarioId", deps.smartProcessingRepository().scenarioId.value?.databaseId ?: -1L)
            putInt("smartScenarioCount", smarts.size)
            putInt("dumbScenarioCount", dumbs.size)
            putString("externalFilesDir", appContext.getExternalFilesDir(null)?.absolutePath ?: "")
        }
    }

    private fun handleRestoreAccessibility(appContext: Context, deps: AdbEntryPoint): Bundle {
        val serviceComp = ComponentConfig.smartAutoClickerService
        val forceRebind = AccessibilityAutoRestorer.isEnabledInSettings(appContext, serviceComp)
        val wrote = AccessibilityAutoRestorer.tryRestore(appContext, serviceComp, forceRebind = forceRebind)
        if (wrote) {
            AccessibilityWatchdog.schedule(appContext)
            repeat(20) {
                if (deps.serviceConnection().isServiceStarted()) return@repeat
                Thread.sleep(50L)
            }
        }
        return buildStatusBundle(appContext, deps).apply {
            putBoolean("wroteSettings", wrote)
        }
    }

    private fun handleListScenarios(deps: AdbEntryPoint): Bundle = runBlocking(Dispatchers.IO) {
        val smarts = deps.smartRepository().scenarios.first()
        val dumbs = deps.dumbRepository().dumbScenarios.first()
        val arr = JSONArray()
        smarts.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("id", s.id.databaseId)
                    put("name", s.name)
                    put("type", "smart")
                    put("eventCount", s.eventCount)
                    put("detectionQuality", s.detectionQuality)
                }
            )
        }
        dumbs.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("id", d.id.databaseId)
                    put("name", d.name)
                    put("type", "dumb")
                    put("actionCount", d.dumbActions.size)
                }
            )
        }
        Bundle().apply {
            putBoolean("ok", true)
            putInt("smartCount", smarts.size)
            putInt("dumbCount", dumbs.size)
            putString("json", arr.toString())
        }
    }

    private fun handleInspectScenario(deps: AdbEntryPoint, target: String?): Bundle {
        if (target.isNullOrBlank()) return errorBundle("Missing --arg <scenario id or name>")
        return runBlocking(Dispatchers.IO) {
            val smarts = deps.smartRepository().scenarios.first()
            val targetId = target.toLongOrNull()
            val matched = smarts.firstOrNull { (targetId != null && it.id.databaseId == targetId) || it.name == target }
                ?: return@runBlocking errorBundle("Smart scenario not found: $target")

            val screenEvents = deps.smartRepository().getScreenEvents(matched.id.databaseId)
            val triggerEvents = deps.smartRepository().getTriggerEvents(matched.id.databaseId)
            val eventsJson = JSONArray()
            (screenEvents + triggerEvents).forEach { ev ->
                eventsJson.put(
                    JSONObject().apply {
                        put("id", ev.id.databaseId)
                        put("name", ev.name)
                        put("enabledOnStart", ev.enabledOnStart)
                        put("priority", (ev as? ScreenEvent)?.priority ?: -1)
                        put("conditionCount", ev.conditions.size)
                        put("actionCount", ev.actions.size)
                    }
                )
            }
            val obj = JSONObject().apply {
                put("id", matched.id.databaseId)
                put("name", matched.name)
                put("detectionQuality", matched.detectionQuality)
                put("events", eventsJson)
            }
            Bundle().apply {
                putBoolean("ok", true)
                putString("json", obj.toString())
            }
        }
    }

    private fun handleImportZip(
        appContext: Context,
        deps: AdbEntryPoint,
        arg: String?,
        extras: Bundle?,
    ): Bundle {
        if (arg.isNullOrBlank()) return errorBundle("Missing --arg <zip path or uri>")
        val uri = if (arg.startsWith("content://") || arg.startsWith("file://")) {
            Uri.parse(arg)
        } else {
            val file = File(arg)
            if (!file.exists()) return errorBundle("File does not exist: $arg")
            if (!file.canRead()) {
                val extDir = appContext.getExternalFilesDir(null)?.absolutePath ?: ""
                return errorBundle("File not readable (scoped storage): $arg. Push to $extDir instead.")
            }
            Uri.fromFile(file)
        }

        val replace = extras?.getBoolean("replace", true) ?: true
        return runBlocking(Dispatchers.IO) {
            val beforeSmarts = deps.smartRepository().scenarios.first()
            val beforeDumbs = deps.dumbRepository().dumbScenarios.first()
            val beforeSmartIds = beforeSmarts.map { it.id.databaseId }.toSet()
            val beforeDumbIds = beforeDumbs.map { it.id.databaseId }.toSet()

            val screenSize = deps.displayConfigManager().displayConfig.sizePx
            var result: Backup = Backup.Error
            deps.backupRepository().restoreScenarioBackup(uri, screenSize).collect { state ->
                if (state is Backup.Completed || state is Backup.Error) {
                    result = state
                }
            }

            when (val r = result) {
                is Backup.Error -> errorBundle("Backup import failed for $uri")
                is Backup.Completed -> {
                    val afterSmarts = deps.smartRepository().scenarios.first()
                    val afterDumbs = deps.dumbRepository().dumbScenarios.first()
                    val addedSmarts = afterSmarts.filter { it.id.databaseId !in beforeSmartIds }
                    val addedDumbs = afterDumbs.filter { it.id.databaseId !in beforeDumbIds }

                    var replacedCount = 0
                    if (replace && r.successCount > 0 && r.failureCount == 0) {
                        val addedSmartNames = addedSmarts.map { it.name }.toSet()
                        val addedDumbNames = addedDumbs.map { it.name }.toSet()
                        beforeSmarts.filter { it.name in addedSmartNames }.forEach { old ->
                            deps.smartRepository().deleteScenario(old.id)
                            replacedCount++
                        }
                        beforeDumbs.filter { it.name in addedDumbNames }.forEach { old ->
                            deps.dumbRepository().deleteDumbScenario(old)
                            replacedCount++
                        }
                    }

                    Bundle().apply {
                        putBoolean("ok", r.failureCount == 0 && r.successCount > 0)
                        putInt("successCount", r.successCount)
                        putInt("failureCount", r.failureCount)
                        putBoolean("compatWarning", r.compatWarning)
                        putInt("replacedCount", replacedCount)
                        putString("importedSmartIds", addedSmarts.joinToString(",") { it.id.databaseId.toString() })
                        putString("importedNames", (addedSmarts.map { it.name } + addedDumbs.map { it.name }).joinToString(","))
                    }
                }
                else -> errorBundle("Unexpected backup state: $result")
            }
        }
    }

    private fun handleExportZip(deps: AdbEntryPoint, arg: String?, extras: Bundle?): Bundle {
        if (arg.isNullOrBlank()) return errorBundle("Missing --arg <output zip file path>")
        val outFile = File(arg)
        outFile.parentFile?.mkdirs()

        return runBlocking(Dispatchers.IO) {
            val smarts = deps.smartRepository().scenarios.first()
            val dumbs = deps.dumbRepository().dumbScenarios.first()
            val targetId = extras?.getLong("id", -1L)?.takeIf { it > 0L }
            val targetName = extras?.getString("name")

            val smartIds = smarts.filter {
                (targetId == null && targetName == null) ||
                    (targetId != null && it.id.databaseId == targetId) ||
                    (targetName != null && it.name == targetName)
            }.map { it.id.databaseId }

            val dumbIds = dumbs.filter {
                (targetId == null && targetName == null) ||
                    (targetId != null && it.id.databaseId == targetId) ||
                    (targetName != null && it.name == targetName)
            }.map { it.id.databaseId }

            if (smartIds.isEmpty() && dumbIds.isEmpty()) {
                return@runBlocking errorBundle("No matching scenarios to export")
            }

            val screenSize = deps.displayConfigManager().displayConfig.sizePx
            var result: Backup = Backup.Error
            deps.backupRepository().createScenarioBackup(
                zipFileUri = Uri.fromFile(outFile),
                dumbScenarios = dumbIds,
                smartScenarios = smartIds,
                screenSize = screenSize,
            ).collect { state ->
                if (state is Backup.Completed || state is Backup.Error) {
                    result = state
                }
            }

            when (val r = result) {
                is Backup.Error -> errorBundle("Export failed to $arg")
                is Backup.Completed -> Bundle().apply {
                    putBoolean("ok", r.failureCount == 0)
                    putInt("successCount", r.successCount)
                    putInt("failureCount", r.failureCount)
                    putString("path", outFile.absolutePath)
                    putLong("bytes", outFile.length())
                }
                else -> errorBundle("Unexpected export state: $result")
            }
        }
    }

    private fun handleDeleteScenario(deps: AdbEntryPoint, target: String?): Bundle {
        if (target.isNullOrBlank()) return errorBundle("Missing --arg <scenario id or name>")
        return runBlocking(Dispatchers.IO) {
            val targetId = target.toLongOrNull()
            var deleted = 0
            deps.smartRepository().scenarios.first()
                .filter { (targetId != null && it.id.databaseId == targetId) || it.name == target }
                .forEach {
                    deps.smartRepository().deleteScenario(it.id)
                    deleted++
                }
            deps.dumbRepository().dumbScenarios.first()
                .filter { (targetId != null && it.id.databaseId == targetId) || it.name == target }
                .forEach {
                    deps.dumbRepository().deleteDumbScenario(it)
                    deleted++
                }
            Bundle().apply {
                putBoolean("ok", deleted > 0)
                putInt("deletedCount", deleted)
            }
        }
    }

    private fun handleStopScenario(deps: AdbEntryPoint): Bundle {
        val localService = deps.serviceConnection().getLocalService()
            ?: return errorBundle("Accessibility service is not running")
        Handler(Looper.getMainLooper()).post {
            localService.stopScenario()
        }
        return Bundle().apply {
            putBoolean("ok", true)
        }
    }

    private fun errorBundle(message: String): Bundle = Bundle().apply {
        putBoolean("ok", false)
        putString("error", message)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val TAG = "AdbControlProvider"
    }
}
