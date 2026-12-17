/*
 * Copyright (C) 2024 Kevin Buzeau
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
package com.buzbuz.smartautoclicker.core.base.extensions

import android.app.Dialog
import android.os.Build
import android.util.Log
import android.view.View
import android.view.WindowManager

import java.lang.reflect.Field


fun WindowManager.safeAddView(view: View?, params: WindowManager.LayoutParams?): Boolean {
    if (view == null || params == null) return false

    return tryWithOverlayFallback(
        label = "view",
        getType = { params.type },
        setType = { params.type = it },
        action = { addView(view, params) },
    )
}

fun Dialog.safeShowOverlay(): Boolean {
    val currentWindow = window
    if (currentWindow == null) {
        show()
        return true
    }
    return tryWithOverlayFallback(
        label = "dialog",
        getType = { currentWindow.attributes.type },
        setType = { currentWindow.setType(it) },
        action = { show() },
    )
}

private inline fun tryWithOverlayFallback(
    label: String,
    getType: () -> Int,
    setType: (Int) -> Unit,
    action: () -> Unit,
): Boolean {
    return try {
        action()
        true
    } catch (ex: WindowManager.BadTokenException) {
        if (getType() == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            Log.w(TAG, "TYPE_ACCESSIBILITY_OVERLAY rejected for $label (${ex.message}), falling back to TYPE_APPLICATION_OVERLAY")
            setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            try {
                action()
                true
            } catch (fallbackEx: RuntimeException) {
                Log.e(TAG, "Fallback TYPE_APPLICATION_OVERLAY $label failed", fallbackEx)
                false
            }
        } else {
            Log.e(TAG, "Can't add $label to window manager, permission is denied !", ex)
            false
        }
    }
}

fun WindowManager.safeUpdateViewLayout(view: View, params: WindowManager.LayoutParams?): Boolean {
    return try {
        updateViewLayout(view, params)
        true
    } catch (_: IllegalArgumentException) {
        false
    }
}

fun WindowManager.safeRemoveView(view: View) {
    try {
        removeView(view)
    } catch (_: IllegalArgumentException) {}
}

fun WindowManager.LayoutParams.disableMoveAnimations() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        setCanPlayMoveAnimation(false)
    } else {
        val wp = WindowManager.LayoutParams()
        val className = "android.view.WindowManager\$LayoutParams"
        try {
            val layoutParamsClass = Class.forName(className)
            val noAnimFlagField: Field = layoutParamsClass.getField("PRIVATE_FLAG_NO_MOVE_ANIMATION")
            layoutParamsClass.getField("privateFlags").apply {
                setInt(wp, getInt(wp) or noAnimFlagField.getInt(wp))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Can't disable move animations !")
        }
    }
}

private const val TAG = "WindowManagerExt"