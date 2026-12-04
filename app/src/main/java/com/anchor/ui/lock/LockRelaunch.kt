package com.anchor.ui.lock

import android.content.Context
import android.os.PowerManager

/**
 * When a lockdown screen that is losing the foreground should bring itself
 * straight back.
 *
 * Not when the screen is going off. The screen timing out pauses the lock
 * like anything else; relaunching it then, on a lock allowed over the
 * keyguard, woke the screen again, which timed out again, and the phone sat
 * lit until it was answered. The lock is still on top when the screen comes
 * back on, so nothing is lost by letting it sleep.
 */
object LockRelaunch {
    fun shouldReassert(lockActive: Boolean, finishing: Boolean, screenOn: Boolean): Boolean =
        lockActive && !finishing && screenOn

    fun screenOn(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isInteractive != false
}
