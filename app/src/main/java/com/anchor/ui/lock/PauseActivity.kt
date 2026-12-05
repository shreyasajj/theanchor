package com.anchor.ui.lock

import android.content.Context
import android.content.Intent
import android.content.Intent as AndroidIntent
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.anchor.domain.EveningDecision
import com.anchor.domain.LimitDecision
import com.anchor.data.settings.SettingsRepository
import com.anchor.di.ApplicationScope
import com.anchor.domain.LimitGate
import com.anchor.ui.home.streakLabel
import com.anchor.ui.components.StreakPlant
import com.anchor.domain.Streak
import com.anchor.domain.AnchorDate
import com.anchor.data.settings.EnforcementMode
import androidx.compose.runtime.collectAsState
import com.anchor.domain.PauseLedger
import com.anchor.ui.components.Eyebrow
import com.anchor.ui.components.Hint
import com.anchor.ui.theme.AnchorTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Pure countdown arithmetic, so the timing is unit-testable. */
object SimpleDelayTimer {
    const val DEFAULT_SECONDS = 5

    /** Seconds still to wait, rounded up, floored at zero. */
    fun remaining(elapsedMillis: Long, totalSeconds: Int): Int {
        val remainingMillis = totalSeconds * 1000L - elapsedMillis
        if (remainingMillis <= 0) return 0
        return ((remainingMillis + 999) / 1000).toInt()
    }
}

/**
 * The pause's countdown. Walking away before getting in starts it over:
 * home, another app, or the screen going off all count, so coming back never
 * finds the wait already served.
 *
 * @param startedAt where a recreated screen left off; null starts now
 */
class PauseCountdown(private val now: () -> Long, startedAt: Long? = null) {
    /** Compose state, so the countdown restarts on screen when this changes. */
    var startedAt by mutableLongStateOf(startedAt ?: now())
        private set

    private var away = false

    fun remaining(totalSeconds: Int): Int = SimpleDelayTimer.remaining(now() - startedAt, totalSeconds)

    /** The screen stopped being watched without the user getting in. */
    fun left() {
        away = true
    }

    /** @return true if the user had walked away, in which case the wait starts over now */
    fun returned(): Boolean {
        if (!away) return false
        away = false
        startedAt = now()
        return true
    }
}

/**
 * Decides how long the single pause screen lasts when the evening gate and a
 * per-app pre-open pause both want one. They are never shown back to back.
 */
object PauseCoalescing {
    const val EVENING_DELAY_SECONDS = SimpleDelayTimer.DEFAULT_SECONDS

    fun secondsFor(evening: EveningDecision, limit: LimitDecision): Int {
        val eveningSeconds =
            if (evening is EveningDecision.SimpleDelay) EVENING_DELAY_SECONDS else 0
        val limitSeconds = (limit as? LimitDecision.Pause)?.seconds ?: 0
        return maxOf(eveningSeconds, limitSeconds)
    }

    /**
     * Whether either gate wants the screen at all; a zero-second limit pause
     * still asks. The evening delay is for getting in, not for coming back:
     * inside an open the user was let into, it stands aside, or every return
     * from the home screen inside a paid-for session cost another wait.
     */
    fun wanted(evening: EveningDecision, limit: LimitDecision): Boolean =
        (evening is EveningDecision.SimpleDelay && limit !is LimitDecision.Inside) || limit is LimitDecision.Pause
}

/**
 * The question before a restricted app opens: a countdown when the limit has
 * one, a plain "Open it?" when it does not. Three ways out: sit through it
 * and continue, walk away and close the app, or sit and breathe instead.
 *
 * Leaving the screen without finishing counts as abandoned, so coming back to
 * the app starts a fresh countdown rather than waving you through.
 */
@AndroidEntryPoint
class PauseActivity : ComponentActivity() {

    @Inject lateinit var limitGate: LimitGate
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope
    @Inject lateinit var anchorDate: AnchorDate

    private var completed = false

