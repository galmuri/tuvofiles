package me.zhanghai.android.files.util

import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.transition.Fade
import android.transition.Slide
import android.transition.TransitionManager

/**
 * Short movements for views that appear and disappear, with the curve that the screens of an
 * iPhone use. Called right before the view's visibility is changed; only that view moves.
 */
object IosMotion {
    private val curve = PathInterpolator(0.32f, 0.72f, 0f, 1f)

    /** The view slides in from, and out to, the edge [gravity] (a [android.view.Gravity] edge). */
    fun prepareSlide(target: View, gravity: Int) {
        val parent = target.parent as? ViewGroup ?: return
        TransitionManager.beginDelayedTransition(
            parent, Slide(gravity).addTarget(target).setDuration(260).setInterpolator(curve)
        )
    }

    /** The view fades in or out. */
    fun prepareFade(target: View) {
        val parent = target.parent as? ViewGroup ?: return
        TransitionManager.beginDelayedTransition(
            parent, Fade().addTarget(target).setDuration(220).setInterpolator(curve)
        )
    }
}
