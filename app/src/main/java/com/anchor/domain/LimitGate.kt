package com.anchor.domain

import com.anchor.data.ha.KillSwitch
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.settings.SettingsProvider
import com.anchor.data.usage.AppLimit
import com.anchor.data.usage.AppLimitDao
import com.anchor.data.usage.AppUsageSummary
import com.anchor.data.usage.EarlyLock
import com.anchor.data.usage.EarlyLockDao
import com.anchor.data.usage.LimitOpen
import com.anchor.data.usage.LimitOpenDao
import com.anchor.data.usage.UsageCalculator
import com.anchor.data.usage.UsageEvent
import com.anchor.data.usage.UsageEventMapping
import com.anchor.data.usage.UsageStatsSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

enum class LimitReason { DAILY_TIME, DAILY_OPENS, COOLDOWN, SESSION_CAP }

/** One limit's day, as the dashboard sees it. */
data class LimitUsage(
    val limit: AppLimit,
    val summary: AppUsageSummary,
    /** Each member's own foreground time and opens, for a group's breakdown. */
    val perApp: Map<String, AppUsageSummary>,
    val status: LimitStatus,
)

sealed interface LimitDecision {
    /** No limit applies to the app right now. */
    data object Allow : LimitDecision

    /**
     * Back inside an open the user was already let into: still in front, or
     * returning within its session or grace. Nothing is asked, not even the
     * evening's delay; that was paid on the way in.
     */
    data object Inside : LimitDecision

    /**
     * The app has a limit, but it is off right now: the kill switch is on,
     * or it was walked through today in streak mode. Nothing is asked, and
     * unlike [Allow] it is not an open: no floating lock button, and the
     * user is not inside one when the waiver ends.
     */
    data object Waived : LimitDecision

    /**
     * Ask before the app opens: a countdown of this many seconds, or, at
     * zero, a plain question with Continue available at once. Every launch
     * of a limited app that is not a rejoin and not blocked is asked.
     */
    data class Pause(val seconds: Int) : LimitDecision, SessionEnd

    data class Blocked(val reason: LimitReason, val resetsAtMillis: Long) : LimitDecision, SessionEnd
}

/** What can follow a session's end: asked again, or blocked. Never simply let in. */
sealed interface SessionEnd

/**
 * Where the limits come from. The accessibility service asks on every
 * foreground change, so the shipped implementation keeps them in memory and
 * refreshes from Room as they change; tests read the DAO directly.
 */
interface LimitLookup {
    /** Every limit containing the app; several when they have different windows. */
    suspend fun findAll(packageName: String): List<AppLimit>
    suspend fun all(): List<AppLimit>
}

class DaoLimitLookup(private val dao: AppLimitDao) : LimitLookup {
    override suspend fun findAll(packageName: String): List<AppLimit> = dao.findAll(packageName)
    override suspend fun all(): List<AppLimit> = dao.all()
}

/**
 * Mirrors the limit table into memory. Room's observer delivers every change,
 * so a lookup here is as current as one against the database and costs a
 * list scan instead of a query on the service's hot path.
 */
class CachedLimitLookup(dao: AppLimitDao, scope: CoroutineScope) : LimitLookup {
    private val limits = MutableStateFlow<List<AppLimit>?>(null)

    init {
        scope.launch { dao.observeAll().collect { limits.value = it } }
    }

    private suspend fun loaded(): List<AppLimit> = limits.value ?: limits.first { it != null }!!

    override suspend fun findAll(packageName: String): List<AppLimit> = loaded().filter { packageName in it }
    override suspend fun all(): List<AppLimit> = loaded()
}

/**
 * Decides whether an app may be opened right now, given its limits.
 *
 * Runs *after* [ForegroundAppDecider] (so the emergency allowlist always
 * wins) and *before* [EveningGate] (so a spent budget is not something you
 * can answer three questions to get past).
 */
