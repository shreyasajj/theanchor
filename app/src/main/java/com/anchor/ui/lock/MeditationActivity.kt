package com.anchor.ui.lock

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.SettingsRepository
import com.anchor.data.usage.MeditationSession
import com.anchor.data.usage.MeditationSessionDao
import com.anchor.di.ApplicationScope
import com.anchor.domain.AnchorDate
import com.anchor.domain.BreathInstead
import com.anchor.domain.BreathingGuide
import com.anchor.domain.LimitGate
import com.anchor.domain.PauseLedger
import com.anchor.ui.theme.AnchorTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * A guided breath instead of opening the app. Pick a length, follow the
 * circle, and at the end choose whether you still want to go in.
 *
 * A sit at least as long as the pause it replaces serves it, so "Open
 * anyway" is allowed afterwards. That is deliberate: the point is the pause,
 * not the denial. A shorter one does not: breathing is not a way round the
 * wait. With no countdown to serve, any length does.
 */
@AndroidEntryPoint
class MeditationActivity : ComponentActivity() {

    @Inject lateinit var sessionDao: MeditationSessionDao
    @Inject lateinit var anchorDate: AnchorDate
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var limitGate: LimitGate
    @Inject @ApplicationScope lateinit var appScope: CoroutineScope

    private var blockedPackage: String? = null

    /** The ledger key for the pause this sit may serve. */
    private var subject: String? = null

    /** Whether the pause this sit replaces was the limit's, so going in is an open. */
    private var countsAsOpen = false

    /** The countdown this sit stands in for; it must last at least this long. */
    private var pauseSeconds = 0

    /** Set once the user has chosen what happens next, so onStop can tell
     *  a deliberate exit from simply walking away. */
    private var resolved = false

    private enum class Stage { CHOOSE, BREATHING, DONE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        blockedPackage = intent.getStringExtra(EXTRA_BLOCKED_PACKAGE)?.takeIf { it.isNotEmpty() }
        countsAsOpen = intent.getBooleanExtra(PauseActivity.EXTRA_COUNTS_AS_OPEN, false)
        pauseSeconds = intent.getIntExtra(EXTRA_PAUSE_SECONDS, 0).coerceAtLeast(0)
        subject = intent.getStringExtra(EXTRA_SUBJECT)?.takeIf { it.isNotEmpty() } ?: blockedPackage
        val appLabel = blockedPackage?.let { AppLabels.app(this, it) }

        setContent {
            AnchorTheme {
                var stage by remember { mutableStateOf(Stage.CHOOSE) }
                var minutes by remember { mutableStateOf(BreathInstead.minutesFor(pauseSeconds)) }
                var satSeconds by remember { mutableStateOf(0) }
                val settings by settingsRepository.settings.collectAsState(initial = AnchorSettings())

                // Mid-sit, the sit's own back handler stops it early, which
                // still counts what was sat. Before and after, back leaves.
                BackHandler(enabled = stage != Stage.BREATHING) { leave() }

                Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
                    Column(
                        modifier = Modifier.fillMaxSize().padding(padding).padding(28.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        when (stage) {
                            Stage.CHOOSE -> ChooseSit(
                                eyebrow = "Instead of this",
                                title = appLabel?.let { "Sit for a minute rather than opening $it." }
                                    ?: "Sit for a minute.",
                                selected = minutes,
                                onSelect = { minutes = it },
                                onStart = { stage = Stage.BREATHING },
                                skipLabel = "Not now",
                                onSkip = { leave() },
                                hint = "${BreathingGuide.describe(settings.breathPattern)} Follow the circle." +
                                    (appLabel?.takeIf { pauseSeconds > 0 }
                                        ?.let { " Breathe at least ${BreathInstead.describe(pauseSeconds)} to open $it after." }
                                        ?: ""),
                            )

                            Stage.BREATHING -> BreathingSit(
                                minutes = minutes,
                                pattern = settings.breathPattern,
                                vibrations = settings.breathVibrations,
                                onFinished = { sat ->
                                    satSeconds = sat
                                    record(sat)
                                    stage = Stage.DONE
                                },
                                onStopEarly = { sat ->
                                    satSeconds = sat
                                    if (sat >= MIN_RECORDED_SECONDS) record(sat)
                                    stage = Stage.DONE
                                },
                            )

                            else -> {
                                val served = BreathInstead.covers(satSeconds, pauseSeconds)
                                SitDone(
                                    satSeconds = satSeconds,
                                    hint = when {
                                        appLabel == null -> "Back to your day."
                                        served -> "You can still open $appLabel if you want to."
                                        else -> "The pause was ${BreathInstead.describe(pauseSeconds)}. Breathe at " +
                                            "least that long to open $appLabel."
                                    },
                                    primaryLabel = "I'm good",
                                    onPrimary = { leave() },
                                    secondaryLabel = appLabel?.let { if (served) "Open $it anyway" else "Breathe again" },
                                    onSecondary = { if (served) openAnyway() else stage = Stage.CHOOSE },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun record(seconds: Int) {
        val startedAt = anchorDate.nowMillis() - seconds * 1000L
        // The app scope, so leaving straight after the sit still keeps it.
        appScope.launch {
            sessionDao.insert(
                MeditationSession(
                    insteadOfPackage = blockedPackage,
                    startedAtMillis = startedAt,
                    seconds = seconds,
                )
            )
        }
    }

    /** Sitting served the pause, so going in now is allowed. */
    private fun openAnyway() {
        resolved = true
        subject?.let { subject ->
            val firstTap = PauseLedger.complete(subject, System.currentTimeMillis())
            // The app scope: finish() below would cancel these on the activity's.
            appScope.launch { settingsRepository.settlePause(subject) }
            // Going in after the sit is the open, as Continue would be.
            val pkg = blockedPackage
            if (countsAsOpen && firstTap && pkg != null) appScope.launch { limitGate.recordOpen(pkg, subject) }
        }
        finish()
    }

    /** Walking away mid-sit leaves the pause owed, like abandoning it. */
    override fun onStop() {
        if (!resolved && !isChangingConfigurations) subject?.let { PauseLedger.abandon(it) }
        super.onStop()
    }

    /** Leave without opening the app. */
    private fun leave() {
        resolved = true
        subject?.let { PauseLedger.abandon(it) }
        startActivity(
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    companion object {
        const val EXTRA_BLOCKED_PACKAGE = "com.anchor.extra.BLOCKED_PACKAGE"
        const val EXTRA_SUBJECT = "com.anchor.extra.PAUSE_SUBJECT"
        const val EXTRA_PAUSE_SECONDS = "com.anchor.extra.PAUSE_SECONDS"

        /** Below this a sit is not worth recording. */
        const val MIN_RECORDED_SECONDS = 20

        fun intent(
            context: Context,
            blockedPackage: String? = null,
            subject: String? = blockedPackage,
            countsAsOpen: Boolean = false,
            pauseSeconds: Int = 0,
        ): Intent =
            Intent(context, MeditationActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                if (blockedPackage != null) putExtra(EXTRA_BLOCKED_PACKAGE, blockedPackage)
                if (subject != null) putExtra(EXTRA_SUBJECT, subject)
                putExtra(PauseActivity.EXTRA_COUNTS_AS_OPEN, countsAsOpen)
                putExtra(EXTRA_PAUSE_SECONDS, pauseSeconds)
            }
    }
}
