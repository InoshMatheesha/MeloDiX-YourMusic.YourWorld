package io.github.inoshmatheesha.melodix.ui

import android.os.Bundle
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Stable
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixMotion
import io.github.inoshmatheesha.melodix.feature.home.navigation.RadioRoute
import io.github.inoshmatheesha.melodix.feature.library.navigation.PlaylistRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.AccountRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.ImportRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.UpdatesRoute

/*
 * How pages change, like on an iPhone:
 * - Going back slides the page away to the right, and the page under it comes in from a
 *   little to the left, dimmed at first. It is one smooth glide, slow at both ends, with
 *   no jump at the start.
 * - Dragging back (Android's back gesture, or a finger from the left edge, see
 *   BackSwipe.kt): the page stays exactly under the finger. Let go and it glides the rest
 *   of the way at the finger's pace, or slides back if the drag is cancelled.
 * - Opening a page from inside another one (a playlist, Radio, Updates, Import): it slides
 *   in from the right over the page it was opened from.
 * - Switching tabs (Home too): a quick fade with a slight zoom. Home is always at the
 *   bottom of the back stack, so to the NavHost going there is "back"; [TabSwitches] knows
 *   a tapped tab from a real Back.
 * With reduce motion everything changes at once. Every page has its own background
 * (core.ui `page`), so the two pages never show through each other.
 */

/** A page opened from inside another one, rather than a tab or a page from the More sheet. */
private fun NavDestination.isSubPage(): Boolean =
    hasRoute(PlaylistRoute::class) || hasRoute(RadioRoute::class) ||
        hasRoute(UpdatesRoute::class) || hasRoute(ImportRoute::class) ||
        hasRoute(AccountRoute::class)

/**
 * Whether the page showing now was chosen in the tab bar (or the More sheet, or the search
 * pill), rather than opened from inside another page or reached with Back.
 */
@Stable
internal class TabSwitches : NavController.OnDestinationChangedListener {
    /** Not state on purpose: read only when a transition starts. */
    var latest = false
        private set
    private var choosing = false

    /** Run the navigation to a chosen page inside this. */
    fun choose(navigate: () -> Unit) {
        choosing = true
        try {
            navigate()
        } finally {
            choosing = false
        }
    }

    // Called during the navigation itself, before any page is drawn.
    override fun onDestinationChanged(controller: NavController, destination: NavDestination, arguments: Bundle?) {
        latest = choosing
    }
}

private fun tabEnter(motion: MelodixMotion): EnterTransition =
    fadeIn(motion.effects()) + scaleIn(motion.gentle(), initialScale = 0.98f)

private fun tabExit(motion: MelodixMotion): ExitTransition = fadeOut(motion.effects())

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageEnter(motion: MelodixMotion, byTab: Boolean): EnterTransition = when {
    motion.reduced -> EnterTransition.None
    byTab -> tabEnter(motion)
    targetState.destination.isSubPage() -> slideInHorizontally(glide()) { it }
    else -> tabEnter(motion)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageExit(motion: MelodixMotion, byTab: Boolean): ExitTransition = when {
    motion.reduced -> ExitTransition.None
    byTab -> tabExit(motion)
    targetState.destination.isSubPage() -> slideOutHorizontally(glide()) { -(it * PARALLAX).toInt() } + fadeOut(glide(), targetAlpha = DIM)
    else -> tabExit(motion)
}

/** Back by a press (the back button, an on-screen arrow, or a back gesture on Android 13 and older). */
internal fun pagePopEnter(motion: MelodixMotion, byTab: Boolean): EnterTransition = when {
    motion.reduced -> EnterTransition.None
    byTab -> tabEnter(motion)
    else -> slideInHorizontally(glide()) { -(it * PARALLAX).toInt() } + fadeIn(glide(), initialAlpha = DIM)
}

internal fun pagePopExit(motion: MelodixMotion, byTab: Boolean): ExitTransition = when {
    motion.reduced -> ExitTransition.None
    byTab -> tabExit(motion)
    else -> slideOutHorizontally(glide()) { it }
}

/** Back by dragging: the same movement, played at the finger's position. */
internal fun pagePredictivePopEnter(motion: MelodixMotion): EnterTransition =
    if (motion.reduced) EnterTransition.None
    else slideInHorizontally(follow()) { -(it * PARALLAX).toInt() } + fadeIn(follow(), initialAlpha = DIM)

internal fun pagePredictivePopExit(motion: MelodixMotion): ExitTransition =
    if (motion.reduced) ExitTransition.None else slideOutHorizontally(follow()) { it }

/**
 * Pressing back or opening a page: a spring with no bounce. It starts from rest and
 * speeds up gently, so nothing pops, then settles softly.
 */
private fun <T> glide(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = GLIDE_STIFFNESS)

/**
 * Dragging back: the transition is seeked to the drag's progress, so it needs a duration,
 * and its easing decides where the page is for a given finger position. [FingerEasing]
 * keeps the page under the finger; after letting go the rest plays at the same speed.
 */
private fun <T> follow(): FiniteAnimationSpec<T> = tween(FOLLOW_MS, easing = FingerEasing)

/**
 * Straight (1:1 with the finger) for the first [FOLLOW_STRAIGHT] of the way, then a soft
 * landing: a curve that starts at the same speed and slows to a stop at the end.
 */
private val FingerEasing = Easing { x ->
    if (x <= FOLLOW_STRAIGHT) x
    else {
        val s = (x - FOLLOW_STRAIGHT) / (1f - FOLLOW_STRAIGHT)
        // Hermite curve from (0, 0) to (1, 1): start slope 1, end slope 0.
        val landing = (s * s * s - 2f * s * s + s) + (-2f * s * s * s + 3f * s * s)
        FOLLOW_STRAIGHT + (1f - FOLLOW_STRAIGHT) * landing
    }
}

private const val GLIDE_STIFFNESS = 300f
private const val FOLLOW_MS = 420
private const val FOLLOW_STRAIGHT = 0.6f

/** The page underneath moves 30% of the way, and is a little darker. */
private const val PARALLAX = 0.3f
private const val DIM = 0.55f
