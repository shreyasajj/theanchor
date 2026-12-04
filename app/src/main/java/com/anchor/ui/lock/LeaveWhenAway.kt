package com.anchor.ui.lock

import android.app.Activity
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

/** How often an evening screen asks whether you have left. */
const val AWAY_CHECK_MILLIS = 2 * 60_000L

/**
 * While [enabled] and the screen is in front, asks every [AWAY_CHECK_MILLIS]
 * whether you are known to be away, and calls [onAway] once if so. The
 * evening's screens are for being home; leaving takes them down, unless
 * the caller turns this off for something already under way.
 */
@Composable
fun LeaveWhenAway(enabled: Boolean, isAway: suspend () -> Boolean, onAway: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val away by rememberUpdatedState(onAway)
    LaunchedEffect(enabled) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(AWAY_CHECK_MILLIS)
                if (isAway()) {
                    away()
                    break
                }
            }
        }
    }
}

/** Close [activity] onto the home screen, not onto whatever was open behind it. */
fun leaveToHome(activity: Activity) {
    activity.startActivity(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    activity.finish()
}