@Singleton
class LimitGate @Inject constructor(
    private val limits: LimitLookup,
    private val earlyLockDao: EarlyLockDao,
    private val limitOpenDao: LimitOpenDao,
    private val usageStatsSource: UsageStatsSource,
    private val killSwitch: KillSwitch,
    private val anchorDate: AnchorDate,
    private val settingsProvider: SettingsProvider,
) : SessionCapQueries {
    suspend fun decide(packageName: String): LimitDecision {
        val limit = limitFor(packageName)?.takeIf { it.isActive } ?: return LimitDecision.Allow

        val settings = settingsProvider()
        if (killSwitch.blockingDisabled(settings)) return LimitDecision.Waived
        if (isBypassed(limit, settings)) return LimitDecision.Waived

        val now = anchorDate.nowMillis()
        val usage = summarize(limit, settings, now)
        val summary = usage.summary
        val pauseOwed = limit.subject in settings.pausesOwed
        val nextReset = resetsAt(limit, settings)

        // 0. Still inside the open (no session length; see PauseLedger), or
        //    coming back inside its session, is the same open: it costs no
        //    second open, serves no cooldown and, since the pause was served
        //    on the way in, is not paused again. Only a pause that was walked
        //    away from is still owed.
        val inside = limit.sessionMinutes == null && PauseLedger.isInside(limit.subject, now)
        if (inside || rejoinsOpen(limit, summary, now, pauseOwed, usage.lastEarlyLock)) {
            limit.effectiveDailyMinutes?.let { maxMinutes ->
                if (summary.foregroundMillis >= maxMinutes * 60_000L) {
                    return LimitDecision.Blocked(LimitReason.DAILY_TIME, nextReset)
                }
            }
            return LimitDecision.Inside
        }

        // 1. The daily budget: the longest wait, so it is reported first.
        //    Sitting out a cooldown only to be told the day is spent is the
        //    wrong order of bad news.
        spentBudget(limit, summary, nextReset)?.let { return it }

        // 2. Cooldown. An early lock counts as a close for this purpose.
        limit.cooldownMinutes?.let { cooldown ->
            val lastEnd = listOfNotNull(summary.lastForegroundEndAtMillis, usage.lastEarlyLock).maxOrNull()
            if (lastEnd != null) {
                val availableAt = lastEnd + cooldown * 60_000L
                if (now < availableAt) {
                    return LimitDecision.Blocked(LimitReason.COOLDOWN, availableAt)
                }
            }
        }

        // 3. Nothing blocks. Ask anyway: a countdown if one is set, a
        //    plain question if not. Opening a limited app is never silent.
        return LimitDecision.Pause(limit.preOpenDelaySeconds)
    }

    /**
     * A spent open count or time budget, whichever applies. Opens are only
     * the recorded ones, so the launch being decided has not counted yet; it
     * needs a whole open left (see [OpenBudget]).
     */
    private fun spentBudget(limit: AppLimit, summary: AppUsageSummary, resetsAt: Long): LimitDecision.Blocked? {
        limit.effectiveDailyOpens?.let { maxOpens ->
            if (OpenBudget.isSpent(summary.openUnits, maxOpens)) return LimitDecision.Blocked(LimitReason.DAILY_OPENS, resetsAt)
        }
        limit.effectiveDailyMinutes?.let { maxMinutes ->
            if (summary.foregroundMillis >= maxMinutes * 60_000L) return LimitDecision.Blocked(LimitReason.DAILY_TIME, resetsAt)
        }
        return null
    }

    /**
     * What happens when the session ends on the app in front. The session is
     * how long until the user is asked again whether they want to be here,
     * so the answer is the pause, and Continue starts a new open. Unless that
     * new open cannot happen: the budget is spent, or a cooldown applies.
     * Also what an early lock does: it is the session ending by hand.
     */
    suspend fun afterSessionCap(packageName: String): SessionEnd {
        val now = anchorDate.nowMillis()
        val limit = limitFor(packageName)?.takeIf { it.isActive }
            ?: return LimitDecision.Pause(0)
        val settings = settingsProvider()
        val usage = summarize(limit, settings, now)
        val summary = usage.summary
        spentBudget(limit, summary, resetsAt(limit, settings))
            ?.let { return it }
        limit.cooldownMinutes?.let { cooldown ->
            return LimitDecision.Blocked(LimitReason.SESSION_CAP, now + cooldown * 60_000L)
        }
        return LimitDecision.Pause(limit.preOpenDelaySeconds)
    }

    /**
     * Records that the user locked [packageName] early. The open in progress
     * ends here; going back in is a new open.
     */
    suspend fun lockEarly(packageName: String): Boolean {
        val limit = limitFor(packageName)?.takeIf { it.isActive } ?: return false
        val now = anchorDate.nowMillis()
        earlyLockDao.insert(EarlyLock(subject = limit.subject, atMillis = now))
        PauseLedger.ignoreAfterEarlyLock(limit.subject, now)
        return true
    }

    /**
     * The pause let the user into [packageName]: that is the open. Nothing is
     * recorded for a subject that is not a limit (an evening-only pause).
     * Old opens and early locks are pruned here, the one place both grow.
     *
     * A failed write (a full disk) loses the open rather than crashing the
     * process, which would take the accessibility service down with it. The
     * fail-open rule: a lost open is one more the user gets, never one fewer.
     */
    suspend fun recordOpen(packageName: String, subject: String) {
        if (!subject.startsWith(AppLimit.SUBJECT_PREFIX)) return
        val now = anchorDate.nowMillis()
        try {
            limitOpenDao.insert(LimitOpen(subject = subject, packageName = packageName, atMillis = now))
            val cutoff = now - PRUNE_AFTER_MILLIS
            limitOpenDao.prune(cutoff)
            earlyLockDao.prune(cutoff)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nothing to show the user; the open is simply not counted.
        }
    }

    /** The limit in force for [packageName] right now, if any. */
    override suspend fun limitFor(packageName: String): AppLimit? {
        val minute = anchorDate.minuteOfDay()
        return limits.findAll(packageName).firstOrNull { it.appliesAt(minute) }
    }

    /**
     * Milliseconds of session left for the app in front, or null when it has
     * no session length, is bypassed, or the kill switch is on.
     */
    override suspend fun sessionRemainingMillis(packageName: String): Long? {
        val limit = limitFor(packageName)?.takeIf { it.isActive } ?: return null
        val cap = limit.sessionMinutes ?: return null
        val settings = settingsProvider()
        if (isBypassed(limit, settings) || killSwitch.blockingDisabled(settings)) return null
        val now = anchorDate.nowMillis()
        return SessionCapMath.remainingMillis(summarize(limit, settings, now).summary, cap, now)
    }

    /**
     * Whether the app, or any app sharing its limit, is in front according
     * to the usage log. The keyboard, the notification shade and our own
     * overlay do not move an app to the background there; another activity,
     * including the in-call screen, does.
     */
    override suspend fun isInForeground(packageName: String): Boolean =
        summaryFor(packageName).currentSessionStartAtMillis != null

    /**
     * Whether [packageName] itself is in front, not any app sharing its
     * limit. The bedroom watcher needs this: a group-mate in front must not
     * get another app's wall.
     */
    suspend fun isPackageInForeground(packageName: String): Boolean =
        summarize(AppLimit(packageName), settingsProvider(), anchorDate.nowMillis())
            .summary.currentSessionStartAtMillis != null

    /** Exposed for the dashboard and tests. */
    suspend fun summaryFor(packageName: String): AppUsageSummary {
        val limit = limitFor(packageName) ?: AppLimit(packageName)
        return summarize(limit, settingsProvider(), anchorDate.nowMillis()).summary
    }

    /**
     * Usage of every active limit, from a single read of the event log. The
     * dashboard used to query the log once per app, which is what made it
     * slow to open.
     */
    suspend fun summaries(): Map<AppLimit, AppUsageSummary> {
        val settings = settingsProvider()
        val now = anchorDate.nowMillis()
        val dayStart = anchorDate.usageDayStartMillis(settings.dayResetMinute)
        val from = UsageEventMapping.queryFrom(dayStart)
        val active = limits.all().filter { it.isActive }
        if (active.isEmpty()) return emptyMap()
        val events = usageStatsSource.events(from, now)
        return active.associateWith { limit ->
            summarize(limit, now, dayStart, events, earlyLockDao.since(limit.subject, from), limitOpenDao.since(limit.subject, from))
                .summary
        }
    }

    /**
     * Everything the dashboard shows for each active limit, from a single
     * read of the event log: the group's usage, its status, and each
     * member's own share.
     */
    suspend fun dashboardUsage(): List<LimitUsage> {
        val settings = settingsProvider()
        val now = anchorDate.nowMillis()
        val minute = anchorDate.minuteOfDay()
        val dayStart = anchorDate.usageDayStartMillis(settings.dayResetMinute)
        val from = UsageEventMapping.queryFrom(dayStart)
        val active = limits.all().filter { it.isActive }
        if (active.isEmpty()) return emptyList()
        val events = usageStatsSource.events(from, now)
        return active.map { limit ->
            val earlyLocks = earlyLockDao.since(limit.subject, from)
            val opens = limitOpenDao.since(limit.subject, from)
            val usage = summarize(limit, now, dayStart, events, earlyLocks, opens)
            val budgetStart = budgetStartMillis(limit, dayStart)
            LimitUsage(
                limit = limit,
                summary = usage.summary,
                perApp = limit.packages.associateWith { pkg ->
                    UsageCalculator.summarize(
                        events, pkg, budgetStart, now, opens.filter { it.packageName == pkg }.map { it.atMillis },
                    )
                },
                status = LimitStatus.of(
                    limit = limit,
                    summary = usage.summary,
                    lastEarlyLock = usage.lastEarlyLock,
                    pauseOwed = limit.subject in settings.pausesOwed,
                    bypassed = isBypassed(limit, settings),
                    appliesNow = limit.appliesAt(minute),
                    nowMillis = now,
                    resetsAtMillis = resetsAt(limit, settings),
                ),
            )
        }
    }

    /**
     * What is left of this app's budget, for the pause and blocked screens.
     * Empty when the app is unlimited.
     */
    suspend fun budgetFor(packageName: String): List<String> {
        val limit = limitFor(packageName) ?: return emptyList()
        val now = anchorDate.nowMillis()
        return BudgetSummary.describe(limit, summarize(limit, settingsProvider(), now).summary, now)
    }

    /** When a spent budget comes back: the daily reset, or the end of the limit's window if sooner. */
    private fun resetsAt(limit: AppLimit, settings: AnchorSettings): Long {
        val daily = anchorDate.nextUsageResetMillis(settings.dayResetMinute)
        if (limit.isAllDay || !limit.appliesAt(anchorDate.minuteOfDay())) return daily
        return minOf(daily, anchorDate.windowEndMillis(limit.windowStartMinute!!, limit.windowEndMinute!!))
    }

    /**
     * Where this limit's budget starts counting: the usage day, or the start
     * of the limit's window if that is later. Limits with a window are only
     * consulted while inside it.
     */
    private fun budgetStartMillis(limit: AppLimit, dayStart: Long): Long {
        if (limit.isAllDay || !limit.appliesAt(anchorDate.minuteOfDay())) return dayStart
        return maxOf(dayStart, anchorDate.windowStartMillis(limit.windowStartMinute!!, limit.windowEndMinute!!))
    }

    private fun isBypassed(limit: AppLimit, settings: AnchorSettings): Boolean =
        Streak.isBypassed(settings.limitBypasses, limit.subject, anchorDate.usageDay(settings.dayResetMinute))

    /**
     * True when a launch now would continue the previous open rather than
     * start a new one: the open began less than a session ago, it was not
     * ended early on purpose, and its pause was actually served.
     *
     * That last condition matters more than it looks. Showing the pause screen
     * pushes the app into the background, which logs exactly the same
     * BACKGROUND event as genuinely leaving. Without it, opening an app,
     * walking away from the pause and coming back reads as a legitimate
     * rejoin, and the pause is skipped entirely.
     */
    private fun rejoinsOpen(
        limit: AppLimit,
        summary: AppUsageSummary,
        now: Long,
        pauseOwed: Boolean,
        lastEarlyLock: Long?,
    ): Boolean {
        val window = limit.sessionMinutes?.let { it * 60_000L } ?: return false
        val openStart = summary.lastOpenStartAtMillis ?: return false
        if (pauseOwed || PauseLedger.hasUnfinishedPause(limit.subject)) return false
        if (!UsageCalculator.rejoins(now - openStart, window)) return false

        val lockedSince = lastEarlyLock?.let { it >= openStart } ?: false
        return !lockedSince
    }

    private class Usage(val summary: AppUsageSummary, val lastEarlyLock: Long?)

    private suspend fun summarize(limit: AppLimit, settings: AnchorSettings, nowMillis: Long): Usage {
        val dayStart = anchorDate.usageDayStartMillis(settings.dayResetMinute)
        val from = UsageEventMapping.queryFrom(dayStart)
        return summarize(
            limit, nowMillis, dayStart,
            usageStatsSource.events(from, nowMillis),
            earlyLockDao.since(limit.subject, from),
            limitOpenDao.since(limit.subject, from),
        )
    }

    private fun summarize(
        limit: AppLimit,
        nowMillis: Long,
        dayStart: Long,
        events: List<UsageEvent>,
        earlyLocks: List<Long>,
        opens: List<LimitOpen>,
    ): Usage = Usage(
        summary = UsageCalculator.summarize(
            events = events,
            packageNames = limit.packages,
            windowStartMillis = budgetStartMillis(limit, dayStart),
            nowMillis = nowMillis,
            opensMillis = opens.map { it.atMillis },
            sessionWindowMillis = limit.sessionMinutes?.let { it * 60_000L },
            earlyLocksMillis = earlyLocks,
        ),
        lastEarlyLock = earlyLocks.lastOrNull(),
    )

    companion object {
        /** Comfortably past the 6h lookback any decision reads. */
        const val PRUNE_AFTER_MILLIS = 48L * 60 * 60 * 1000
    }
}
