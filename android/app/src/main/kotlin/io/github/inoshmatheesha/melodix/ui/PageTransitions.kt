package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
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
import io.github.inoshmatheesha.melodix.feature.settings.navigation.ImportRoute
import io.github.inoshmatheesha.melodix.feature.settings.navigation.UpdatesRoute

/*
 * How pages change, like on an iPhone:
 * - Going back (the back button, gesture or an on-screen arrow): the page slides away to
 *   the right, and the page under it comes in from a little to the left, dimmed at first.
 *   With Android's predictive back this follows the finger.
 * - Opening a page from inside another one (a playlist, Radio, Updates, Import): it slides
 *   in from the right over the page it was opened from.
 * - Switching tabs: a quick fade with a slight zoom, as before.
 * With reduce motion everything changes at once. Every page has its own background
 * (core.ui `page`), so the two pages never show through each other.
 */

/** A page opened from inside another one, rather than a tab or a page from the More sheet. */
private fun NavDestination.isSubPage(): Boolean =
    hasRoute(PlaylistRoute::class) || hasRoute(RadioRoute::class) ||
        hasRoute(UpdatesRoute::class) || hasRoute(ImportRoute::class)

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageEnter(motion: MelodixMotion): EnterTransition = when {
    motion.reduced -> EnterTransition.None
    targetState.destination.isSubPage() -> slideInHorizontally(slide()) { it }
    else -> fadeIn(motion.effects()) + scaleIn(motion.gentle(), initialScale = 0.98f)
}

internal fun AnimatedContentTransitionScope<NavBackStackEntry>.pageExit(motion: MelodixMotion): ExitTransition = when {
    motion.reduced -> ExitTransition.None
    targetState.destination.isSubPage() -> slideOutHorizontally(slide()) { -it / PARALLAX } + fadeOut(slide(), targetAlpha = DIM)
    else -> fadeOut(motion.effects())
}

internal fun pagePopEnter(motion: MelodixMotion): EnterTransition =
    if (motion.reduced) EnterTransition.None
    else slideInHorizontally(slide()) { -it / PARALLAX } + fadeIn(slide(), initialAlpha = DIM)

internal fun pagePopExit(motion: MelodixMotion): ExitTransition =
    if (motion.reduced) ExitTransition.None else slideOutHorizontally(slide()) { it }

/** Durations, not springs: predictive back plays these at the finger's pace. */
private fun <T> slide() = tween<T>(SLIDE_MS, easing = SlideEasing)

/** Quick start, long soft landing, like iOS page pushes. */
private val SlideEasing = CubicBezierEasing(0.2f, 0.85f, 0.25f, 1f)
private const val SLIDE_MS = 380

/** The page underneath moves a quarter of the way, and is a little darker. */
private const val PARALLAX = 4
private const val DIM = 0.55f
