package com.anchor.ui.settings.sections

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.anchor.data.settings.AnchorSettings
import com.anchor.data.update.UpdateStatus
import com.anchor.ui.components.Hint
import com.anchor.ui.components.SettingRow

/** What the updates section shows and can do; built by the activity. */
data class UpdatesUi(
    val installedVersion: String,
    val status: UpdateStatus,
    /** "Install unknown apps" is allowed for The Anchor. */
    val canInstall: Boolean,
    val onCheckNow: () -> Unit,
    val onAllowInstalls: () -> Unit,
)

@Composable
fun UpdatesSection(
    settings: AnchorSettings,
    updates: UpdatesUi,
    onChange: ((AnchorSettings) -> AnchorSettings) -> Unit,
) {
    SettingsSection(title = "Updates") {
        SettingRow(
            "Update automatically",
            supporting = "Checks GitHub about twice a day on Wi-Fi and installs new releases. " +
                "Never while a lock is up.",
        ) {
            Switch(
                checked = settings.autoUpdate,
                onCheckedChange = { on -> onChange { it.copy(autoUpdate = on) } },
            )
        }
        Hint("Installed: ${updates.installedVersion}. ${describe(updates.status)}")
        if (!updates.canInstall) {
            Hint("Allow The Anchor to install apps, once, so updates can install themselves.")
            OutlinedButton(onClick = updates.onAllowInstalls) { Text("Allow installs") }
        }
        OutlinedButton(onClick = updates.onCheckNow, enabled = updates.status != UpdateStatus.Checking) {
            Text("Check now")
        }
    }
}

/** One sentence for each state of the last check. */
fun describe(status: UpdateStatus): String = when (status) {
    UpdateStatus.Idle -> "Not checked since the app started."
    UpdateStatus.Checking -> "Checking…"
    is UpdateStatus.UpToDate -> "Up to date (latest is ${status.tag})."
    is UpdateStatus.Installing -> "Installing ${status.tag}…"
    is UpdateStatus.Deferred -> "${status.reason}."
    is UpdateStatus.Failed -> "${status.reason}. Will try again."
    UpdateStatus.DebugBuild -> "This is a debug build; only the release build updates itself."
    UpdateStatus.Off -> "Automatic updates are off."
}