    /** How long this pause waits; breathing instead must last at least as long. */
    private var totalSeconds = SimpleDelayTimer.DEFAULT_SECONDS
    private lateinit var blockedPackage: String

    /** What the ledgers are keyed by: the limit's subject, or the package. */
    private lateinit var subject: String

    /** Whether the limit asked for this pause, so going in is an open. */
    private var countsAsOpen = false

    private lateinit var countdown: PauseCountdown

    /** Set when a new launch replaces this screen, whose countdown must not carry over. */
    private var replacing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        totalSeconds = intent.getIntExtra(EXTRA_SECONDS, SimpleDelayTimer.DEFAULT_SECONDS)
        blockedPackage = intent.getStringExtra(EXTRA_BLOCKED_PACKAGE).orEmpty()
        subject = intent.getStringExtra(EXTRA_SUBJECT).orEmpty().ifEmpty { blockedPackage }
        countsAsOpen = intent.getBooleanExtra(EXTRA_COUNTS_AS_OPEN, false)
        // Kept across a recreate (rotation on a device that ignores
        // configChanges); never across a new launch, see onNewIntent.
        countdown = PauseCountdown(SystemClock::elapsedRealtime, savedInstanceState?.getLong(KEY_STARTED_AT)?.takeIf { it > 0 })
        owe()
        val appLabel = blockedPackage.takeIf { it.isNotEmpty() }?.let { AppLabels.app(this, it) }

