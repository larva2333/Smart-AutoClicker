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
package com.buzbuz.smartautoclicker.core.common.overlays.menu.implementation.common

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.animation.AlphaAnimation
import android.view.animation.Animation
import android.view.animation.DecelerateInterpolator

import androidx.core.view.children
import com.buzbuz.smartautoclicker.core.base.Dumpable

import com.buzbuz.smartautoclicker.core.base.extensions.setListener
import java.io.PrintWriter

internal class OverlayMenuAnimations : Dumpable {

    /** Animation for showing the menu. */
    private val showOverlayMenuAnimation: Animation = AlphaAnimation(0f, 1f).apply {
        duration = SHOW_ANIMATION_DURATION_MS
        interpolator = DecelerateInterpolator()
    }
    /** Animation for showing the overlayView. */
    private val showOverlayViewAnimation: Animation = AlphaAnimation(0f, 1f).apply {
        duration = SHOW_ANIMATION_DURATION_MS
        interpolator = DecelerateInterpolator()
    }
    var showAnimationIsRunning: Boolean = false
        private set

    /** Animation for hiding the menu. */
    private val hideOverlayMenuAnimation: Animation = AlphaAnimation(1f, 0f).apply {
        duration = DISMISS_ANIMATION_DURATION_MS
        interpolator = DecelerateInterpolator()
    }
    /** Animation for showing the overlayView. */
    private val hideOverlayViewAnimation: Animation = AlphaAnimation(1f, 0f).apply {
        duration = DISMISS_ANIMATION_DURATION_MS
        interpolator = DecelerateInterpolator()
    }
    var hideAnimationIsRunning: Boolean = false
        private set

    private val mainHandler: Handler = Handler(Looper.getMainLooper())
    private var showTimeoutCallback: Runnable? = null
    private var hideTimeoutCallback: Runnable? = null

    fun startShowAnimation(view: View, overlayView: View? = null, onAnimationEnded: () -> Unit) {
        if (showAnimationIsRunning) return
        showAnimationIsRunning = true

        Log.d(TAG, "Start show animation on view ${view} with visibility ${view.visibility}")

        cancelHideAnimation()

        // A previous hide timeout may have left the views fully transparent, and AlphaAnimation is relative to it
        setViewsAlpha(view, overlayView, 1f)

        // Detached views never run View animations and drop view.postDelayed runnables until attached
        if (!view.isAttachedToWindow) {
            Log.w(TAG, "View is not attached to window, finishing show animation immediately")
            showAnimationIsRunning = false
            onAnimationEnded()
            return
        }

        val timeoutCallback = Runnable {
            Log.w(TAG, "Show animation timeout !")
            showTimeoutCallback = null
            showAnimationIsRunning = false
            showOverlayMenuAnimation.cancel()
            showOverlayViewAnimation.cancel()
            setViewsAlpha(view, overlayView, 1f)
            onAnimationEnded()
        }
        showTimeoutCallback = timeoutCallback
        mainHandler.postDelayed(timeoutCallback, ANIMATION_TIMEOUT_MS)

        showOverlayMenuAnimation.setListener(
            end = {
                Log.d(TAG, "Show animation ended")
                if (showTimeoutCallback === timeoutCallback) {
                    mainHandler.removeCallbacks(timeoutCallback)
                    showTimeoutCallback = null
                }
                showAnimationIsRunning = false
                onAnimationEnded()
            }
        )

        view.measure(MeasureSpec.EXACTLY, MeasureSpec.EXACTLY)
        view.startAnimation(showOverlayMenuAnimation)
        if (overlayView is ViewGroup && overlayView.childCount == 1) {
            overlayView.children.first().apply {
                alpha = 1f
                startAnimation(showOverlayViewAnimation)
            }
        }
    }

    fun startHideAnimation(view: View, overlayView: View? = null, onAnimationEnded: () -> Unit) {
        if (hideAnimationIsRunning) return
        hideAnimationIsRunning = true

        Log.d(TAG, "Start hide animation")

        cancelShowAnimation()

        // Detached views never run View animations and drop view.postDelayed runnables permanently
        if (!view.isAttachedToWindow) {
            Log.w(TAG, "View is not attached to window, finishing hide animation immediately")
            hideAnimationIsRunning = false
            setViewsAlpha(view, overlayView, 0f)
            onAnimationEnded()
            return
        }

        val timeoutCallback = Runnable {
            Log.w(TAG, "Hide animation timeout !")
            hideTimeoutCallback = null
            hideAnimationIsRunning = false
            hideOverlayMenuAnimation.cancel()
            hideOverlayViewAnimation.cancel()
            setViewsAlpha(view, overlayView, 0f)
            onAnimationEnded()
        }
        hideTimeoutCallback = timeoutCallback
        mainHandler.postDelayed(timeoutCallback, ANIMATION_TIMEOUT_MS)

        hideOverlayMenuAnimation.setListener(
            end = {
                Log.d(TAG, "Hide animation ended")
                if (hideTimeoutCallback === timeoutCallback) {
                    mainHandler.removeCallbacks(timeoutCallback)
                    hideTimeoutCallback = null
                }
                hideAnimationIsRunning = false
                onAnimationEnded()
            }
        )

        view.startAnimation(hideOverlayMenuAnimation)
        if (overlayView is ViewGroup && overlayView.childCount == 1) {
            overlayView.children.first().startAnimation(hideOverlayViewAnimation)
        }
    }

    private fun cancelShowAnimation() {
        showTimeoutCallback?.let {
            mainHandler.removeCallbacks(it)
            showTimeoutCallback = null
        }
        if (showAnimationIsRunning) {
            Log.d(TAG, "Show animation is running, stopping it first.")
            showOverlayMenuAnimation.setListener(end = null)
            showOverlayMenuAnimation.cancel()
            showOverlayViewAnimation.cancel()
            showAnimationIsRunning = false
        }
    }

    private fun cancelHideAnimation() {
        hideTimeoutCallback?.let {
            mainHandler.removeCallbacks(it)
            hideTimeoutCallback = null
        }
        if (hideAnimationIsRunning) {
            Log.d(TAG, "Hide animation is running, stopping it first.")
            hideOverlayMenuAnimation.setListener(end = null)
            hideOverlayMenuAnimation.cancel()
            hideOverlayViewAnimation.cancel()
            hideAnimationIsRunning = false
        }
    }

    private fun setViewsAlpha(view: View, overlayView: View?, alpha: Float) {
        view.alpha = alpha
        if (overlayView is ViewGroup && overlayView.childCount == 1) {
            overlayView.children.first().alpha = alpha
        }
    }

    override fun dump(writer: PrintWriter, prefix: CharSequence) {
        writer.append(prefix)
            .append("showIsRunning=$showAnimationIsRunning; ")
            .append("hideIsRunning=$hideAnimationIsRunning; ")
            .println()
    }
}

/** Duration of the show overlay menu animation. */
private const val SHOW_ANIMATION_DURATION_MS = 250L
/** Duration of the dismiss overlay menu animation. */
private const val DISMISS_ANIMATION_DURATION_MS = 150L
/** Timeout fallback duration if an animation never dispatches its end callback. */
private const val ANIMATION_TIMEOUT_MS = 1_000L
/** Tag for logs */
private const val TAG = "OverlayMenuAnimations"