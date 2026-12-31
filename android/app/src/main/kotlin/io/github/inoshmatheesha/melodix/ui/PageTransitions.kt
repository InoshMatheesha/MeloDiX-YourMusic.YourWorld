package io.github.inoshmatheesha.melodix.ui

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
import androidx.navigation.NavBackStackEntry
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
 * - Switching tabs: a quick fade with a slight zoom.
 * With reduce motion everything changes at once. Every page has its own background
 * (core.ui `page`), so the two pages never show through each other.
 */

/** A page opened from inside another one, rather than a tab or a page from the More sheet. */
private fun NavDestination.isSubPage(): Boolean =
    hasRoute(PlaylistRoute::class) || hasRoute(RadioRoute::class) ||
        hasRoute(UpdatesRoute::class) || hasRoute(ImportRoute::class) ||
        hasRoute(AccountRoute::class)

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageEnter(motion: MelodixMotion): EnterTransition = when {
    motion.reduced -> EnterTransition.None
    targetState.destination.isSubPage() -> slideInHorizontally(glide()) { it }
    else -> fadeIn(motion.effects()) + scaleIn(motion.gentle(), initialScale = 0.98f)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageExit(motion: MelodixMotion): ExitTransition = when {
    motion.reduced -> ExitTransition.None
    targetState.destination.isSubPage() -> slideOutHorizontally(glide()) { -(it * PARALLAX).toInt() } + fadeOut(glide(), targetAlpha = DIM)
    else -> fadeOut(motion.effects())
}

/** Back by a press (the back button, an on-screen arrow, or a back gesture on Android 13 and older). */
internal fun pagePopEnter(motion: MelodixMotion): EnterTransition =
    if (motion.reduced) EnterTransition.None
    else slideInHorizontally(glide()) { -(it * PARALLAX).toInt() } + fadeIn(glide(), initialAlpha = DIM)

internal fun pagePopExit(motion: MelodixMotion): ExitTransition =
    if (motion.reduced) ExitTransition.None else slideOutHorizontally(glide()) { it }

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
