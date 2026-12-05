package com.anchor.ui.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anchor.data.settings.AnchorSettings
import com.anchor.domain.BreathPattern
import com.anchor.domain.BreathPreset
import com.anchor.domain.BreathVibrations
import com.anchor.domain.BreathingGuide
import com.anchor.domain.VibrationStyle
import com.anchor.ui.components.Hint
import com.anchor.ui.components.SettingRow

/**
 * The pattern every guided sit follows, and how each phase feels in the
 * hand. "Feel it" plays a few seconds of a style without starting a sit.
 */
@Composable
fun BreathingSection(
    settings: AnchorSettings,
    onChange: ((AnchorSettings) -> AnchorSettings) -> Unit,
    onPreview: (VibrationStyle) -> Unit,
) {
    SettingsSection(title = "Breathing") {
        Hint("Used by every guided sit: instead of an app, and the evening sit.")
        SettingRow(
            "Offer to breathe instead",
            supporting = "Shows \"Breathe for a minute instead\" on the pause before an app. Breathing gets you " +
                "in only if it lasts at least as long as the pause; with no countdown, any length does.",
        ) {
            Switch(
                checked = settings.showBreatheInstead,
                onCheckedChange = { on -> onChange { it.copy(showBreatheInstead = on) } },
            )
        }
        RadioGroup(
            options = BreathPreset.entries,
            selected = settings.breathPreset,
            label = { it.label },
            supporting = { preset ->
                if (preset == BreathPreset.CUSTOM) preset.about
                else "${BreathingGuide.describe(preset.pattern)} ${preset.about}"
            },
            onPick = { preset -> onChange { it.copy(breathPreset = preset) } },
        )

        if (settings.breathPreset == BreathPreset.CUSTOM) {
            val custom = settings.customBreath.clamped()
            fun set(next: BreathPattern) = onChange { it.copy(customBreath = next.clamped()) }
            SecondsStepper("Breathe in", custom.inhaleSeconds, BreathPattern.MIN_BREATH_SECONDS) {
                set(custom.copy(inhaleSeconds = it))
            }
            SecondsStepper("Hold", custom.holdSeconds, 0) { set(custom.copy(holdSeconds = it)) }
            SecondsStepper("Breathe out", custom.exhaleSeconds, BreathPattern.MIN_BREATH_SECONDS) {
                set(custom.copy(exhaleSeconds = it))
            }
            SecondsStepper("Rest (hold, empty)", custom.restSeconds, 0) { set(custom.copy(restSeconds = it)) }
            Hint(BreathingGuide.describe(custom))
        }

        Text(
            "Vibration",
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
        )
        Hint("Each pattern lasts the whole phase, so you can follow along with your eyes closed.")
        val v = settings.breathVibrations
        StylePicker("Breathing in", v.inhale, onPreview) { s -> onChange { it.copy(breathVibrations = v.copy(inhale = s)) } }
        StylePicker("Breathing out", v.exhale, onPreview) { s -> onChange { it.copy(breathVibrations = v.copy(exhale = s)) } }
        StylePicker("Holding", v.hold, onPreview) { s -> onChange { it.copy(breathVibrations = v.copy(hold = s)) } }
        TextButton(onClick = { onChange { it.copy(breathVibrations = BreathVibrations()) } }) {
            Text("Reset vibrations")
        }
    }
}

@Composable
private fun SecondsStepper(label: String, value: Int, min: Int, onSet: (Int) -> Unit) {
    SettingRow(label) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onSet(value - 1) }, enabled = value > min) {
                Icon(Icons.Default.Remove, contentDescription = "Shorter $label")
            }
            Text("${value}s", style = MaterialTheme.typography.bodyLarge)
            IconButton(onClick = { onSet(value + 1) }, enabled = value < BreathPattern.MAX_PHASE_SECONDS) {
                Icon(Icons.Default.Add, contentDescription = "Longer $label")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StylePicker(
    label: String,
    selected: VibrationStyle,
    onPreview: (VibrationStyle) -> Unit,
    onPick: (VibrationStyle) -> Unit,
) {
    SettingRow(label, supporting = "${selected.label}. ${selected.about}") {
        TextButton(onClick = { onPreview(selected) }, enabled = selected != VibrationStyle.SILENT) {
            Text("Feel it")
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VibrationStyle.entries.forEach { style ->
            FilterChip(
                selected = style == selected,
                onClick = { onPick(style) },
                label = { Text(style.label) },
            )
        }
    }
}
