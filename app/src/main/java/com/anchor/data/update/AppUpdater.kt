package com.anchor.data.update

import android.content.Context
import android.content.pm.ApplicationInfo
import com.anchor.data.settings.SettingsProvider
import com.anchor.domain.LockdownState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** What the last update check found, for Settings to show. */
sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data object Checking : UpdateStatus
    data class UpToDate(val tag: String) : UpdateStatus
    data class Installing(val tag: String) : UpdateStatus
    /** Something is in the way for now; the next check tries again. */
    data class Deferred(val reason: String) : UpdateStatus
    data class Failed(val reason: String) : UpdateStatus
    data object DebugBuild : UpdateStatus
    data object Off : UpdateStatus
}

/** How a check run ended, for the worker to decide whether to retry. */
enum class UpdateOutcome { DONE, RETRY }

/** The installed build, read from the package manager. A seam for tests. */
interface InstalledBuild {
    val versionCode: Long
    val versionName: String
    /** A debug build is signed per machine, so no release can install over it. */
    val isDebuggable: Boolean
    val downloadDir: File
}

class AndroidInstalledBuild @Inject constructor(
    @ApplicationContext private val context: Context,
) : InstalledBuild {
    private val info get() = context.packageManager.getPackageInfo(context.packageName, 0)
    override val versionCode: Long get() = info.longVersionCode
    override val versionName: String get() = info.versionName.orEmpty()
    override val isDebuggable: Boolean
        get() = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    override val downloadDir: File get() = File(context.cacheDir, "updates")
}

/**
 * Checks GitHub for a newer release and installs it. Run on a schedule by
 * [com.anchor.service.UpdateWorker] and on demand from Settings.
 *
 * Installing replaces the app's process, which would take down a lockdown
 * that is up; while one is, the install waits for the next run.
 */
@Singleton
class AppUpdater @Inject constructor(
    private val checker: UpdateChecker,
    private val downloader: ApkDownloader,
    private val installer: ApkInstaller,
    private val build: InstalledBuild,
    private val settings: SettingsProvider,
) {
    /** Whether a lockdown is up. A property, not a constructor argument, so Hilt has nothing to bind. */
    internal var lockActive: () -> Boolean = { LockdownState.active }

    private val _status = MutableStateFlow<UpdateStatus>(UpdateStatus.Idle)
    val status: StateFlow<UpdateStatus> = _status.asStateFlow()

    /** @param manual a tap on "Check now", which runs even with auto-update off */
    suspend fun run(manual: Boolean = false): UpdateOutcome = withContext(Dispatchers.IO) {
        if (!manual && !settings().autoUpdate) return@withContext done(UpdateStatus.Off)
        if (build.isDebuggable) return@withContext done(UpdateStatus.DebugBuild)

        _status.value = UpdateStatus.Checking
        when (val check = checker.check(build.versionCode)) {
            is UpdateCheck.Failed -> retry(UpdateStatus.Failed(check.reason))
            is UpdateCheck.UpToDate -> done(UpdateStatus.UpToDate(check.latestTag))
            is UpdateCheck.Available -> {
                if (lockActive()) return@withContext retry(UpdateStatus.Deferred("Waiting for the lock to end"))
                val apk = downloader.download(check.apk, build.downloadDir)
                    ?: return@withContext retry(UpdateStatus.Failed("Download of ${check.tag} failed"))
                // Checked again: the download can take a while.
                if (lockActive()) return@withContext retry(UpdateStatus.Deferred("Waiting for the lock to end"))
                runCatching { installer.install(apk) }
                    .fold(
                        onSuccess = { done(UpdateStatus.Installing(check.tag)) },
                        onFailure = { retry(UpdateStatus.Failed("Couldn't start the install")) },
                    )
            }
        }
    }

    /** The system reported the outcome of an install session. */
    fun onInstallFailed(message: String?) {
        _status.value = UpdateStatus.Failed(message?.takeIf { it.isNotBlank() } ?: "The install failed")
    }

    private fun done(status: UpdateStatus): UpdateOutcome {
        _status.value = status
        return UpdateOutcome.DONE
    }

    private fun retry(status: UpdateStatus): UpdateOutcome {
        _status.value = status
        return UpdateOutcome.RETRY
    }
}