        setContent {
            AnchorTheme {
                var remaining by remember { mutableIntStateOf(totalSeconds) }
                var budget by remember { mutableStateOf(emptyList<String>()) }
                val settings by settingsRepository.settings.collectAsState(initial = null)

                LaunchedEffect(Unit) {
                    if (blockedPackage.isNotEmpty()) budget = limitGate.budgetFor(blockedPackage)
                }

                // Keyed on the start, so walking away and back runs it again.
                LaunchedEffect(countdown.startedAt) {
                    remaining = countdown.remaining(totalSeconds)
                    while (remaining > 0) {
                        delay(200)
                        remaining = countdown.remaining(totalSeconds)
                    }
                }

                BackHandler(enabled = true) { closeApp() }

                Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
                    Column(
                        modifier = Modifier.fillMaxSize().padding(padding).padding(28.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val asking = totalSeconds <= 0
                        // What opening it could cost: the streak, as a plant.
                        settings?.takeIf { it.enforcementMode == EnforcementMode.STREAK }?.let { s ->
                            val days = Streak.count(s.streakStartDay, anchorDate.usageDay(s.dayResetMinute))
                            StreakPlant(days, streakLabel(days))
                            Spacer(Modifier.height(28.dp))
                        }
                        Eyebrow(
                            when {
                                asking && appLabel != null -> "Open $appLabel?"
                                asking -> "Open it?"
                                appLabel != null -> "Opening $appLabel"
                                else -> "A moment"
                            }
                        )
                        Spacer(Modifier.height(20.dp))
                        if (!asking) {
                            Text(
                                text = if (remaining > 0) "$remaining" else "Go",
                                style = MaterialTheme.typography.displayLarge,
                                color = if (remaining > 0) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                        Text(
                            text = when {
                                asking -> "Is this what you want to do right now?"
                                remaining > 0 -> "Breathe. Is this what you want to do right now?"
                                else -> "Go ahead, if you still want to."
                            },
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )

                        if (budget.isNotEmpty()) {
                            Spacer(Modifier.height(24.dp))
                            budget.forEach { line ->
                                Hint(line, Modifier.padding(vertical = 2.dp))
                            }
                        }

                        Spacer(Modifier.height(40.dp))

                        AnimatedVisibility(visible = remaining == 0, enter = fadeIn()) {
                            Button(
                                onClick = { continueToApp() },
                                modifier = Modifier.fillMaxWidth().height(54.dp),
                                shape = MaterialTheme.shapes.small,
                            ) { Text("Continue", style = MaterialTheme.typography.titleMedium) }
                        }

                        if (settings?.showBreatheInstead == true) {
                            Spacer(Modifier.height(12.dp))
                            OutlinedButton(
                                onClick = { meditateInstead() },
                                modifier = Modifier.fillMaxWidth().height(54.dp),
                                shape = MaterialTheme.shapes.small,
                            ) { Text("Breathe for a minute instead", style = MaterialTheme.typography.titleMedium) }
                        }

                        Spacer(Modifier.height(4.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            TextButton(onClick = { closeApp() }) {
                                Text(if (appLabel != null) "Close $appLabel" else "Close the app")
                            }
                        }
                    }
                }
            }
        }
    }

    /** The pause is owed until it is sat through; durably, so a process restart does not forget it. */
    private fun owe() {
        PauseLedger.begin(subject)
        lifecycleScope.launch { settingsRepository.owePause(subject) }
    }

    /** Coming back to a pause walked away from: the whole wait again. */
    override fun onStart() {
        super.onStart()
        if (countdown.returned()) owe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!replacing) outState.putLong(KEY_STARTED_AT, countdown.startedAt)
    }

    /** The wait was served: let the app through. */
    private fun continueToApp() {
        completed = true
        val firstTap = PauseLedger.complete(subject, System.currentTimeMillis())
        // On the app scope, as is the open: finish() would cancel either here,
        // and a pause left owed would be asked again after a restart.
        appScope.launch { settingsRepository.settlePause(subject) }
        // Being let in is the open.
        if (countsAsOpen && firstTap) appScope.launch { limitGate.recordOpen(blockedPackage, subject) }
        finish()
    }

    /** Chose not to go in at all. Nothing is credited; the app stays closed. */
    private fun closeApp() {
        completed = true
        PauseLedger.abandon(subject)
        goHome()
        finish()
    }

    private fun meditateInstead() {
        completed = true   // the meditation screen owns the outcome from here
        startActivity(MeditationActivity.intent(this, blockedPackage, subject, countsAsOpen, totalSeconds))
        finish()
    }

    private fun goHome() {
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * This activity is singleInstance, so relaunching it while the old
     * instance is merely stopped delivers a new intent instead of creating it
     * afresh. Without recreating, the countdown would carry on from wherever
     * it was left, which after walking away is almost always zero: the wait
     * would be over before it began. Start the whole screen again.
     */
    override fun onNewIntent(intent: AndroidIntent) {
        super.onNewIntent(intent)
        setIntent(intent)
        completed = true    // this instance is being replaced, not abandoned
        replacing = true    // and its countdown with it
        recreate()
    }

    /**
     * Pressing home stops this screen without destroying it, so onDestroy is
     * far too late to notice someone walking away mid-countdown. onStop is the
     * moment the pause stopped being watched. A rotation is not walking away:
     * the manifest keeps the screen alive across it, and this guard covers
     * the case where the system recreates it anyway.
     */
    override fun onStop() {
        if (!completed && !isChangingConfigurations) {
            PauseLedger.abandon(subject)
            countdown.left()
        }
        super.onStop()
    }

    companion object {
        const val EXTRA_SECONDS = "com.anchor.extra.PAUSE_SECONDS"
        const val EXTRA_BLOCKED_PACKAGE = "com.anchor.extra.BLOCKED_PACKAGE"
        const val EXTRA_SUBJECT = "com.anchor.extra.PAUSE_SUBJECT"
        const val EXTRA_COUNTS_AS_OPEN = "com.anchor.extra.COUNTS_AS_OPEN"
        private const val KEY_STARTED_AT = "com.anchor.state.PAUSE_STARTED_AT"

        fun intent(
            context: Context,
            seconds: Int,
            blockedPackage: String,
            subject: String = blockedPackage,
            countsAsOpen: Boolean = false,
        ): Intent =
            Intent(context, PauseActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                putExtra(EXTRA_SECONDS, seconds)
                putExtra(EXTRA_BLOCKED_PACKAGE, blockedPackage)
                putExtra(EXTRA_SUBJECT, subject)
                putExtra(EXTRA_COUNTS_AS_OPEN, countsAsOpen)
            }
    }
}
